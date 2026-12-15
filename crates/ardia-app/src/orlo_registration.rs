use std::time::Duration;

use base64::{Engine as _, engine::general_purpose::URL_SAFE_NO_PAD};
use serde::{Deserialize, Serialize};
use sha2::{Digest as _, Sha256};
use zeroize::Zeroizing;

use crate::secrets::{SecretRead, SecretStore};

const MAX_RECEIPT: usize = 2048;
const STORE_ERROR: &str = "Volta couldn't access the system credential store.";
static REGISTRATION: parking_lot::Mutex<()> = parking_lot::Mutex::new(());

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct LocalRegistration {
    token: String,
    vault_key: String,
    receipt: Option<Receipt>,
}
impl Drop for LocalRegistration {
    fn drop(&mut self) {
        use zeroize::Zeroize as _;
        self.token.zeroize();
        self.vault_key.zeroize();
    }
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Receipt {
    account_id: String,
    device_id: String,
    key_epoch: u64,
}

fn random_secret() -> Result<String, String> {
    let mut secret = Zeroizing::new([0u8; 32]);
    rustls::crypto::ring::default_provider()
        .secure_random
        .fill(&mut *secret)
        .map_err(|_| "Volta couldn't generate a device credential.".to_owned())?;
    Ok(URL_SAFE_NO_PAD.encode(&*secret))
}

fn is_secret(text: &str) -> bool {
    text.len() == 43
        && URL_SAFE_NO_PAD
            .decode(text)
            .map(Zeroizing::new)
            .is_ok_and(|bytes| bytes.len() == 32)
}

fn valid_receipt(receipt: &Receipt) -> bool {
    is_secret(&receipt.account_id) && is_secret(&receipt.device_id) && receipt.key_epoch > 0
}

fn store_id(origin: &str) -> String {
    format!("orlo.server-registration.v1.{:x}", Sha256::digest(origin))
}

fn load(store: &SecretStore, id: &str) -> Result<Option<LocalRegistration>, String> {
    match store.read(id) {
        SecretRead::Missing => Ok(None),
        SecretRead::Error => Err(STORE_ERROR.into()),
        SecretRead::Found(raw) => {
            let raw = Zeroizing::new(raw);
            let record: LocalRegistration =
                serde_json::from_str(&raw).map_err(|_| STORE_ERROR.to_owned())?;
            if !is_secret(&record.token)
                || !is_secret(&record.vault_key)
                || record.receipt.as_ref().is_some_and(|r| !valid_receipt(r))
            {
                return Err(STORE_ERROR.into());
            }
            Ok(Some(record))
        }
    }
}

fn save(store: &SecretStore, id: &str, record: &LocalRegistration) -> Result<(), String> {
    let encoded =
        Zeroizing::new(serde_json::to_string(record).map_err(|_| STORE_ERROR.to_owned())?);
    if store.set(id, &encoded) {
        Ok(())
    } else {
        Err(STORE_ERROR.into())
    }
}

pub(crate) fn pairing_secrets(
    origin: &str,
) -> Result<(Zeroizing<String>, Zeroizing<String>, String, u64), String> {
    let _guard = REGISTRATION.lock();
    let record =
        load(&SecretStore::keychain(), &store_id(origin))?.ok_or("Register this Mac first.")?;
    let receipt = record.receipt.as_ref().ok_or("Register this Mac first.")?;
    Ok((
        Zeroizing::new(record.token.clone()),
        Zeroizing::new(record.vault_key.clone()),
        receipt.account_id.clone(),
        receipt.key_epoch,
    ))
}

pub(crate) fn run(origin: &str, create: bool) -> Result<bool, String> {
    let origin = ardia_state::settings::normalize_orlo_sync_server(origin)
        .ok_or_else(|| "Save an HTTPS server address first.".to_owned())?;
    let _guard = REGISTRATION.lock();
    let store = SecretStore::keychain();
    let id = store_id(&origin);
    let known = load(&store, &id)?;
    if known.as_ref().is_some_and(|r| r.receipt.is_some()) {
        return Ok(true);
    }
    if !create {
        return Ok(false);
    }
    let mut pending = match known {
        Some(record) => record,
        None => {
            let record = LocalRegistration {
                token: random_secret()?,
                vault_key: random_secret()?,
                receipt: None,
            };
            // Persist first, so transport failure or process restart reuses the same credential.
            save(&store, &id, &record)?;
            record
        }
    };
    let runtime = tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .map_err(|_| "Volta couldn't start the registration request.".to_owned())?;
    pending.receipt = Some(runtime.block_on(register(&origin, &pending.token))?);
    save(&store, &id, &pending)?;
    Ok(true)
}

async fn register(origin: &str, token: &str) -> Result<Receipt, String> {
    let client = reqwest::Client::builder()
        .use_rustls_tls()
        .https_only(true)
        .redirect_policy(reqwest::redirect::Policy::none())
        .connect_timeout(Duration::from_secs(8))
        .timeout(Duration::from_secs(15))
        .build()
        .map_err(|_| "Volta couldn't start the registration request.".to_owned())?;
    // Only the device credential and a generic label are sent. The vault key is never sent.
    let mut response = client
        .post(format!("{origin}/api/v1/accounts/register"))
        .bearer_auth(token)
        .header("Content-Type", "application/json")
        .header("Accept", "application/json")
        .body(r#"{"device_name":"Volta Desktop"}"#)
        .send()
        .await
        .map_err(|_| "Couldn't reach the Volta server. Try again.".to_owned())?;
    match response.status().as_u16() {
        201 => {}
        404 => return Err("This server doesn't offer new device registration.".into()),
        409 => return Err("The server no longer accepts this device credential.".into()),
        429 => return Err("The server is limiting registrations. Try again later.".into()),
        _ => return Err("The Volta server didn't accept the registration.".into()),
    }
    let mut body = Vec::new();
    while let Some(chunk) = response
        .chunk()
        .await
        .map_err(|_| "The server's reply was interrupted. Try again.".to_owned())?
    {
        if chunk.len() > MAX_RECEIPT.saturating_sub(body.len()) {
            return Err("The server sent an invalid registration receipt.".into());
        }
        body.extend_from_slice(&chunk);
    }
    let receipt: Receipt = serde_json::from_slice(&body)
        .map_err(|_| "The server sent an invalid registration receipt.".to_owned())?;
    if !valid_receipt(&receipt) {
        return Err("The server sent an invalid registration receipt.".into());
    }
    Ok(receipt)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn credentials_have_the_expected_wire_format() {
        let first = random_secret().unwrap();
        let second = random_secret().unwrap();
        assert_ne!(first, second);
        assert!(is_secret(&first));
        assert!(!is_secret("should-not-be-accepted"));
    }

    #[test]
    fn pending_record_survives_reopening_the_local_store() {
        let temp = tempfile::tempdir().unwrap();
        let id = store_id("https://sync.example");
        let record = LocalRegistration {
            token: random_secret().unwrap(),
            vault_key: random_secret().unwrap(),
            receipt: None,
        };
        save(&SecretStore::isolated(temp.path().into()), &id, &record).unwrap();
        let restored = load(&SecretStore::isolated(temp.path().into()), &id)
            .unwrap()
            .unwrap();
        assert!(restored.token == record.token);
        assert!(restored.vault_key == record.vault_key);
        assert!(restored.token != restored.vault_key);
        assert!(restored.receipt.is_none());
    }

    #[test]
    fn server_origins_keep_credentials_separate() {
        assert_ne!(store_id("https://one.test"), store_id("https://two.test"));
        let receipt = Receipt {
            account_id: random_secret().unwrap(),
            device_id: random_secret().unwrap(),
            key_epoch: 0,
        };
        assert!(!valid_receipt(&receipt));
    }
}
