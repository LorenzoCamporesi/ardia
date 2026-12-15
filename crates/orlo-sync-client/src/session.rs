use std::collections::{BTreeMap, VecDeque};

use base64::{Engine as _, engine::general_purpose::URL_SAFE_NO_PAD};
use serde::{Deserialize, Serialize};

use crate::links::{LinkChange, LinkState, SavedLink};
use crate::{EventCipher, EventError, PullPage, PulledEvent, PushEvent};

pub const BATCH_SIZE: usize = 16;
pub(crate) const MAX_PENDING: usize = 512;

#[derive(Clone, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub struct Session {
    account: String,
    epoch: u64,
    confirmed: LinkState,
    pending: VecDeque<PushEvent>,
}

#[derive(Deserialize)]
pub struct Receipt {
    pub id: String,
    pub cursor: u64,
}

impl Session {
    pub fn new(cipher: &EventCipher) -> Self {
        Self {
            account: URL_SAFE_NO_PAD.encode(cipher.account),
            epoch: cipher.epoch,
            confirmed: LinkState::default(),
            pending: VecDeque::new(),
        }
    }

    pub fn confirmed(&self) -> &LinkState {
        &self.confirmed
    }

    pub fn pending_count(&self) -> usize {
        self.pending.len()
    }

    pub fn preview(&self, cipher: &EventCipher) -> Result<BTreeMap<String, SavedLink>, EventError> {
        self.check_cipher(cipher)?;
        let mut links = self.confirmed.links().clone();
        for entry in &self.pending {
            let payload = cipher.open(&PulledEvent {
                id: entry.id.clone(),
                cursor: 0,
                key_epoch: entry.key_epoch,
                ciphertext: entry.ciphertext.clone(),
            })?;
            crate::links::apply_record(&mut links, &payload)?;
        }
        Ok(links)
    }

    pub fn enqueue(&self, cipher: &EventCipher, change: LinkChange) -> Result<Self, EventError> {
        self.check_cipher(cipher)?;
        if self.pending.len() >= MAX_PENDING {
            return Err(EventError::QueueFull);
        }
        let mut next = self.clone();
        next.pending.push_back(change.to_event(cipher)?);
        Ok(next)
    }

    pub fn pending_batch(&self, cipher: &EventCipher) -> Result<Vec<PushEvent>, EventError> {
        self.check_cipher(cipher)?;
        Ok(self.pending.iter().take(BATCH_SIZE).cloned().collect())
    }

    pub fn accept_receipts(&self, receipts: &[Receipt]) -> Result<Self, EventError> {
        validate_receipts(&self.pending, receipts)?;
        let mut next = self.clone();
        next.pending.drain(..receipts.len());
        Ok(next)
    }

    pub fn accept_page(&self, cipher: &EventCipher, page: &PullPage) -> Result<Self, EventError> {
        self.check_cipher(cipher)?;
        let confirmed = self.confirmed.apply_page(cipher, page)?;
        let mut next = self.clone();
        next.confirmed = confirmed;
        Ok(next)
    }

    fn check_cipher(&self, cipher: &EventCipher) -> Result<(), EventError> {
        if self.epoch != cipher.epoch || crate::identifier(&self.account)? != cipher.account {
            return Err(EventError::Format);
        }
        Ok(())
    }
}

pub(crate) fn validate_receipts(
    pending: &VecDeque<PushEvent>,
    receipts: &[Receipt],
) -> Result<(), EventError> {
    if receipts.is_empty()
        || receipts.len() > pending.len().min(BATCH_SIZE)
        || receipts
            .iter()
            .zip(pending)
            .any(|(ack, event)| ack.id != event.id || ack.cursor == 0)
    {
        return Err(EventError::Receipt);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::{Receipt, Session};
    use crate::{EventCipher, EventError, links::LinkChange, tests::account};

    #[test]
    fn lost_receipt_reuses_identical_encrypted_batch_and_never_skips_replay() {
        let cipher = EventCipher::new(&account(1), 1, &[7; 32]).unwrap();
        let state = Session::new(&cipher)
            .enqueue(&cipher, LinkChange::Remove { id: "x".into() })
            .unwrap();
        let first = serde_json::to_string(&state.pending_batch(&cipher).unwrap()).unwrap();
        let durable = serde_json::to_vec(&state).unwrap();
        let restarted: Session = serde_json::from_slice(&durable).unwrap();
        let retry = restarted.pending_batch(&cipher).unwrap();
        assert_eq!(first, serde_json::to_string(&retry).unwrap());
        assert!(matches!(
            restarted.accept_receipts(&[Receipt {
                id: account(2),
                cursor: 9
            }]),
            Err(EventError::Receipt)
        ));
        let acked = restarted
            .accept_receipts(&[Receipt {
                id: retry[0].id.clone(),
                cursor: 9,
            }])
            .unwrap();
        assert!(acked.pending_batch(&cipher).unwrap().is_empty());
        assert_eq!(acked.confirmed().cursor(), 0);
    }

    #[test]
    fn a_different_server_account_or_epoch_cannot_reuse_the_outbox() {
        let cipher = EventCipher::new(&account(1), 1, &[7; 32]).unwrap();
        let state = Session::new(&cipher);
        for other in [
            EventCipher::new(&account(2), 1, &[7; 32]).unwrap(),
            EventCipher::new(&account(1), 2, &[7; 32]).unwrap(),
        ] {
            assert!(matches!(
                state.pending_batch(&other),
                Err(EventError::Format)
            ));
        }
    }
}
