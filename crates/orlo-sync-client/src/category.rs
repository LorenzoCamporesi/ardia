use std::collections::VecDeque;

use ardia_crypto::{Crypto, RustCrypto};
use base64::{Engine as _, engine::general_purpose::URL_SAFE_NO_PAD};
use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use zeroize::Zeroizing;

use crate::session::{BATCH_SIZE, MAX_PENDING, Receipt, validate_receipts};
use crate::{EventCipher, EventError, PullPage, PulledEvent, PushEvent};

pub trait Category: Clone + Default + Serialize + DeserializeOwned {
    type Change: Serialize + DeserializeOwned;
    const KIND: &'static str;
    fn apply(&mut self, change: Self::Change) -> Result<(), EventError>;
}

pub struct CategoryBatch<C> {
    pub sequence: u64,
    pub changes: Vec<C>,
}

#[derive(Clone, Serialize, Deserialize)]
struct BatchMarker {
    sequence: u64,
    fingerprint: [u8; 32],
}

const SAVED_LINK: &str = "saved_link_v1";
const HISTORY: &str = "history_v1";
const BOOKMARKS: &str = "bookmarks_v1";

fn is_scoped(kind: &str) -> bool {
    matches!(kind, HISTORY | BOOKMARKS | crate::open_tabs::KIND)
}

pub(crate) fn valid_scope(scope: &str) -> bool {
    (1..=64).contains(&scope.len())
        && scope.bytes().all(|value| {
            value.is_ascii_lowercase() || value.is_ascii_digit() || matches!(value, b'-' | b'_')
        })
}

#[derive(Deserialize)]
struct Header<'a> {
    kind: &'a str,
    scope: Option<&'a str>,
}

fn header(bytes: &[u8]) -> Result<Header<'_>, EventError> {
    let header: Header<'_> = serde_json::from_slice(bytes).map_err(|_| EventError::Format)?;
    match header.kind {
        SAVED_LINK if header.scope.is_none() => Ok(header),
        kind if is_scoped(kind) && header.scope.is_some_and(valid_scope) => Ok(header),
        _ => Err(EventError::Format),
    }
}

pub(crate) fn is_link_record(bytes: &[u8]) -> Result<bool, EventError> {
    Ok(header(bytes)?.kind == SAVED_LINK)
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Envelope<'a, C> {
    kind: &'a str,
    scope: &'a str,
    change: C,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Journal<P> {
    account: String,
    epoch: u64,
    kind: String,
    scope: String,
    cursor: u64,
    confirmed: P,
    pending: VecDeque<PushEvent>,
    batch: Option<BatchMarker>,
}

impl<P: Category> Journal<P> {
    pub fn new(cipher: &EventCipher, scope: &str) -> Result<Self, EventError> {
        if !is_scoped(P::KIND) || !valid_scope(scope) {
            return Err(EventError::Format);
        }
        Ok(Self {
            account: URL_SAFE_NO_PAD.encode(cipher.account),
            epoch: cipher.epoch,
            kind: P::KIND.to_owned(),
            scope: scope.to_owned(),
            cursor: 0,
            confirmed: P::default(),
            pending: VecDeque::new(),
            batch: None,
        })
    }

    pub fn check(&self, cipher: &EventCipher, scope: &str) -> Result<(), EventError> {
        if self.epoch != cipher.epoch
            || self.kind != P::KIND
            || self.scope != scope
            || !is_scoped(P::KIND)
            || !valid_scope(scope)
            || self.pending.len() > MAX_PENDING
            || crate::identifier(&self.account)? != cipher.account
        {
            return Err(EventError::Format);
        }
        Ok(())
    }

    pub fn enqueue(
        &self,
        cipher: &EventCipher,
        changes: Vec<P::Change>,
    ) -> Result<Self, EventError> {
        self.check(cipher, &self.scope)?;
        if self.pending.len().saturating_add(changes.len()) > MAX_PENDING {
            return Err(EventError::QueueFull);
        }
        let mut next = self.clone();
        let mut preview = self.preview(cipher)?;
        for change in changes {
            let envelope = Envelope {
                kind: P::KIND,
                scope: &self.scope,
                change,
            };
            let encoded =
                Zeroizing::new(serde_json::to_vec(&envelope).map_err(|_| EventError::Format)?);
            preview.apply(envelope.change)?;
            next.pending.push_back(cipher.seal(&encoded)?);
        }
        Ok(next)
    }

    pub fn enqueue_batch(
        &self,
        cipher: &EventCipher,
        batch: CategoryBatch<P::Change>,
    ) -> Result<Self, EventError> {
        self.check(cipher, &self.scope)?;
        if batch.changes.is_empty() || batch.changes.len() > MAX_PENDING {
            return Err(EventError::Format);
        }
        let encoded =
            Zeroizing::new(serde_json::to_vec(&batch.changes).map_err(|_| EventError::Format)?);
        if encoded.len() > 8 * 1024 * 1024 {
            return Err(EventError::Format);
        }
        let fingerprint = RustCrypto::hmac_sha256(
            &*cipher.key,
            &[
                b"orlo-sync/native-batch/v1",
                P::KIND.as_bytes(),
                self.scope.as_bytes(),
                &batch.sequence.to_be_bytes(),
                &encoded,
            ],
        );
        if let Some(marker) = &self.batch
            && batch.sequence == marker.sequence
        {
            return if marker.fingerprint == fingerprint {
                Ok(self.clone())
            } else {
                Err(EventError::Format)
            };
        }
        if self.accepted_batch().unwrap_or(0).checked_add(1) != Some(batch.sequence) {
            return Err(EventError::Format);
        }
        let mut next = self.enqueue(cipher, batch.changes)?;
        next.batch = Some(BatchMarker {
            sequence: batch.sequence,
            fingerprint,
        });
        Ok(next)
    }

    pub fn accepted_batch(&self) -> Option<u64> {
        self.batch.as_ref().map(|marker| marker.sequence)
    }

    pub fn cursor(&self) -> u64 {
        self.cursor
    }

    pub fn without_pending(&self) -> Self {
        let mut next = self.clone();
        next.pending.clear();
        next
    }

    pub fn pending_count(&self) -> usize {
        self.pending.len()
    }

    pub fn pending_batch(&self, cipher: &EventCipher) -> Result<Vec<PushEvent>, EventError> {
        self.check(cipher, &self.scope)?;
        Ok(self.pending.iter().take(BATCH_SIZE).cloned().collect())
    }

    pub fn accept_receipts(&self, receipts: &[Receipt]) -> Result<Self, EventError> {
        validate_receipts(&self.pending, receipts)?;
        let mut next = self.clone();
        next.pending.drain(..receipts.len());
        Ok(next)
    }

    pub fn accept_page(&self, cipher: &EventCipher, page: &PullPage) -> Result<Self, EventError> {
        self.check(cipher, &self.scope)?;
        let mut next = self.clone();
        for bytes in cipher.open_page(self.cursor, page)? {
            let tag = header(&bytes)?;
            if tag.kind == P::KIND && tag.scope == Some(self.scope.as_str()) {
                apply(&mut next.confirmed, &self.scope, &bytes)?;
            }
        }
        next.cursor = page.cursor;
        Ok(next)
    }

    pub fn preview(&self, cipher: &EventCipher) -> Result<P, EventError> {
        self.check(cipher, &self.scope)?;
        let mut result = self.confirmed.clone();
        for entry in &self.pending {
            let payload = cipher.open(&PulledEvent {
                id: entry.id.clone(),
                cursor: 0,
                key_epoch: entry.key_epoch,
                ciphertext: entry.ciphertext.clone(),
            })?;
            apply(&mut result, &self.scope, &payload)?;
        }
        Ok(result)
    }
}

fn apply<P: Category>(projection: &mut P, scope: &str, bytes: &[u8]) -> Result<(), EventError> {
    let entry: Envelope<'_, P::Change> =
        serde_json::from_slice(bytes).map_err(|_| EventError::Format)?;
    if entry.kind != P::KIND || entry.scope != scope {
        return Err(EventError::Format);
    }
    projection.apply(entry.change)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        links::{LinkChange, LinkState},
        tests::account,
    };

    #[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
    struct History(Vec<u32>);

    impl Category for History {
        type Change = u32;
        const KIND: &'static str = "history_v1";
        fn apply(&mut self, change: Self::Change) -> Result<(), EventError> {
            if change == 0 {
                return Err(EventError::Format);
            }
            self.0.push(change);
            Ok(())
        }
    }

    #[derive(Clone, Default, Debug, Serialize, Deserialize)]
    struct Bookmarks(Vec<u32>);

    impl Category for Bookmarks {
        type Change = u32;
        const KIND: &'static str = "bookmarks_v1";
        fn apply(&mut self, change: Self::Change) -> Result<(), EventError> {
            self.0.push(change);
            Ok(())
        }
    }

    fn pulled(entry: PushEvent, cursor: u64) -> PulledEvent {
        PulledEvent {
            id: entry.id,
            key_epoch: entry.key_epoch,
            ciphertext: entry.ciphertext,
            cursor,
        }
    }

    #[test]
    fn interleaved_categories_and_scopes_replay_without_blocking_links() {
        let c = EventCipher::new(&account(1), 1, &[7; 32]).unwrap();
        let history = Journal::<History>::new(&c, "primary").unwrap();
        let other_profile = Journal::<History>::new(&c, "other").unwrap();
        let bookmark = Journal::<Bookmarks>::new(&c, "primary").unwrap();
        let event = |s: &Journal<History>, n: u32| {
            s.enqueue(&c, vec![n])
                .unwrap()
                .pending_batch(&c)
                .unwrap()
                .remove(0)
        };
        let b = bookmark
            .enqueue(&c, vec![31])
            .unwrap()
            .pending_batch(&c)
            .unwrap()
            .remove(0);
        let saved_link = LinkChange::Remove {
            id: "removed".into(),
        }
        .to_event(&c)
        .unwrap();
        let page = PullPage {
            events: vec![
                pulled(event(&history, 11), 1),
                pulled(saved_link, 2),
                pulled(event(&other_profile, 21), 3),
                pulled(b, 4),
            ],
            cursor: 4,
            more: false,
            key_epoch: 1,
        };
        assert_eq!(
            history.accept_page(&c, &page).unwrap().preview(&c).unwrap(),
            History(vec![11])
        );
        assert_eq!(
            other_profile
                .accept_page(&c, &page)
                .unwrap()
                .preview(&c)
                .unwrap(),
            History(vec![21])
        );
        assert_eq!(
            bookmark
                .accept_page(&c, &page)
                .unwrap()
                .preview(&c)
                .unwrap()
                .0,
            [31]
        );
        assert_eq!(
            LinkState::default().apply_page(&c, &page).unwrap().cursor(),
            4
        );
    }

    #[test]
    fn scope_account_and_bad_changes_are_rejected_without_discarding_pending() {
        let c = EventCipher::new(&account(1), 1, &[7; 32]).unwrap();
        let state = Journal::<History>::new(&c, "primary")
            .unwrap()
            .enqueue(&c, vec![1])
            .unwrap();
        let restored: Journal<History> =
            serde_json::from_slice(&serde_json::to_vec(&state).unwrap()).unwrap();
        assert_eq!(
            state.pending_batch(&c).unwrap()[0].id,
            restored.pending_batch(&c).unwrap()[0].id
        );
        assert!(restored.enqueue(&c, vec![0]).is_err());
        assert_eq!(restored.preview(&c).unwrap(), History(vec![1]));
        assert!(restored.check(&c, "other").is_err());
        let other = EventCipher::new(&account(2), 1, &[7; 32]).unwrap();
        assert!(restored.check(&other, "primary").is_err());
    }
    #[test]
    fn native_batch_retries_survive_restart_and_cannot_replay_after_a_new_batch() {
        let c = EventCipher::new(&account(1), 1, &[7; 32]).unwrap();
        let initial = Journal::<History>::new(&c, "primary").unwrap();
        let batch = |sequence, change| CategoryBatch {
            sequence,
            changes: vec![change],
        };
        let queued = initial.enqueue_batch(&c, batch(1, 21)).unwrap();
        let bytes = serde_json::to_vec(&queued).unwrap();
        let reopened: Journal<History> = serde_json::from_slice(&bytes).unwrap();
        let retry = reopened.enqueue_batch(&c, batch(1, 21)).unwrap();
        assert_eq!(retry.pending_count(), 1);
        assert_eq!(
            retry.pending_batch(&c).unwrap()[0].id,
            queued.pending_batch(&c).unwrap()[0].id
        );
        assert!(retry.enqueue_batch(&c, batch(1, 22)).is_err());
        assert!(retry.enqueue_batch(&c, batch(3, 31)).is_err());
        let next = retry.enqueue_batch(&c, batch(2, 22)).unwrap();
        assert!(next.enqueue_batch(&c, batch(1, 21)).is_err());
        assert_eq!(next.accepted_batch(), Some(2));
        assert_eq!(next.preview(&c).unwrap(), History(vec![21, 22]));
    }
}
