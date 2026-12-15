use std::collections::{BTreeMap, BTreeSet};
use std::fs;
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::Duration;

use ardia_crypto::{Crypto, RustCrypto};
use base64::{Engine as _, engine::general_purpose::URL_SAFE_NO_PAD};
use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use url::Url;
use zeroize::Zeroizing;

use crate::browser_data::{BrowserDataSettings, Kind};
use crate::category::{Category, CategoryBatch, Journal};
use crate::links::{LinkChange, SavedLink};
use crate::open_tabs::{self, DeviceSnapshot, Projection, Tab};
use crate::session::{Receipt, Session};
use crate::{EventCipher, EventError, PullPage, PushEvent};

const MAX_DISK_BYTES: usize = 32 * 1024 * 1024;
const MAX_RESPONSE_BYTES: usize = 1500 * 1024;
const MAX_PAGES: usize = 32;
static LOCAL: Mutex<()> = Mutex::new(());

#[derive(Clone, Debug, Default, PartialEq, Eq, Deserialize)]
#[serde(tag = "action", rename_all = "snake_case", deny_unknown_fields)]
pub enum Command {
    #[default]
    Read,
    Refresh,
    Save {
        id: Option<String>,
        link: SavedLink,
    },
    Remove {
        id: String,
    },
}

#[derive(Clone, Debug, Serialize)]
pub struct Row {
    pub id: String,
    #[serde(flatten)]
    pub link: SavedLink,
}

#[derive(Clone, Debug, Serialize)]
pub struct ResultView {
    pub rows: Vec<Row>,
    pub pending: usize,
    pub status: Status,
}

#[derive(Clone, Debug, Serialize)]
pub struct CategoryView<P> {
    pub projection: P,
    pub cursor: u64,
    pub accepted_batch: Option<u64>,
    pub pending: usize,
    pub status: Status,
}

trait ReplayJournal: Sized + Serialize {
    fn cursor(&self) -> u64;
    fn pending_count(&self) -> usize;
    fn pending_batch(&self, cipher: &EventCipher) -> Result<Vec<PushEvent>, EventError>;
    fn accept_receipts(&self, receipts: &[Receipt]) -> Result<Self, EventError>;
    fn accept_page(&self, cipher: &EventCipher, page: &PullPage) -> Result<Self, EventError>;
}

impl ReplayJournal for Session {
    fn cursor(&self) -> u64 {
        self.confirmed().cursor()
    }
    fn pending_count(&self) -> usize {
        self.pending_count()
    }
    fn pending_batch(&self, cipher: &EventCipher) -> Result<Vec<PushEvent>, EventError> {
        self.pending_batch(cipher)
    }
    fn accept_receipts(&self, receipts: &[Receipt]) -> Result<Self, EventError> {
        self.accept_receipts(receipts)
    }
    fn accept_page(&self, cipher: &EventCipher, page: &PullPage) -> Result<Self, EventError> {
        self.accept_page(cipher, page)
    }
}

impl<P: Category> ReplayJournal for Journal<P> {
    fn cursor(&self) -> u64 {
        self.cursor()
    }
    fn pending_count(&self) -> usize {
        self.pending_count()
    }
    fn pending_batch(&self, cipher: &EventCipher) -> Result<Vec<PushEvent>, EventError> {
        self.pending_batch(cipher)
    }
    fn accept_receipts(&self, receipts: &[Receipt]) -> Result<Self, EventError> {
        self.accept_receipts(receipts)
    }
    fn accept_page(&self, cipher: &EventCipher, page: &PullPage) -> Result<Self, EventError> {
        self.accept_page(cipher, page)
    }
}

#[derive(Clone, Copy, Debug, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Status {
    Local,
    Synced,
    More,
    Offline,
    AccountChanged,
    Rejected,
}

#[derive(Debug, thiserror::Error)]
pub enum ClientError {
    #[error("Volta could not open the saved link collection.")]
    Storage,
    #[error("Volta could not save this link.")]
    Event(#[from] EventError),
    #[error("Volta could not open the linked account.")]
    Credential,
    #[error("This sync profile code is invalid.")]
    ProfileCode,
    #[error("This device already links one of these profiles to a different profile.")]
    ProfileBound,
    #[error("Volta could not contact the sync server.")]
    Network,
    #[error("The server no longer accepts this device or vault version.")]
    AccountChanged,
    #[error("The server sent an invalid sync response.")]
    Response,
}

pub struct Client {
    origin: String,
    token: Zeroizing<String>,
    cipher: EventCipher,
    path: PathBuf,
    http: reqwest::Client,
    runtime: tokio::runtime::Runtime,
}

impl Client {
    pub fn new(
        root: &Path,
        origin: &str,
        account: &str,
        token: &str,
        epoch: u64,
        vault_key: &[u8; 32],
    ) -> Result<Self, ClientError> {
        let url = Url::parse(origin).map_err(|_| ClientError::Credential)?;
        if url.scheme() != "https"
            || url.host().is_none()
            || url.query().is_some()
            || url.fragment().is_some()
            || !url.username().is_empty()
            || url.password().is_some()
            || url.origin().ascii_serialization() != origin
        {
            return Err(ClientError::Credential);
        }
        crate::identifier(token).map_err(|_| ClientError::Credential)?;
        let cipher = EventCipher::new(account, epoch, vault_key)?;
        let file = URL_SAFE_NO_PAD.encode(RustCrypto::sha256(
            format!("{origin}\n{account}").as_bytes(),
        ));
        let path = root.join(file).with_extension("json");
        let http = reqwest::Client::builder()
            .use_rustls_tls()
            .https_only(true)
            .redirect_policy(reqwest::redirect::Policy::none())
            .connect_timeout(Duration::from_secs(5))
            .timeout(Duration::from_secs(8))
            .build()
            .map_err(|_| ClientError::Network)?;
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .map_err(|_| ClientError::Network)?;
        Ok(Self {
            origin: origin.to_owned(),
            token: Zeroizing::new(token.to_owned()),
            cipher,
            path,
            http,
            runtime,
        })
    }

    pub fn from_encoded_key(
        root: &Path,
        origin: &str,
        account: &str,
        token: &str,
        epoch: u64,
        vault_key: &str,
    ) -> Result<Self, ClientError> {
        if vault_key.len() != 43 {
            return Err(ClientError::Credential);
        }
        let mut key = Zeroizing::new([0u8; 32]);
        let len = URL_SAFE_NO_PAD
            .decode_slice(vault_key, &mut *key)
            .map_err(|_| ClientError::Credential)?;
        if len != key.len() {
            return Err(ClientError::Credential);
        }
        Self::new(root, origin, account, token, epoch, &key)
    }

    pub fn execute(&self, command: Command) -> Result<ResultView, ClientError> {
        let _guard = LOCAL.lock().map_err(|_| ClientError::Storage)?;
        let mut state = self
            .load(&self.path)?
            .unwrap_or_else(|| Session::new(&self.cipher));
        let change = match command {
            Command::Read => return self.view(&state, Status::Local),
            Command::Refresh => None,
            Command::Save { id, link } => Some(LinkChange::Save {
                id: id.unwrap_or_else(|| uuid::Uuid::new_v4().to_string()),
                link,
            }),
            Command::Remove { id } => Some(LinkChange::Remove { id }),
        };
        if let Some(change) = change {
            let next = state.enqueue(&self.cipher, change)?;
            self.store(&self.path, &next)?;
            state = next;
        }
        let status = self.refresh(&self.path, &mut state)?;
        self.view(&state, status)
    }

    pub fn browser_data_settings(&self) -> Result<BrowserDataSettings, ClientError> {
        let _guard = LOCAL.lock().map_err(|_| ClientError::Storage)?;
        Ok(self.load(&self.browser_data_path())?.unwrap_or_default())
    }

    pub fn set_browser_data(
        &self,
        kind: Kind,
        enabled: bool,
    ) -> Result<BrowserDataSettings, ClientError> {
        let _guard = LOCAL.lock().map_err(|_| ClientError::Storage)?;
        let path = self.browser_data_path();
        let mut settings: BrowserDataSettings = self.load(&path)?.unwrap_or_default();
        settings.set(kind, enabled);
        self.store(&path, &settings)?;
        Ok(settings)
    }

    fn browser_data_path(&self) -> PathBuf {
        self.path.with_extension("browser-data-settings.json")
    }

    pub fn profile_scope(&self, local_id: &str) -> Result<Option<String>, ClientError> {
        let local = local_profile_key(local_id)?;
        let _guard = LOCAL.lock().map_err(|_| ClientError::Storage)?;
        Ok(self.load_profile_scopes()?.remove(&local))
    }

    pub fn bind_profile(&self, local_id: &str, scope: &str) -> Result<(), ClientError> {
        let local = local_profile_key(local_id)?;
        if !linked_profile_scope(scope) {
            return Err(ClientError::ProfileCode);
        }
        let _guard = LOCAL.lock().map_err(|_| ClientError::Storage)?;
        let mut scopes = self.load_profile_scopes()?;
        if let Some(existing) = scopes.get(&local) {
            return if existing == scope {
                Ok(())
            } else {
                Err(ClientError::ProfileBound)
            };
        }
        if scopes.values().any(|existing| existing == scope) {
            return Err(ClientError::ProfileBound);
        }
        scopes.insert(local, scope.to_owned());
        self.store(&self.profile_scopes_path(), &scopes)
    }

    pub fn create_profile_scope(&self, local_id: &str) -> Result<String, ClientError> {
        let local = local_profile_key(local_id)?;
        let _guard = LOCAL.lock().map_err(|_| ClientError::Storage)?;
        let mut scopes = self.load_profile_scopes()?;
        if let Some(existing) = scopes.get(&local) {
            return Ok(existing.clone());
        }
        let scope = loop {
            let random = uuid::Uuid::new_v4().simple().to_string();
            let nonce = &random[..28];
            let code = format!("p_{nonce}{}", profile_checksum(nonce));
            if !scopes.values().any(|existing| existing == &code) {
                break code;
            }
        };
        scopes.insert(local, scope.clone());
        self.store(&self.profile_scopes_path(), &scopes)?;
        Ok(scope)
    }

    fn profile_scopes_path(&self) -> PathBuf {
        self.path.with_extension("profile-scopes.json")
    }

    fn load_profile_scopes(&self) -> Result<BTreeMap<String, String>, ClientError> {
        let scopes: BTreeMap<String, String> =
            self.load(&self.profile_scopes_path())?.unwrap_or_default();
        let mut used = BTreeSet::new();
        if scopes
            .values()
            .any(|scope| !linked_profile_scope(scope) || !used.insert(scope))
        {
            return Err(ClientError::Storage);
        }
        Ok(scopes)
    }

    pub fn execute_category_batch<P: Category>(
        &self,
        scope: &str,
        batch: Option<CategoryBatch<P::Change>>,
        refresh: bool,
    ) -> Result<CategoryView<P>, ClientError> {
        let _guard = LOCAL.lock().map_err(|_| ClientError::Storage)?;
        let clean = Journal::<P>::new(&self.cipher, scope)?;
        let path = self.category_path::<P>(scope);
        let mut state = self.load(&path)?.unwrap_or(clean);
        state.check(&self.cipher, scope)?;
        if let Some(batch) = batch {
            let next = state.enqueue_batch(&self.cipher, batch)?;
            if state.accepted_batch() != next.accepted_batch() {
                self.store(&path, &next)?;
                state = next;
            }
        }
        let status = if refresh {
            self.refresh(&path, &mut state)?
        } else {
            Status::Local
        };
        Ok(CategoryView {
            projection: state.preview(&self.cipher)?,
            cursor: state.cursor(),
            accepted_batch: state.accepted_batch(),
            pending: state.pending_count(),
            status,
        })
    }

    fn category_path<P: Category>(&self, scope: &str) -> PathBuf {
        let suffix = URL_SAFE_NO_PAD.encode(RustCrypto::sha256(
            format!("{}\n{scope}", P::KIND).as_bytes(),
        ));
        self.path.with_extension(format!("category-{suffix}.json"))
    }

    pub fn read_open_tabs(
        &self,
        scope: &str,
        refresh: bool,
    ) -> Result<CategoryView<Projection>, ClientError> {
        self.execute_category_batch(scope, None, refresh)
    }

    fn open_tabs_device(&self) -> String {
        URL_SAFE_NO_PAD.encode(RustCrypto::hmac_sha256(
            &*self.cipher.key,
            &[b"orlo-sync/open-tabs/device/v1", self.token.as_bytes()],
        ))
    }

    pub fn publish_open_tabs(&self, scope: &str, tabs: Vec<Tab>) -> Result<Status, ClientError> {
        let _guard = LOCAL.lock().map_err(|_| ClientError::Storage)?;
        let path = self.category_path::<Projection>(scope);
        let clean = Journal::<Projection>::new(&self.cipher, scope)?;
        let mut state = self.load(&path)?.unwrap_or(clean);
        state.check(&self.cipher, scope)?;

        // Retry previous ciphertext with its original event identifier first.
        // Changes while offline do not grow the queue.
        if state.pending_count() != 0 {
            let status = self.refresh(&path, &mut state)?;
            if !matches!(status, Status::Synced) {
                return Ok(status);
            }
        }

        let device = self.open_tabs_device();
        let tabs = open_tabs::bounded(tabs);
        let updated_at = open_tabs::now();
        let projection = state.preview(&self.cipher)?;
        let unchanged = match projection.last(&device) {
            Some(previous) => {
                previous.tabs == tabs
                    && (previous.updated_at
                        ..previous
                            .updated_at
                            .saturating_add(open_tabs::RENEW_AFTER_SECS))
                        .contains(&updated_at)
            }
            None => tabs.is_empty(),
        };
        if unchanged {
            return Ok(Status::Synced);
        }
        let mut next = state.enqueue(
            &self.cipher,
            vec![DeviceSnapshot {
                device,
                tabs,
                updated_at,
            }],
        )?;
        self.store(&path, &next)?;
        self.refresh(&path, &mut next)
    }

    pub fn clear_open_tabs(&self, scope: &str) -> Result<Status, ClientError> {
        let _guard = LOCAL.lock().map_err(|_| ClientError::Storage)?;
        let path = self.category_path::<Projection>(scope);
        let Some(state) = self.load::<Journal<Projection>>(&path)? else {
            return Ok(Status::Synced);
        };
        state.check(&self.cipher, scope)?;
        let device = self.open_tabs_device();
        if state.pending_count() == 0 && state.preview(&self.cipher)?.last(&device).is_none() {
            return Ok(Status::Synced);
        }
        // A pending snapshot may already have reached the server. Replace it
        // locally before sending the clear; never publish old tabs on opt-out.
        let mut next = state.without_pending().enqueue(
            &self.cipher,
            vec![DeviceSnapshot {
                device,
                tabs: Vec::new(),
                updated_at: open_tabs::now(),
            }],
        )?;
        self.store(&path, &next)?;
        self.refresh(&path, &mut next)
    }

    fn refresh<S: ReplayJournal>(&self, path: &Path, state: &mut S) -> Result<Status, ClientError> {
        let outcome = self.runtime.block_on(async {
            tokio::time::timeout(Duration::from_secs(20), self.sync(path, state)).await
        });
        match outcome {
            Ok(Ok(status)) => Ok(status),
            Err(_) | Ok(Err(ClientError::Network)) => Ok(Status::Offline),
            Ok(Err(ClientError::AccountChanged)) => Ok(Status::AccountChanged),
            Ok(Err(ClientError::Event(_) | ClientError::Response)) => Ok(Status::Rejected),
            Ok(Err(other)) => Err(other),
        }
    }

    fn view(&self, state: &Session, status: Status) -> Result<ResultView, ClientError> {
        let rows = state
            .preview(&self.cipher)?
            .into_iter()
            .map(|(id, link)| Row { id, link })
            .collect();
        Ok(ResultView {
            rows,
            pending: state.pending_count(),
            status,
        })
    }

    async fn sync<S: ReplayJournal>(
        &self,
        path: &Path,
        state: &mut S,
    ) -> Result<Status, ClientError> {
        for _ in 0..MAX_PAGES {
            let batch = state.pending_batch(&self.cipher)?;
            if batch.is_empty() {
                break;
            }
            let count = batch.len();
            let body = serde_json::to_string(&serde_json::json!({"events": batch}))
                .map_err(|_| ClientError::Response)?;
            #[derive(Deserialize)]
            struct Acks {
                receipts: Vec<Receipt>,
            }
            let ack = self.request::<Acks>("/sync/push", Some(body)).await?;
            if ack.receipts.len() != count {
                return Err(ClientError::Response);
            }
            state.accept_receipts(&ack.receipts)?;
            let target = ack
                .receipts
                .iter()
                .map(|ack| ack.cursor)
                .max()
                .unwrap_or_default();
            if !self.pull_until(path, state, target).await? {
                return Ok(Status::More);
            }
            let next = state.accept_receipts(&ack.receipts)?;
            self.store(path, &next)?;
            *state = next;
        }
        Ok(
            if self.pull_until(path, state, 0).await? && state.pending_count() == 0 {
                Status::Synced
            } else {
                Status::More
            },
        )
    }

    async fn pull_until<S: ReplayJournal>(
        &self,
        store_path: &Path,
        state: &mut S,
        target: u64,
    ) -> Result<bool, ClientError> {
        for _ in 0..MAX_PAGES {
            if target != 0 && state.cursor() >= target {
                return Ok(true);
            }
            let path = format!("/sync/pull?after={}&limit=16", state.cursor());
            let page: PullPage = self.request(&path, None).await?;
            let next = state.accept_page(&self.cipher, &page)?;
            if next.cursor() != state.cursor() {
                self.store(store_path, &next)?;
                *state = next;
            }
            if !page.more {
                return Ok(state.cursor() >= target);
            }
        }
        Ok(false)
    }

    async fn request<T: DeserializeOwned>(
        &self,
        path: &str,
        body: Option<String>,
    ) -> Result<T, ClientError> {
        let url = format!("{}/api/v1{path}", self.origin);
        let req = match body {
            Some(data) => self
                .http
                .post(url)
                .header("Content-Type", "application/json")
                .body(data),
            None => self.http.get(url),
        };
        let mut reply = req
            .header("Accept", "application/json")
            .bearer_auth(&*self.token)
            .send()
            .await
            .map_err(|_| ClientError::Network)?;
        match reply.status().as_u16() {
            200 => {}
            401 | 403 | 409 => return Err(ClientError::AccountChanged),
            429 | 500..=599 => return Err(ClientError::Network),
            _ => return Err(ClientError::Response),
        }
        let mut body = Vec::new();
        while let Some(chunk) = reply.chunk().await.map_err(|_| ClientError::Network)? {
            if chunk.len() > MAX_RESPONSE_BYTES.saturating_sub(body.len()) {
                return Err(ClientError::Response);
            }
            body.extend_from_slice(&chunk);
        }
        serde_json::from_slice(&body).map_err(|_| ClientError::Response)
    }

    fn load<S: DeserializeOwned>(&self, path: &Path) -> Result<Option<S>, ClientError> {
        let file = match fs::File::open(path) {
            Ok(file) => file,
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
                return Ok(None);
            }
            Err(_) => return Err(ClientError::Storage),
        };
        let mut bytes = Zeroizing::new(Vec::new());
        file.take(MAX_DISK_BYTES as u64 + 1)
            .read_to_end(&mut bytes)
            .map_err(|_| ClientError::Storage)?;
        if bytes.len() > MAX_DISK_BYTES {
            return Err(ClientError::Storage);
        }
        serde_json::from_slice(&bytes)
            .map(Some)
            .map_err(|_| ClientError::Storage)
    }

    fn store<S: Serialize>(&self, path: &Path, state: &S) -> Result<(), ClientError> {
        let bytes = Zeroizing::new(serde_json::to_vec(state).map_err(|_| ClientError::Storage)?);
        if bytes.len() > MAX_DISK_BYTES {
            return Err(ClientError::Storage);
        }
        let parent = path.parent().ok_or(ClientError::Storage)?;
        fs::create_dir_all(parent).map_err(|_| ClientError::Storage)?;
        let mut temp = tempfile::NamedTempFile::new_in(parent).map_err(|_| ClientError::Storage)?;
        temp.write_all(&bytes).map_err(|_| ClientError::Storage)?;
        temp.as_file()
            .sync_all()
            .map_err(|_| ClientError::Storage)?;
        temp.persist(path).map_err(|_| ClientError::Storage)?;
        #[cfg(unix)]
        fs::File::open(parent)
            .and_then(|dir| dir.sync_all())
            .map_err(|_| ClientError::Storage)?;
        Ok(())
    }
}

fn local_profile_key(local_id: &str) -> Result<String, ClientError> {
    if local_id.is_empty() || local_id.len() > 512 || local_id.chars().any(char::is_control) {
        return Err(ClientError::ProfileCode);
    }
    Ok(URL_SAFE_NO_PAD.encode(RustCrypto::sha256(local_id.as_bytes())))
}

fn profile_checksum(nonce: &str) -> String {
    let digest = RustCrypto::sha256(nonce.as_bytes());
    format!("{:02x}{:02x}", digest[0], digest[1])
}

fn linked_profile_scope(scope: &str) -> bool {
    scope.strip_prefix("p_").is_some_and(|id| {
        id.len() == 32
            && id
                .bytes()
                .all(|byte| matches!(byte, b'0'..=b'9' | b'a'..=b'f'))
            && profile_checksum(&id[..28]) == id[28..]
    })
}

#[cfg(test)]
mod tests {
    use std::io::{BufRead, BufReader};
    use std::net::{TcpListener, TcpStream};
    use std::sync::{
        Arc,
        atomic::{AtomicBool, Ordering},
    };
    use std::thread;

    use serde_json::{Value, json};

    use super::*;
    use crate::tests::account;
    #[cfg(feature = "live-test")]
    use base64::engine::general_purpose::STANDARD;

    fn answer(mut stream: TcpStream, events: &mut Vec<Value>, lose_next: &AtomicBool) {
        stream
            .set_read_timeout(Some(Duration::from_secs(2)))
            .unwrap();
        let mut reader = BufReader::new(&stream);
        let mut request = String::new();
        if reader.read_line(&mut request).unwrap() == 0 {
            return;
        }
        let mut size = 0;
        loop {
            let mut line = String::new();
            if reader.read_line(&mut line).unwrap() == 0 || line == "\r\n" {
                break;
            }
            if let Some((name, value)) = line.split_once(':') {
                if name.eq_ignore_ascii_case("content-length") {
                    size = value.trim().parse().unwrap();
                }
            }
        }
        let mut body = vec![0; size];
        reader.read_exact(&mut body).unwrap();
        let out = if request.starts_with("POST /api/v1/sync/push ") {
            let body = String::from_utf8(body).unwrap();
            assert!(!body.contains("example.net") && !body.contains("Private title"));
            let body: Value = serde_json::from_str(&body).unwrap();
            let receipts = body["events"].as_array().unwrap().iter().map(|event| {
                let mut event = event.clone();
                let id = event["id"].clone();
                let cursor = if let Some(pos) = events.iter().position(|saved| saved["id"] == id) {
                    assert_eq!(events[pos]["ciphertext"], event["ciphertext"]);
                    pos + 1
                } else {
                    let cursor = events.len() + 1;
                    event["cursor"] = json!(cursor);
                    events.push(event);
                    cursor
                };
                json!({"id": id, "cursor": cursor})
            }).collect::<Vec<_>>();
            if lose_next.swap(false, Ordering::SeqCst) { return; }
            json!({"receipts": receipts})
        } else {
            let after: usize = request.split("after=").nth(1).unwrap().split('&').next().unwrap().parse().unwrap();
            let entries = events.iter().skip(after).take(16).collect::<Vec<_>>();
            json!({"events":entries,"cursor":after+entries.len(),"more":after+entries.len()<events.len(),"key_epoch":1})
        }.to_string();
        write!(stream, "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}", out.len(), out).unwrap();
    }

    #[test]
    fn native_opt_in_is_off_by_default_and_bound_to_server_and_account() {
        let temp = tempfile::tempdir().unwrap();
        let create = |origin: &str, owner: u8| {
            Client::new(
                temp.path(),
                origin,
                &account(owner),
                &account(9),
                1,
                &[7; 32],
            )
            .unwrap()
        };
        let a = create("https://example.net", 1);
        assert_eq!(
            a.browser_data_settings().unwrap(),
            BrowserDataSettings::default()
        );
        let enabled = a.set_browser_data(Kind::History, true).unwrap();
        assert!(enabled.history && !enabled.bookmarks);
        assert!(
            create("https://example.net", 1)
                .browser_data_settings()
                .unwrap()
                .history
        );
        assert!(
            !create("https://example.net", 2)
                .browser_data_settings()
                .unwrap()
                .history
        );
        assert!(
            !create("https://example.org", 1)
                .browser_data_settings()
                .unwrap()
                .history
        );
        assert!(!a.set_browser_data(Kind::History, false).unwrap().history);
    }

    #[test]
    fn profile_link_codes_survive_restart_and_cannot_merge_two_local_profiles() {
        let temp = tempfile::tempdir().unwrap();
        let create = |origin: &str, owner: u8, epoch: u64| {
            Client::new(
                temp.path(),
                origin,
                &account(owner),
                &account(9),
                epoch,
                &[7; 32],
            )
            .unwrap()
        };
        let client = create("https://example.net", 1, 1);
        assert!(client.profile_scope("local-work-id").unwrap().is_none());
        let code = client.create_profile_scope("local-work-id").unwrap();
        assert!(linked_profile_scope(&code));
        let incorrect = format!(
            "{}{}",
            &code[..33],
            if code.ends_with('0') { '1' } else { '0' }
        );
        assert!(matches!(
            client.bind_profile("another", &incorrect),
            Err(ClientError::ProfileCode)
        ));
        assert_eq!(client.create_profile_scope("local-work-id").unwrap(), code);
        assert!(matches!(
            client.bind_profile("another", &code),
            Err(ClientError::ProfileBound)
        ));
        assert!(matches!(
            client.bind_profile("another", "primary"),
            Err(ClientError::ProfileCode)
        ));
        let personal = client.create_profile_scope("personal").unwrap();
        assert_ne!(personal, code);
        assert!(matches!(
            client.bind_profile("local-work-id", &personal),
            Err(ClientError::ProfileBound)
        ));
        drop(client);
        assert_eq!(
            create("https://example.net", 1, 2)
                .profile_scope("local-work-id")
                .unwrap(),
            Some(code)
        );
        assert!(
            create("https://example.org", 1, 1)
                .profile_scope("local-work-id")
                .unwrap()
                .is_none()
        );
        assert!(
            create("https://example.net", 2, 1)
                .profile_scope("local-work-id")
                .unwrap()
                .is_none()
        );
    }

    #[test]
    fn two_clients_share_edits_and_removals_after_a_lost_http_response() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let lose_next = Arc::new(AtomicBool::new(true));
        let stopped = Arc::new(AtomicBool::new(false));
        listener.set_nonblocking(true).unwrap();
        let server = {
            let stopped = stopped.clone();
            thread::spawn(move || {
                let mut events = Vec::new();
                while !stopped.load(Ordering::SeqCst) {
                    match listener.accept() {
                        Ok((stream, _)) => answer(stream, &mut events, &lose_next),
                        Err(err) if err.kind() == std::io::ErrorKind::WouldBlock => {
                            thread::sleep(Duration::from_millis(5))
                        }
                        Err(err) => panic!("{err}"),
                    }
                }
                events
            })
        };
        let build = |dir: &Path, token: u8| {
            let mut client = Client::new(
                dir,
                &format!("https://{addr}"),
                &account(1),
                &account(token),
                1,
                &[7; 32],
            )
            .unwrap();
            client.origin = format!("http://{addr}");
            client.http = reqwest::Client::builder()
                .no_proxy()
                .timeout(Duration::from_secs(1))
                .build()
                .unwrap();
            client
        };
        let desktop = tempfile::tempdir().unwrap();
        let phone = tempfile::tempdir().unwrap();
        let saved_link = SavedLink {
            url: "https://example.net/private".into(),
            title: "Private title".into(),
            tags: vec!["tag".into()],
            description: "Private description".into(),
        };
        let first = build(desktop.path(), 3)
            .execute(Command::Save {
                id: None,
                link: saved_link.clone(),
            })
            .unwrap();
        assert_eq!(first.rows.len(), 1);
        assert!(matches!(first.status, Status::Offline) || matches!(first.status, Status::Synced));
        let resumed = build(desktop.path(), 3).execute(Command::Refresh).unwrap();
        assert_eq!(resumed.pending, 0);
        let phone_client = build(phone.path(), 4);
        let incoming = phone_client.execute(Command::Refresh).unwrap();
        assert_eq!(incoming.rows.len(), 1);
        let id = incoming.rows[0].id.clone();
        let new_link = SavedLink {
            title: "Edited".into(),
            ..saved_link
        };
        phone_client
            .execute(Command::Save {
                id: Some(id.clone()),
                link: new_link,
            })
            .unwrap();
        let desktop_client = build(desktop.path(), 3);
        assert_eq!(
            desktop_client.execute(Command::Refresh).unwrap().rows[0]
                .link
                .title,
            "Edited"
        );
        desktop_client.execute(Command::Remove { id }).unwrap();
        assert!(
            phone_client
                .execute(Command::Refresh)
                .unwrap()
                .rows
                .is_empty()
        );
        stopped.store(true, Ordering::SeqCst);
        assert_eq!(server.join().unwrap().len(), 3);
    }
    #[test]
    #[cfg(feature = "live-test")]
    fn saved_links_exchange_with_laravel_and_postgresql() {
        let endpoint = std::env::var("ORLO_TEST_LINKS_ORIGIN").unwrap();
        let authority = endpoint.strip_prefix("http://127.0.0.1:").unwrap();
        let _: u16 = authority.parse().unwrap();
        let key = [42; 32];
        let http = reqwest::Client::builder().no_proxy().build().unwrap();
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        let (account, first_token, second_token) = runtime.block_on(async {
            let post = |path: &str, token: Option<&str>, body: Value| {
                let mut req = http.post(format!("{endpoint}/api/v1{path}"))
                    .header("Content-Type","application/json").header("Accept","application/json");
                if let Some(token) = token { req = req.bearer_auth(token); }
                req.body(body.to_string())
            };
            let random = || {
                let mut bytes = [0; 32];
                RustCrypto::fill_random(&mut bytes).unwrap();
                URL_SAFE_NO_PAD.encode(bytes)
            };
            async fn response(req: reqwest::RequestBuilder, expected: u16) -> Value {
                let reply = req.send().await.unwrap();
                assert_eq!(reply.status().as_u16(), expected);
                if expected == 204 { return Value::Null; }
                serde_json::from_slice(&reply.bytes().await.unwrap()).unwrap()
            }
            let first = random();
            let second = random();
            let registration = response(post("/accounts/register", Some(&first), json!({"device_name":"Desktop fixture"})), 201).await;
            let relay = response(http.post(format!("{endpoint}/api/v1/pairings")), 201).await;
            let path = format!("/pairings/{}", relay["id"].as_str().unwrap());
            let desktop_role = relay["desktop_token"].as_str().unwrap();
            let phone_role = relay["phone_token"].as_str().unwrap();
            for role in [desktop_role, phone_role] {
                let frame = STANDARD.encode(crate::identifier(&random()).unwrap());
                response(post(&format!("{path}/frames"), Some(role), json!({"sequence":1,"body":frame})), 204).await;
            }
            let claim = random();
            let digest = URL_SAFE_NO_PAD.encode(RustCrypto::sha256(&crate::identifier(&claim).unwrap()));
            response(post(&format!("{path}/approve"), Some(&first), json!({"role_token":desktop_role,"claim_digest":digest})), 200).await;
            let receipt = response(post(&format!("{path}/claim"), Some(phone_role), json!({"claim_secret":claim,"device_name":"Android fixture","device_token":second})), 201).await;
            assert_eq!(receipt["account_id"], registration["account_id"]);
            (registration["account_id"].as_str().unwrap().to_owned(), first, second)
        });
        let temp = tempfile::tempdir().unwrap();
        let create = |dir: &str, token: &str| {
            let mut client = Client::new(
                &temp.path().join(dir),
                &format!("https://127.0.0.1:{authority}"),
                &account,
                token,
                1,
                &key,
            )
            .unwrap();
            client.origin = endpoint.clone();
            client.http = reqwest::Client::builder()
                .no_proxy()
                .timeout(Duration::from_secs(2))
                .build()
                .unwrap();
            client
        };
        let desktop = create("desktop", &first_token);
        let phone = create("phone", &second_token);
        let saved = SavedLink {
            url: "https://example.net/private".into(),
            title: "Private title".into(),
            tags: vec!["tag".into()],
            description: "Private description".into(),
        };
        let view = desktop
            .execute(Command::Save {
                id: None,
                link: saved.clone(),
            })
            .unwrap();
        assert!(matches!(view.status, Status::Synced), "{:?}", view.status);
        let id = view.rows[0].id.clone();
        let received = phone.execute(Command::Refresh).unwrap();
        assert_eq!(received.rows.len(), 1);
        assert_eq!(received.rows[0].link, saved);
        let changed = SavedLink {
            title: "Phone edit".into(),
            ..saved
        };
        assert!(matches!(
            phone
                .execute(Command::Save {
                    id: Some(id.clone()),
                    link: changed.clone()
                })
                .unwrap()
                .status,
            Status::Synced
        ));
        assert_eq!(
            desktop.execute(Command::Refresh).unwrap().rows[0].link,
            changed
        );
        assert!(matches!(
            desktop.execute(Command::Remove { id }).unwrap().status,
            Status::Synced
        ));
        assert!(phone.execute(Command::Refresh).unwrap().rows.is_empty());
        use crate::{bookmarks, history};
        let visit = history::Visit {
            url: "https://example.net/history".into(),
            title: "Normal history".into(),
            visited_at_ms: 1_800_000_000_000,
        };
        let batch = || CategoryBatch {
            sequence: 1,
            changes: vec![history::Operation::Record {
                visits: vec![visit.clone()],
            }],
        };
        let pending = desktop
            .execute_category_batch::<history::Projection>("primary", Some(batch()), false)
            .unwrap();
        assert_eq!(pending.accepted_batch, Some(1));
        assert_eq!(pending.pending, 1);
        let sent = create("desktop", &first_token)
            .execute_category_batch::<history::Projection>("primary", Some(batch()), true)
            .unwrap();
        assert!(matches!(sent.status, Status::Synced));
        assert_eq!(sent.pending, 0);
        let received = phone
            .execute_category_batch::<history::Projection>("primary", None, true)
            .unwrap();
        assert_eq!(
            received.projection.visits().collect::<Vec<_>>(),
            [visit.clone()]
        );
        let isolated = phone
            .execute_category_batch::<history::Projection>("other", None, true)
            .unwrap();
        assert_eq!(isolated.projection.visits().count(), 0);
        assert_eq!(received.cursor, isolated.cursor);
        let erased = history::forget(&visit.url, visit.visited_at_ms).unwrap();
        phone
            .execute_category_batch::<history::Projection>(
                "primary",
                Some(CategoryBatch {
                    sequence: 1,
                    changes: vec![erased],
                }),
                true,
            )
            .unwrap();
        assert_eq!(
            desktop
                .execute_category_batch::<history::Projection>("primary", None, true)
                .unwrap()
                .projection
                .visits()
                .count(),
            0
        );

        let folder = bookmarks::Entry {
            id: "00000000-0000-4000-8000-000000000001".into(),
            root: bookmarks::Root::Toolbar,
            parent: None,
            title: "Encrypted folder".into(),
            url: None,
            position: 0,
        };
        let favorite = bookmarks::Entry {
            id: "00000000-0000-4000-8000-000000000002".into(),
            root: bookmarks::Root::Toolbar,
            parent: Some(folder.id.clone()),
            title: "Encrypted favorite".into(),
            url: Some("https://example.net/bookmark".into()),
            position: 0,
        };
        let before = bookmarks::Snapshot::capture(Vec::new()).unwrap();
        let snapshot =
            bookmarks::Snapshot::capture(vec![folder.clone(), favorite.clone()]).unwrap();
        desktop
            .execute_category_batch::<bookmarks::Projection>(
                "primary",
                Some(CategoryBatch {
                    sequence: 1,
                    changes: snapshot.operations_since(&before),
                }),
                true,
            )
            .unwrap();
        let received = phone
            .execute_category_batch::<bookmarks::Projection>("primary", None, true)
            .unwrap();
        let rows = received.projection.tree();
        assert!(rows.contains(&folder) && rows.contains(&favorite));
        let folder_only = bookmarks::Snapshot::capture(vec![folder.clone()]).unwrap();
        phone
            .execute_category_batch::<bookmarks::Projection>(
                "primary",
                Some(CategoryBatch {
                    sequence: 1,
                    changes: folder_only.operations_since(&snapshot),
                }),
                true,
            )
            .unwrap();
        let rows = desktop
            .execute_category_batch::<bookmarks::Projection>("primary", None, true)
            .unwrap()
            .projection
            .tree();
        assert_eq!(rows, [folder.clone()]);
        let scope = desktop.create_profile_scope("desktop-work").unwrap();
        phone.bind_profile("phone-work", &scope).unwrap();
        let fresh = create("phone", &second_token);
        assert_eq!(
            fresh.profile_scope("phone-work").unwrap().as_deref(),
            Some(scope.as_str())
        );
        let local = |private| history::SourceVisit {
            url: "https://example.net/work",
            title: "Work history",
            visited_at_ms: 1_800_000_000_001,
            private,
        };
        history::refresh_scoped(&desktop, &scope, 1_800_000_000_010, [local(true)]).unwrap();
        assert_eq!(
            fresh
                .execute_category_batch::<history::Projection>(&scope, None, true)
                .unwrap()
                .projection
                .visits()
                .count(),
            0
        );
        history::refresh_scoped(&desktop, &scope, 1_800_000_000_010, [local(false)]).unwrap();
        assert_eq!(
            fresh
                .execute_category_batch::<history::Projection>(&scope, None, true)
                .unwrap()
                .projection
                .visits()
                .count(),
            1
        );
        assert_eq!(
            fresh
                .execute_category_batch::<history::Projection>("primary", None, true)
                .unwrap()
                .projection
                .visits()
                .count(),
            0
        );
        history::refresh(&desktop, 1_800_000_000_010, [local(false)]).unwrap();
        history::queue_scoped(
            &phone,
            &scope,
            history::forget("https://example.net/work", 1_800_000_000_005).unwrap(),
        )
        .unwrap();
        history::refresh_scoped(&phone, &scope, 1_800_000_000_010, []).unwrap();
        assert_eq!(
            desktop
                .execute_category_batch::<history::Projection>(&scope, None, true)
                .unwrap()
                .projection
                .visits()
                .count(),
            0
        );
        assert_eq!(
            desktop
                .execute_category_batch::<history::Projection>("primary", None, true)
                .unwrap()
                .projection
                .visits()
                .count(),
            1
        );
        let work_cp =
            bookmarks::scoped_checkpoint_file(temp.path(), &endpoint, &account, 1, &scope);
        assert_ne!(
            work_cp,
            bookmarks::checkpoint_file(temp.path(), &endpoint, &account, 1)
        );
        assert!(matches!(
            bookmarks::cycle_scoped(
                &desktop,
                &work_cp,
                &scope,
                || Ok(snapshot.clone()),
                |_, _| unreachable!()
            )
            .unwrap(),
            Status::Synced
        ));
        let work_tree = fresh
            .execute_category_batch::<bookmarks::Projection>(&scope, None, true)
            .unwrap()
            .projection
            .tree();
        assert!(work_tree.contains(&favorite));
        let primary_tree = fresh
            .execute_category_batch::<bookmarks::Projection>("primary", None, true)
            .unwrap()
            .projection
            .tree();
        assert!(!primary_tree.contains(&favorite));

        let project = desktop.create_profile_scope("desktop-project").unwrap();
        phone.bind_profile("phone-project", &project).unwrap();
        let now = 1_800_000_000_020;
        let shared_url = "https://example.net/shared";
        let record = |title| history::SourceVisit {
            url: shared_url,
            title,
            visited_at_ms: now - 1,
            private: false,
        };
        history::refresh_scoped(&desktop, &scope, now, [record("Work")]).unwrap();
        history::refresh_scoped(&desktop, &project, now, [record("Project")]).unwrap();
        for (remote, title) in [(&scope, "Work"), (&project, "Project")] {
            let from_cloud = history::refresh_scoped(&phone, remote, now, []).unwrap();
            assert!(matches!(from_cloud.status, Status::Synced));
            assert!(
                from_cloud
                    .projection
                    .visits()
                    .any(|visit| visit.url == shared_url && visit.title == title)
            );
        }

        let pending =
            history::queue_scoped(&phone, &project, history::forget(shared_url, now).unwrap())
                .unwrap();
        assert_eq!(pending.pending, 1);
        assert!(
            desktop
                .execute_category_batch::<history::Projection>(&project, None, true)
                .unwrap()
                .projection
                .visits()
                .any(|visit| visit.url == shared_url)
        );

        let restarted = create("phone", &second_token);
        for id in ["phone-work", "phone-project"] {
            let linked = restarted.profile_scope(id).unwrap().unwrap();
            let synced = history::refresh_scoped(&restarted, &linked, now, []).unwrap();
            assert!(matches!(synced.status, Status::Synced));
            assert_eq!(synced.pending, 0);
        }
        let has_visit = |linked: &str| {
            desktop
                .execute_category_batch::<history::Projection>(linked, None, true)
                .unwrap()
                .projection
                .visits()
                .any(|visit| visit.url == shared_url)
        };
        assert!(has_visit(&scope));
        assert!(!has_visit(&project));
        assert!(!has_visit("primary"));
        assert!(matches!(
            phone.execute(Command::Refresh).unwrap().status,
            Status::Synced
        ));

        let open = open_tabs::tab("https://example.net/current", "On the Mac").unwrap();
        let private = Tab {
            url: "file:///private.txt".into(),
            title: "Not shared".into(),
        };
        assert!(!desktop.browser_data_settings().unwrap().open_tabs);
        assert!(matches!(
            desktop
                .publish_open_tabs(&scope, vec![open.clone(), private])
                .unwrap(),
            Status::Synced
        ));
        let phone_view = phone.read_open_tabs(&scope, true).unwrap();
        assert_eq!(phone_view.projection.visible()[0].tabs, [open.clone()]);
        assert_eq!(phone_view.pending, 0);
        assert!(
            phone
                .read_open_tabs(&project, true)
                .unwrap()
                .projection
                .visible()
                .is_empty()
        );
        assert!(
            phone
                .read_open_tabs("primary", true)
                .unwrap()
                .projection
                .visible()
                .is_empty()
        );
        desktop.publish_open_tabs(&scope, vec![open]).unwrap();
        assert_eq!(
            phone.read_open_tabs(&scope, true).unwrap().cursor,
            phone_view.cursor
        );

        // A pending positive snapshot written while offline must not be sent on opt-out.
        let mut offline = create("desktop", &first_token);
        offline.origin = "http://127.0.0.1:0".to_owned();
        let later = open_tabs::tab("https://example.net/offline", "Queued offline").unwrap();
        assert!(matches!(
            offline.publish_open_tabs(&scope, vec![later]).unwrap(),
            Status::Offline
        ));
        assert!(matches!(
            desktop.clear_open_tabs(&scope).unwrap(),
            Status::Synced
        ));
        let cleared = restarted.read_open_tabs(&scope, true).unwrap();
        assert!(cleared.projection.visible().is_empty());
        assert_eq!(cleared.cursor, phone_view.cursor + 1);
        assert!(restarted.execute(Command::Refresh).unwrap().rows.is_empty());
    }
}
