use std::collections::BTreeMap;
use std::time::{SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};
use url::Url;

use crate::{EventError, category::Category};

pub(crate) const KIND: &str = "open_tabs_v1";
const MAX_TABS: usize = 100;
const MAX_DEVICES: usize = 32;
const MAX_TITLE_BYTES: usize = 512;
const MAX_URL_BYTES: usize = 2048;
const MAX_SNAPSHOT_BYTES: usize = 40 * 1024;
const MAX_AGE_SECS: i64 = 24 * 60 * 60;
pub(crate) const RENEW_AFTER_SECS: i64 = 6 * 60 * 60;

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Tab {
    pub url: String,
    pub title: String,
}

pub fn tab(url: &str, title: &str) -> Option<Tab> {
    if url.len() > MAX_URL_BYTES {
        return None;
    }
    let url = Url::parse(url).ok()?;
    if !matches!(url.scheme(), "http" | "https")
        || url.host().is_none()
        || !url.username().is_empty()
        || url.password().is_some()
        || url.as_str().len() > MAX_URL_BYTES
    {
        return None;
    }
    let mut clean = String::new();
    for ch in title.trim().chars().filter(|ch| !ch.is_control()) {
        if clean.len() + ch.len_utf8() > MAX_TITLE_BYTES {
            break;
        }
        clean.push(ch);
    }
    Some(Tab {
        url: url.into(),
        title: clean.trim().to_owned(),
    })
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct DeviceSnapshot {
    pub device: String,
    pub tabs: Vec<Tab>,
    pub updated_at: i64,
}

pub(crate) fn bounded(tabs: Vec<Tab>) -> Vec<Tab> {
    let mut bytes = 2;
    tabs.into_iter()
        .filter_map(|row| tab(&row.url, &row.title))
        .take(MAX_TABS)
        .take_while(|row| {
            bytes += serde_json::to_vec(row).map_or(MAX_SNAPSHOT_BYTES, |raw| raw.len()) + 1;
            bytes <= MAX_SNAPSHOT_BYTES
        })
        .collect()
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Projection {
    devices: BTreeMap<String, DeviceSnapshot>,
}

impl Projection {
    pub(crate) fn last(&self, device: &str) -> Option<&DeviceSnapshot> {
        self.devices.get(device)
    }

    pub fn visible(&self) -> Vec<DeviceSnapshot> {
        self.visible_at(now())
    }

    fn visible_at(&self, now: i64) -> Vec<DeviceSnapshot> {
        let mut rows: Vec<_> = self
            .devices
            .values()
            .filter(|row| {
                !row.tabs.is_empty()
                    && row.updated_at >= now.saturating_sub(MAX_AGE_SECS)
                    && row.updated_at <= now.saturating_add(60 * 60)
            })
            .cloned()
            .collect();
        rows.sort_by(|a, b| {
            b.updated_at
                .cmp(&a.updated_at)
                .then_with(|| a.device.cmp(&b.device))
        });
        rows
    }
}

impl Category for Projection {
    type Change = DeviceSnapshot;
    const KIND: &'static str = KIND;

    fn apply(&mut self, snapshot: Self::Change) -> Result<(), EventError> {
        crate::identifier(&snapshot.device)?;
        if snapshot.updated_at <= 0
            || snapshot.tabs.len() > MAX_TABS
            || snapshot
                .tabs
                .iter()
                .any(|row| tab(&row.url, &row.title).as_ref() != Some(row))
        {
            return Err(EventError::Format);
        }
        // Journal order, not clock order, decides which snapshot is current.
        if snapshot.tabs.is_empty() {
            self.devices.remove(&snapshot.device);
        } else {
            self.devices.insert(snapshot.device.clone(), snapshot);
        }
        if self.devices.len() > MAX_DEVICES
            && let Some(key) = self
                .devices
                .values()
                .min_by_key(|row| (row.updated_at, &row.device))
                .map(|row| row.device.clone())
        {
            self.devices.remove(&key);
        }
        Ok(())
    }
}

pub(crate) fn now() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |time| time.as_secs().min(i64::MAX as u64) as i64)
}

#[cfg(test)]
mod tests {
    use super::*;
    use base64::{Engine as _, engine::general_purpose::URL_SAFE_NO_PAD};

    fn snapshot(device: u8, updated_at: i64, open: bool) -> DeviceSnapshot {
        DeviceSnapshot {
            device: URL_SAFE_NO_PAD.encode([device; 32]),
            tabs: if open {
                vec![tab("https://example.test/a", "Page").unwrap()]
            } else {
                vec![]
            },
            updated_at,
        }
    }

    #[test]
    fn only_regular_web_urls_and_bounded_titles_are_serialized() {
        for url in [
            "chrome://settings/",
            "file:///tmp/private",
            "data:text/html,test",
            "javascript:alert(1)",
            "https://user:secret@example.test/",
        ] {
            assert!(tab(url, "Page").is_none());
        }
        let title = "è".repeat(900);
        let row = tab("HTTPS://EXAMPLE.TEST", &format!("\n{title}\t")).unwrap();
        assert_eq!(row.url, "https://example.test/");
        assert_eq!(row.title.len(), MAX_TITLE_BYTES);
    }

    #[test]
    fn closing_tabs_replaces_the_snapshot_without_touching_other_devices() {
        let now = 100_000;
        let mut projection = Projection::default();
        projection.apply(snapshot(1, now, true)).unwrap();
        projection.apply(snapshot(2, now - 20, true)).unwrap();
        assert_eq!(projection.visible_at(now).len(), 2);
        // Even if clock was adjusted, a later event clears the old snapshot.
        projection.apply(snapshot(1, now - 50, false)).unwrap();
        assert_eq!(
            projection.visible_at(now),
            vec![snapshot(2, now - 20, true)]
        );
        assert!(projection.visible_at(now + MAX_AGE_SECS).is_empty());
    }

    #[test]
    fn bounded_snapshot_fits_the_cipher_envelope() {
        let rows = vec![tab("https://example.test", &"\\".repeat(500)).unwrap(); 1000];
        let mut snapshot = snapshot(1, now(), false);
        snapshot.tabs = bounded(rows);
        assert!(snapshot.tabs.len() < MAX_TABS);
        assert!(serde_json::to_vec(&snapshot).unwrap().len() < crate::MAX_PLAINTEXT_BYTES);
    }
}
