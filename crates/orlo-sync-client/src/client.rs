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

use crate::links::{LinkChange, SavedLink};
use crate::session::{Receipt, Session};
use crate::{EventCipher, EventError, PullPage};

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
    #[error("Orlo could not open the saved link collection.")]
    Storage,
    #[error("Orlo could not save this link.")]
    Event(#[from] EventError),
    #[error("Orlo could not open the linked account.")]
    Credential,
    #[error("Orlo could not contact the sync server.")]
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

    pub fn execute(&self, command: Command) -> Result<ResultView, ClientError> {
        let _guard = LOCAL.lock().map_err(|_| ClientError::Storage)?;
        let mut state = self.load()?;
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
            self.store(&next)?;
            state = next;
        }
        let outcome = self.runtime.block_on(async {
            tokio::time::timeout(Duration::from_secs(20), self.sync(&mut state)).await
        });
        let status = match outcome {
            Ok(Ok(status)) => status,
            Err(_) | Ok(Err(ClientError::Network)) => Status::Offline,
            Ok(Err(ClientError::AccountChanged)) => Status::AccountChanged,
            Ok(Err(ClientError::Event(_) | ClientError::Response)) => Status::Rejected,
            Ok(Err(other)) => return Err(other),
        };
        self.view(&state, status)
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

    async fn sync(&self, state: &mut Session) -> Result<Status, ClientError> {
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
            if !self.pull_until(state, target).await? {
                return Ok(Status::More);
            }
            let next = state.accept_receipts(&ack.receipts)?;
            self.store(&next)?;
            *state = next;
        }
        Ok(
            if self.pull_until(state, 0).await? && state.pending_count() == 0 {
                Status::Synced
            } else {
                Status::More
            },
        )
    }

    async fn pull_until(&self, state: &mut Session, target: u64) -> Result<bool, ClientError> {
        for _ in 0..MAX_PAGES {
            if target != 0 && state.confirmed().cursor() >= target {
                return Ok(true);
            }
            let path = format!("/sync/pull?after={}&limit=16", state.confirmed().cursor());
            let page: PullPage = self.request(&path, None).await?;
            let next = state.accept_page(&self.cipher, &page)?;
            if next.confirmed().cursor() != state.confirmed().cursor() {
                self.store(&next)?;
                *state = next;
            }
            if !page.more {
                return Ok(state.confirmed().cursor() >= target);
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

    fn load(&self) -> Result<Session, ClientError> {
        let file = match fs::File::open(&self.path) {
            Ok(file) => file,
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
                return Ok(Session::new(&self.cipher));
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
        serde_json::from_slice(&bytes).map_err(|_| ClientError::Storage)
    }

    fn store(&self, state: &Session) -> Result<(), ClientError> {
        let bytes = Zeroizing::new(serde_json::to_vec(state).map_err(|_| ClientError::Storage)?);
        if bytes.len() > MAX_DISK_BYTES {
            return Err(ClientError::Storage);
        }
        let parent = self.path.parent().ok_or(ClientError::Storage)?;
        fs::create_dir_all(parent).map_err(|_| ClientError::Storage)?;
        let mut temp = tempfile::NamedTempFile::new_in(parent).map_err(|_| ClientError::Storage)?;
        temp.write_all(&bytes).map_err(|_| ClientError::Storage)?;
        temp.as_file()
            .sync_all()
            .map_err(|_| ClientError::Storage)?;
        temp.persist(&self.path).map_err(|_| ClientError::Storage)?;
        #[cfg(unix)]
        fs::File::open(parent)
            .and_then(|dir| dir.sync_all())
            .map_err(|_| ClientError::Storage)?;
        Ok(())
    }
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
    }
}
