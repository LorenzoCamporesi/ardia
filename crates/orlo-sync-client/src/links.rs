use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};
use url::Url;
use zeroize::Zeroizing;

use crate::{EventCipher, EventError, PullPage, PushEvent};

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct SavedLink {
    pub url: String,
    pub title: String,
    pub tags: Vec<String>,
    pub description: String,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "op", rename_all = "snake_case", deny_unknown_fields)]
pub enum LinkChange {
    Save { id: String, link: SavedLink },
    Remove { id: String },
}

#[derive(Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "snake_case", deny_unknown_fields)]
enum Record {
    SavedLinkV1 { change: LinkChange },
}

impl LinkChange {
    fn validate(&self) -> Result<(), EventError> {
        let id = match self {
            Self::Save { id, link } => {
                let address = Url::parse(&link.url).map_err(|_| EventError::Format)?;
                if link.url.len() > 8192
                    || link
                        .url
                        .chars()
                        .any(|c| c.is_control() || c.is_whitespace() || c == '\\')
                    || !matches!(address.scheme(), "http" | "https")
                    || address.host().is_none()
                    || !address.username().is_empty()
                    || address.password().is_some()
                    || link.title.chars().count() > 240
                    || link.description.chars().count() > 600
                    || link.tags.len() > 12
                    || link
                        .tags
                        .iter()
                        .any(|tag| tag.is_empty() || tag.chars().count() > 80)
                {
                    return Err(EventError::Format);
                }
                id
            }
            Self::Remove { id } => id,
        };
        if id.is_empty()
            || id.len() > 64
            || !id
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
        {
            return Err(EventError::Format);
        }
        Ok(())
    }

    pub fn to_event(self, cipher: &EventCipher) -> Result<PushEvent, EventError> {
        self.validate()?;
        let payload = Zeroizing::new(
            serde_json::to_vec(&Record::SavedLinkV1 { change: self })
                .map_err(|_| EventError::Format)?,
        );
        cipher.seal(&payload)
    }
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct LinkState {
    cursor: u64,
    links: BTreeMap<String, SavedLink>,
}

impl LinkState {
    pub fn cursor(&self) -> u64 {
        self.cursor
    }

    pub fn links(&self) -> &BTreeMap<String, SavedLink> {
        &self.links
    }

    pub fn apply_page(&self, cipher: &EventCipher, page: &PullPage) -> Result<Self, EventError> {
        let opened = cipher.open_page(self.cursor, page)?;
        let mut next = self.clone();
        for bytes in opened {
            if crate::category::is_link_record(&bytes)? {
                apply_record(&mut next.links, &bytes)?;
            }
        }
        next.cursor = page.cursor;
        Ok(next)
    }
}

pub(crate) fn apply_record(
    links: &mut BTreeMap<String, SavedLink>,
    bytes: &[u8],
) -> Result<(), EventError> {
    let Record::SavedLinkV1 { change } =
        serde_json::from_slice(bytes).map_err(|_| EventError::Format)?;
    change.validate()?;
    match change {
        LinkChange::Save { id, link } => {
            links.insert(id, link);
        }
        LinkChange::Remove { id } => {
            links.remove(&id);
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::{LinkChange, LinkState, SavedLink};
    use crate::{EventCipher, EventError, PullPage, PulledEvent, PushEvent};

    fn event(push: PushEvent, cursor: u64) -> PulledEvent {
        PulledEvent {
            id: push.id,
            key_epoch: push.key_epoch,
            ciphertext: push.ciphertext,
            cursor,
        }
    }

    #[test]
    fn revisions_and_deletions_replay_across_devices() {
        let cipher = EventCipher::new(&super::super::tests::account(1), 1, &[7; 32]).unwrap();
        let other = EventCipher::new(&super::super::tests::account(1), 1, &[7; 32]).unwrap();
        let save = |title: &str| LinkChange::Save {
            id: "uuid-1".into(),
            link: SavedLink {
                url: "https://example.net/example".into(),
                title: title.into(),
                tags: vec!["tag".into()],
                description: "private".into(),
            },
        };
        let first = PullPage {
            cursor: 1,
            more: true,
            key_epoch: 1,
            events: vec![event(save("Old").to_event(&cipher).unwrap(), 1)],
        };
        let state = LinkState::default().apply_page(&other, &first).unwrap();
        assert_eq!(state.links()["uuid-1"].title, "Old");
        let updated = PullPage {
            cursor: 2,
            more: false,
            key_epoch: 1,
            events: vec![event(save("New").to_event(&other).unwrap(), 2)],
        };
        let next = state.apply_page(&cipher, &updated).unwrap();
        assert_eq!(next.links()["uuid-1"].title, "New");
        let removed = PullPage {
            cursor: 3,
            more: false,
            key_epoch: 1,
            events: vec![event(
                LinkChange::Remove {
                    id: "uuid-1".into(),
                }
                .to_event(&cipher)
                .unwrap(),
                3,
            )],
        };
        assert!(
            next.apply_page(&other, &removed)
                .unwrap()
                .links()
                .is_empty()
        );
        assert_eq!(next.apply_page(&other, &updated), Err(EventError::Cursor));
    }

    #[test]
    fn rejects_invalid_data_without_advancing_cursor() {
        let cipher = EventCipher::new(&super::super::tests::account(1), 1, &[7; 32]).unwrap();
        let state = LinkState::default();
        let bad = br#"{"kind":"saved_link_v1","change":{"op":"save","id":"a","link":{"url":"file:///tmp/secret","title":"bad","tags":[],"description":""}}}"#;
        let page = PullPage {
            cursor: 1,
            more: false,
            key_epoch: 1,
            events: vec![event(cipher.seal(bad).unwrap(), 1)],
        };
        assert_eq!(state.apply_page(&cipher, &page), Err(EventError::Format));
        assert_eq!(state.cursor(), 0);
    }
}
