use ardia_crypto::{Crypto, NONCE_BYTES, RustCrypto, TAG_BYTES};
use base64::{
    Engine as _,
    engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD},
};
use serde::{Deserialize, Serialize};
use thiserror::Error;
use zeroize::Zeroizing;

const VERSION: u8 = 1;
const DOMAIN: &[u8] = b"orlo-sync/events/v1";
pub const MAX_EVENT_BYTES: usize = 64 * 1024;
pub const MAX_PLAINTEXT_BYTES: usize = MAX_EVENT_BYTES - 1 - NONCE_BYTES - TAG_BYTES;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Error)]
pub enum EventError {
    #[error("invalid sync event")]
    Format,
    #[error("sync event could not be authenticated")]
    Authentication,
    #[error("could not create sync event")]
    Crypto,
    #[error("sync page is not contiguous")]
    Cursor,
    #[error("sync queue is full")]
    QueueFull,
    #[error("invalid sync receipt")]
    Receipt,
}

#[derive(Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct PushEvent {
    pub id: String,
    pub key_epoch: u64,
    pub ciphertext: String,
}

#[derive(Deserialize)]
pub struct PulledEvent {
    pub id: String,
    pub cursor: u64,
    pub key_epoch: u64,
    pub ciphertext: String,
}

#[derive(Deserialize)]
pub struct PullPage {
    pub events: Vec<PulledEvent>,
    pub cursor: u64,
    pub more: bool,
    pub key_epoch: u64,
}

pub struct EventCipher {
    account: [u8; 32],
    key: Zeroizing<[u8; 32]>,
    epoch: u64,
}

impl EventCipher {
    pub fn new(account_id: &str, epoch: u64, vault_key: &[u8; 32]) -> Result<Self, EventError> {
        let account = identifier(account_id)?;
        if epoch == 0 || epoch > i64::MAX as u64 {
            return Err(EventError::Format);
        }
        let mut key = Zeroizing::new([0; 32]);
        let mut salt = [0; 40];
        salt[..32].copy_from_slice(&account);
        salt[32..].copy_from_slice(&epoch.to_be_bytes());
        RustCrypto::hkdf_sha256(vault_key, &salt, DOMAIN, &mut *key)
            .map_err(|_| EventError::Crypto)?;
        Ok(Self {
            account,
            key,
            epoch,
        })
    }

    pub fn seal(&self, plaintext: &[u8]) -> Result<PushEvent, EventError> {
        if plaintext.is_empty() || plaintext.len() > MAX_PLAINTEXT_BYTES {
            return Err(EventError::Format);
        }
        let mut event = [0; 32];
        let mut nonce = [0; NONCE_BYTES];
        RustCrypto::fill_random(&mut event).map_err(|_| EventError::Crypto)?;
        RustCrypto::fill_random(&mut nonce).map_err(|_| EventError::Crypto)?;
        let sealed = RustCrypto::aes256gcm_seal(&self.key, &nonce, &self.aad(&event), plaintext)
            .map_err(|_| EventError::Crypto)?;
        let mut envelope = Vec::with_capacity(1 + NONCE_BYTES + sealed.len());
        envelope.push(VERSION);
        envelope.extend_from_slice(&nonce);
        envelope.extend_from_slice(&sealed);
        Ok(PushEvent {
            id: URL_SAFE_NO_PAD.encode(event),
            key_epoch: self.epoch,
            ciphertext: STANDARD.encode(envelope),
        })
    }

    pub fn open(&self, event: &PulledEvent) -> Result<Zeroizing<Vec<u8>>, EventError> {
        if event.key_epoch != self.epoch || event.ciphertext.len() > MAX_EVENT_BYTES.div_ceil(3) * 4
        {
            return Err(EventError::Format);
        }
        let id = identifier(&event.id)?;
        let data = STANDARD
            .decode(&event.ciphertext)
            .map_err(|_| EventError::Format)?;
        if data.len() > MAX_EVENT_BYTES
            || data.len() <= 1 + NONCE_BYTES + TAG_BYTES
            || data[0] != VERSION
        {
            return Err(EventError::Format);
        }
        let (nonce, sealed) = data[1..].split_at(NONCE_BYTES);
        let nonce = nonce.try_into().map_err(|_| EventError::Format)?;
        RustCrypto::aes256gcm_open(&self.key, nonce, &self.aad(&id), sealed)
            .map_err(|_| EventError::Authentication)
    }

    pub fn open_page(
        &self,
        after: u64,
        page: &PullPage,
    ) -> Result<Vec<Zeroizing<Vec<u8>>>, EventError> {
        if page.key_epoch != self.epoch || page.events.len() > 16 {
            return Err(EventError::Format);
        }
        if page.events.last().map_or(after, |event| event.cursor) != page.cursor
            || page.more && page.events.is_empty()
        {
            return Err(EventError::Cursor);
        }
        let mut cursor = after;
        let mut opened = Vec::with_capacity(page.events.len());
        for event in &page.events {
            if cursor.checked_add(1) != Some(event.cursor) {
                return Err(EventError::Cursor);
            }
            cursor = event.cursor;
            opened.push(self.open(event)?);
        }
        Ok(opened)
    }

    fn aad(&self, event: &[u8; 32]) -> Vec<u8> {
        let mut aad = DOMAIN.to_vec();
        aad.push(VERSION);
        aad.extend_from_slice(&self.account);
        aad.extend_from_slice(&self.epoch.to_be_bytes());
        aad.extend_from_slice(event);
        aad
    }
}

fn identifier(value: &str) -> Result<[u8; 32], EventError> {
    if value.len() != 43 {
        return Err(EventError::Format);
    }
    URL_SAFE_NO_PAD
        .decode(value)
        .map_err(|_| EventError::Format)?
        .try_into()
        .map_err(|_| EventError::Format)
}

#[cfg(test)]
mod tests {
    use super::*;

    pub(super) fn account(byte: u8) -> String {
        URL_SAFE_NO_PAD.encode([byte; 32])
    }

    fn pull(event: PushEvent, cursor: u64) -> PulledEvent {
        PulledEvent {
            id: event.id,
            cursor,
            ciphertext: event.ciphertext,
            key_epoch: event.key_epoch,
        }
    }

    #[test]
    fn paired_devices_open_the_same_envelope() {
        let desktop = EventCipher::new(&account(1), 1, &[7; 32]).unwrap();
        let phone = EventCipher::new(&account(1), 1, &[7; 32]).unwrap();
        let link = br#"{"url":"https://example.net/private","title":"Link"}"#;
        let first = desktop.seal(link).unwrap();
        let second = desktop.seal(link).unwrap();
        assert_ne!(first.id, second.id);
        assert_ne!(first.ciphertext, second.ciphertext);
        assert_eq!(&*phone.open(&pull(first, 1)).unwrap(), link);
    }

    #[test]
    fn rejects_modified_ciphertext_or_context() {
        let cipher = EventCipher::new(&account(1), 1, &[7; 32]).unwrap();
        let original = cipher.seal(b"bookmark").unwrap();
        let different_account = EventCipher::new(&account(2), 1, &[7; 32]).unwrap();
        let mut event = pull(original.clone(), 1);
        assert_eq!(
            different_account.open(&event),
            Err(EventError::Authentication)
        );
        event.id = account(3);
        assert_eq!(cipher.open(&event), Err(EventError::Authentication));
        event = pull(original.clone(), 1);
        let mut bytes = STANDARD.decode(&event.ciphertext).unwrap();
        *bytes.last_mut().unwrap() ^= 1;
        event.ciphertext = STANDARD.encode(bytes);
        assert_eq!(cipher.open(&event), Err(EventError::Authentication));
        let next_epoch = EventCipher::new(&account(1), 2, &[7; 32]).unwrap();
        event = pull(original, 1);
        event.key_epoch = 2;
        assert_eq!(next_epoch.open(&event), Err(EventError::Authentication));
    }

    #[test]
    fn cannot_advance_a_page_with_a_gap() {
        let cipher = EventCipher::new(&account(1), 1, &[7; 32]).unwrap();
        let mut page = PullPage {
            events: vec![
                pull(cipher.seal(b"link one").unwrap(), 11),
                pull(cipher.seal(b"link two").unwrap(), 12),
            ],
            cursor: 12,
            more: false,
            key_epoch: 1,
        };
        assert_eq!(cipher.open_page(10, &page).unwrap().len(), 2);
        page.events[1].cursor = 13;
        page.cursor = 13;
        assert_eq!(cipher.open_page(10, &page), Err(EventError::Cursor));
    }
}

pub mod browser_data;
pub mod history;
pub mod bookmarks;
pub mod category;
pub mod client;
pub mod links;
pub mod open_tabs;
pub mod session;
