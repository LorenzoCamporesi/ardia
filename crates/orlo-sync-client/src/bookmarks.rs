use std::collections::{BTreeMap, BTreeSet};
use std::fs;
use std::io::{Read, Write};
use std::path::Path;
use std::sync::Mutex;

use ardia_crypto::{Crypto, RustCrypto};
use serde::{Deserialize, Serialize};
use url::Url;

use crate::{
    EventError,
    category::{Category, CategoryBatch},
    client::{Client, Status},
};

pub const KIND: &str = "bookmarks_v1";
pub const MAX_NODES: usize = 20_000;
pub const MAX_DEPTH: usize = 64;
pub const MAX_TITLE_BYTES: usize = 4096;
pub const MAX_URL_BYTES: usize = 8192;
const MAX_OPERATIONS: usize = 50_000;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Root {
    Toolbar,
    #[default]
    Other,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Entry {
    pub id: String,
    pub root: Root,
    pub parent: Option<String>,
    pub title: String,
    pub url: Option<String>,
    pub position: u32,
}

impl Entry {
    pub fn is_folder(&self) -> bool {
        self.url.is_none()
    }

    fn validate(&self) -> Result<(), EventError> {
        if !is_id(&self.id)
            || self
                .parent
                .as_ref()
                .is_some_and(|p| !is_id(p) || p == &self.id)
            || self.title.len() > MAX_TITLE_BYTES
            || self.url.as_ref().is_some_and(|url| !is_url(url))
            || usize::try_from(self.position).map_or(true, |v| v >= MAX_NODES)
        {
            return Err(EventError::Format);
        }
        Ok(())
    }
}

pub fn is_url(value: &str) -> bool {
    value.len() <= MAX_URL_BYTES
        && !value
            .chars()
            .any(|c| c.is_control() || c.is_whitespace() || c == '\\')
        && Url::parse(value).is_ok_and(|url| {
            matches!(url.scheme(), "http" | "https")
                && url.host().is_some()
                && url.username().is_empty()
                && url.password().is_none()
        })
}

fn is_id(value: &str) -> bool {
    uuid::Uuid::try_parse(value).is_ok_and(|id| id.hyphenated().to_string() == value)
}

pub fn local_id(namespace: &str, value: &str) -> String {
    if is_id(value) {
        return value.to_owned();
    }
    let digest = RustCrypto::sha256(format!("orlo/bookmarks/v1\0{namespace}\0{value}").as_bytes());
    let mut bytes = [0; 16];
    bytes.copy_from_slice(&digest[..16]);
    bytes[6] = (bytes[6] & 0x0f) | 0x80;
    bytes[8] = (bytes[8] & 0x3f) | 0x80;
    uuid::Uuid::from_bytes(bytes).hyphenated().to_string()
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(
    tag = "op",
    content = "value",
    rename_all = "snake_case",
    deny_unknown_fields
)]
pub enum Change {
    Save(Entry),
    Remove(String),
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Operation {
    operation_id: String,
    pub change: Change,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Projection {
    entries: BTreeMap<String, Entry>,
    seen: BTreeSet<String>,
}

impl Category for Projection {
    const KIND: &'static str = KIND;
    type Change = Operation;

    fn apply(&mut self, operation: Operation) -> Result<(), EventError> {
        if !is_id(&operation.operation_id) {
            return Err(EventError::Format);
        }
        if self.seen.contains(&operation.operation_id) {
            return Ok(());
        }
        if self.seen.len() >= MAX_OPERATIONS {
            return Err(EventError::Format);
        }
        match operation.change {
            Change::Save(entry) => {
                entry.validate()?;
                if !self.entries.contains_key(&entry.id) && self.entries.len() >= MAX_NODES {
                    return Err(EventError::Format);
                }
                self.entries.insert(entry.id.clone(), entry);
            }
            Change::Remove(id) => {
                if !is_id(&id) {
                    return Err(EventError::Format);
                }
                self.entries.remove(&id);
            }
        }
        self.seen.insert(operation.operation_id);
        Ok(())
    }
}

impl Projection {
    pub fn tree(&self) -> Vec<Entry> {
        let mut entries: Vec<_> = self
            .entries
            .values()
            .map(|entry| {
                let mut out = entry.clone();
                let mut ancestor = entry.parent.as_ref();
                let mut depth = 0;
                let mut root = entry.root;
                while let Some(id) = ancestor {
                    depth += 1;
                    if id == &entry.id || depth >= MAX_DEPTH {
                        out.parent = None;
                        root = Root::Other;
                        break;
                    }
                    match self.entries.get(id).filter(|parent| parent.is_folder()) {
                        Some(parent) => {
                            root = parent.root;
                            ancestor = parent.parent.as_ref();
                        }
                        None => {
                            if depth == 1 {
                                out.parent = None;
                            }
                            root = Root::Other;
                            break;
                        }
                    }
                }
                out.root = root;
                out
            })
            .collect();
        normalize_positions(&mut entries);
        entries.sort_by(|a, b| a.id.cmp(&b.id));
        entries
    }
}

pub fn normalize_positions(entries: &mut [Entry]) {
    entries.sort_by(|a, b| {
        (a.root, &a.parent, a.position, &a.id).cmp(&(b.root, &b.parent, b.position, &b.id))
    });
    let mut group = None;
    let mut position = 0u32;
    for entry in entries {
        let next = (entry.root, entry.parent.clone());
        if group.as_ref() != Some(&next) {
            group = Some(next);
            position = 0;
        }
        entry.position = position;
        position = position.saturating_add(1);
    }
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(transparent)]
pub struct Snapshot(BTreeMap<String, Entry>);

impl Snapshot {
    pub fn entries(&self) -> impl Iterator<Item = &Entry> {
        self.0.values()
    }

    pub fn capture(mut items: Vec<Entry>) -> Result<Self, EventError> {
        if items.len() > MAX_NODES {
            return Err(EventError::Format);
        }
        let mut tree = BTreeMap::new();
        normalize_positions(&mut items);
        for entry in items {
            entry.validate()?;
            if tree.insert(entry.id.clone(), entry).is_some() {
                return Err(EventError::Format);
            }
        }
        Ok(Self(tree))
    }

    pub fn operations_since(&self, before: &Self) -> Vec<Operation> {
        let changes = self
            .0
            .iter()
            .filter(|(id, entry)| before.0.get(*id) != Some(*entry))
            .map(|(_, entry)| Change::Save(entry.clone()))
            .chain(
                before
                    .0
                    .keys()
                    .filter(|id| !self.0.contains_key(*id))
                    .map(|id| Change::Remove(id.clone())),
            );
        changes
            .map(|change| Operation {
                operation_id: uuid::Uuid::new_v4().hyphenated().to_string(),
                change,
            })
            .collect()
    }
}

const CHUNK: usize = 96;
const MAX_CHECKPOINT_BYTES: usize = 64 * 1024 * 1024;
static BOOKMARK_CYCLE: Mutex<()> = Mutex::new(());

#[derive(Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Outgoing {
    observed: Snapshot,
    remaining: Vec<Operation>,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Incoming {
    before: Snapshot,
    expected: Snapshot,
}

#[derive(Clone, Default, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Checkpoint {
    sequence: u64,
    baseline: Snapshot,
    outgoing: Option<Outgoing>,
    incoming: Option<Incoming>,
}

impl Checkpoint {
    fn recover_publish(&mut self, current: &Snapshot) -> Result<(), String> {
        if let Some(incoming) = self.incoming.take() {
            if current == &incoming.expected {
                self.baseline = incoming.expected;
            } else if current != &incoming.before {
                return Err(
                    "Bookmarks changed during an interrupted update. No data was replaced.".into(),
                );
            }
        }
        Ok(())
    }
}

pub fn checkpoint_file(root: &Path, origin: &str, account: &str, epoch: u64) -> std::path::PathBuf {
    root.join(format!(
        "{}.json",
        local_id("bookmark-storage", &format!("{origin}\n{account}\n{epoch}"))
    ))
}

pub fn scoped_checkpoint_file(
    root: &Path,
    origin: &str,
    account: &str,
    epoch: u64,
    scope: &str,
) -> std::path::PathBuf {
    if scope == crate::history::PRIMARY_SCOPE {
        return checkpoint_file(root, origin, account, epoch);
    }
    root.join(format!(
        "{}.json",
        local_id(
            "bookmark-storage-scoped",
            &format!("{origin}\n{account}\n{epoch}\n{scope}")
        )
    ))
}

pub fn cycle(
    client: &Client,
    file: &Path,
    capture: impl FnMut() -> Result<Snapshot, String>,
    apply: impl FnMut(&Snapshot, Vec<Entry>) -> Result<(), String>,
) -> Result<Status, String> {
    cycle_scoped(client, file, crate::history::PRIMARY_SCOPE, capture, apply)
}

pub fn cycle_scoped(
    client: &Client,
    file: &Path,
    scope: &str,
    mut capture: impl FnMut() -> Result<Snapshot, String>,
    mut apply: impl FnMut(&Snapshot, Vec<Entry>) -> Result<(), String>,
) -> Result<Status, String> {
    let _guard = BOOKMARK_CYCLE
        .lock()
        .map_err(|_| "Bookmarks are unavailable.")?;
    let mut cp = load_checkpoint(file)?;
    let observed = capture()?;
    cp.recover_publish(&observed)?;
    if cp.outgoing.is_none() {
        let remaining = observed.operations_since(&cp.baseline);
        if !remaining.is_empty() {
            cp.outgoing = Some(Outgoing {
                observed: observed.clone(),
                remaining,
            });
        }
        save_checkpoint(file, &cp)?;
    }

    let view = if let Some(outgoing) = &cp.outgoing {
        let sequence = cp
            .sequence
            .checked_add(1)
            .ok_or("Too many bookmark sync operations.")?;
        let changes: Vec<_> = outgoing.remaining.iter().take(CHUNK).cloned().collect();
        let count = changes.len();
        let local = client
            .execute_category_batch::<Projection>(scope, None, false)
            .map_err(|e| e.to_string())?;
        if local.accepted_batch != Some(sequence)
            && local.pending.saturating_add(count) > crate::session::MAX_PENDING
        {
            let drained = client
                .execute_category_batch::<Projection>(scope, None, true)
                .map_err(|e| e.to_string())?;
            if drained.pending.saturating_add(count) > crate::session::MAX_PENDING {
                return Ok(drained.status);
            }
        }
        let view = client
            .execute_category_batch::<Projection>(
                scope,
                Some(CategoryBatch { sequence, changes }),
                true,
            )
            .map_err(|e| e.to_string())?;
        let outgoing = cp.outgoing.as_mut().ok_or("Bookmarks are unavailable.")?;
        outgoing.remaining.drain(..count);
        cp.sequence = sequence;
        if outgoing.remaining.is_empty() {
            cp.baseline = outgoing.observed.clone();
            cp.outgoing = None;
        }
        save_checkpoint(file, &cp)?;
        if cp.outgoing.is_some() {
            return Ok(match view.status {
                Status::Synced => Status::More,
                other => other,
            });
        }
        view
    } else {
        client
            .execute_category_batch::<Projection>(scope, None, true)
            .map_err(|e| e.to_string())?
    };

    if !matches!(view.status, Status::Synced) {
        return Ok(view.status);
    }
    let tree = view.projection.tree();
    let expected = Snapshot::capture(tree.clone()).map_err(|e| e.to_string())?;
    if &capture()? != &cp.baseline {
        return Ok(Status::More);
    }
    if expected != cp.baseline {
        cp.incoming = Some(Incoming {
            before: cp.baseline.clone(),
            expected: expected.clone(),
        });
        save_checkpoint(file, &cp)?;
        apply(&cp.baseline, tree)?;
        cp.baseline = expected;
        cp.incoming = None;
        save_checkpoint(file, &cp)?;
    }
    Ok(Status::Synced)
}

fn load_checkpoint(path: &Path) -> Result<Checkpoint, String> {
    let file = match fs::File::open(path) {
        Ok(file) => file,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(Checkpoint::default()),
        Err(_) => return Err("Volta could not open the bookmark sync checkpoint.".into()),
    };
    let mut bytes = Vec::new();
    file.take(MAX_CHECKPOINT_BYTES as u64 + 1)
        .read_to_end(&mut bytes)
        .map_err(|_| "Volta could not read the bookmark sync checkpoint.")?;
    if bytes.len() > MAX_CHECKPOINT_BYTES {
        return Err("The bookmark sync checkpoint is too large.".into());
    }
    serde_json::from_slice(&bytes)
        .map_err(|_| "Volta could not open the bookmark sync checkpoint.".into())
}

fn save_checkpoint(path: &Path, value: &Checkpoint) -> Result<(), String> {
    let bytes = serde_json::to_vec(value)
        .map_err(|_| "Volta could not save the bookmark sync checkpoint.")?;
    if bytes.len() > MAX_CHECKPOINT_BYTES {
        return Err("The bookmark sync checkpoint is too large.".into());
    }
    let out = path
        .parent()
        .ok_or("No bookmark sync folder is available.")?;
    fs::create_dir_all(out).map_err(|_| "Volta could not create the bookmark sync folder.")?;
    let mut temp = tempfile::NamedTempFile::new_in(out)
        .map_err(|_| "Volta could not write the bookmark sync checkpoint.")?;
    temp.write_all(&bytes)
        .map_err(|_| "Volta could not write the bookmark sync checkpoint.")?;
    temp.as_file()
        .sync_all()
        .map_err(|_| "Volta could not store the bookmark sync checkpoint.")?;
    temp.persist(path)
        .map_err(|_| "Volta could not commit the bookmark sync checkpoint.")?;
    #[cfg(unix)]
    fs::File::open(out)
        .and_then(|dir| dir.sync_all())
        .map_err(|_| "Volta could not commit the bookmark sync folder.")?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn id(n: u8) -> String {
        format!("cbb666fe-a764-4bdc-aaaa-a13cb85496{n:02x}")
    }

    fn entry(n: u8, parent: Option<u8>, url: Option<&str>, position: u32) -> Entry {
        Entry {
            id: id(n),
            root: Root::Toolbar,
            parent: parent.map(id),
            title: format!("item {n}"),
            url: url.map(str::to_owned),
            position,
        }
    }

    #[test]
    fn folders_order_renames_and_deletions_merge_without_replacing_peer_entries() {
        let branch = entry(1, None, None, 2);
        let child = entry(2, Some(1), Some("https://example.com/one"), 0);
        let peer = entry(3, None, Some("https://example.com/peer"), 1);
        let mut projection = Projection::default();
        let initial = Snapshot::capture(vec![branch.clone(), child.clone()]).unwrap();
        for change in initial.operations_since(&Snapshot::default()) {
            projection.apply(change).unwrap();
        }
        for change in Snapshot::capture(vec![peer.clone()])
            .unwrap()
            .operations_since(&Snapshot::default())
        {
            projection.apply(change).unwrap();
        }
        let mut expected = vec![
            Entry {
                position: 0,
                ..branch.clone()
            },
            child,
            Entry {
                position: 1,
                ..peer.clone()
            },
        ];
        normalize_positions(&mut expected);
        expected.sort_by(|a, b| a.id.cmp(&b.id));
        assert_eq!(projection.tree(), expected);
        let renamed = Entry {
            title: "renamed".into(),
            ..branch
        };
        let next = Snapshot::capture(vec![renamed.clone()]).unwrap();
        for change in next.operations_since(&initial) {
            projection.apply(change).unwrap();
        }
        let mut expected = vec![
            Entry {
                position: 0,
                ..renamed
            },
            Entry {
                position: 1,
                ..peer
            },
        ];
        normalize_positions(&mut expected);
        expected.sort_by(|a, b| a.id.cmp(&b.id));
        assert_eq!(projection.tree(), expected);
    }

    #[test]
    fn replaying_an_old_save_cannot_resurrect_a_deleted_bookmark() {
        let item = entry(1, None, Some("https://example.com"), 0);
        let baseline = Snapshot::capture(vec![item]).unwrap();
        let save = baseline.operations_since(&Snapshot::default()).remove(0);
        let delete = Snapshot::default().operations_since(&baseline).remove(0);
        let mut projection = Projection::default();
        projection.apply(save.clone()).unwrap();
        projection.apply(delete).unwrap();
        projection.apply(save).unwrap();
        assert!(projection.tree().is_empty());
    }

    #[test]
    fn an_orphaned_or_cyclic_folder_is_rendered_under_other_not_silently_deleted() {
        let one = entry(1, Some(2), None, 0);
        let two = entry(2, Some(1), None, 1);
        let leaf = entry(3, Some(4), Some("https://example.com"), 0);
        let mut projection = Projection::default();
        for op in Snapshot::capture(vec![one, two, leaf])
            .unwrap()
            .operations_since(&Snapshot::default())
        {
            projection.apply(op).unwrap();
        }
        let rendered = projection.tree();
        assert_eq!(rendered.len(), 3);
        assert!(
            rendered
                .iter()
                .all(|item| item.parent.is_none() && item.root == Root::Other)
        );
    }

    #[test]
    fn invalid_or_duplicate_local_rows_never_produce_a_partial_capture() {
        let unsupported = entry(1, None, Some("file:///private.txt"), 0);
        let duplicate = entry(2, None, Some("https://example.com"), 0);
        assert!(matches!(
            Snapshot::capture(vec![unsupported]),
            Err(EventError::Format)
        ));
        assert!(matches!(
            Snapshot::capture(vec![duplicate.clone(), duplicate]),
            Err(EventError::Format)
        ));
        assert!(!is_url("https://someone:password@example.com"));
        assert_ne!(local_id("mac", "local-1"), local_id("android", "local-1"));
    }
    #[test]
    fn restart_recovers_either_side_of_the_native_commit_but_never_overwrites_divergence() {
        let temp = tempfile::tempdir().unwrap();
        let file = temp.path().join("checkpoint.json");
        let before =
            Snapshot::capture(vec![entry(1, None, Some("https://example.com/old"), 0)]).unwrap();
        let after =
            Snapshot::capture(vec![entry(2, None, Some("https://example.com/new"), 0)]).unwrap();
        let staged = Checkpoint {
            baseline: before.clone(),
            incoming: Some(Incoming {
                before: before.clone(),
                expected: after.clone(),
            }),
            ..Checkpoint::default()
        };
        save_checkpoint(&file, &staged).unwrap();
        let mut read = load_checkpoint(&file).unwrap();
        read.recover_publish(&before).unwrap();
        assert_eq!(read.baseline, before);
        let mut read = load_checkpoint(&file).unwrap();
        read.recover_publish(&after).unwrap();
        assert_eq!(read.baseline, after);
        let mut read = load_checkpoint(&file).unwrap();
        assert!(read.recover_publish(&Snapshot::default()).is_err());
    }
}
