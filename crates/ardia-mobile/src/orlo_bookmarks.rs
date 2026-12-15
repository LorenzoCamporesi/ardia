use std::collections::{BTreeMap, BTreeSet};
use std::path::Path;
use std::sync::Arc;

use ardia_mobile_store::bookmarks::{Bookmark, BookmarkKind};
use orlo_sync_client::bookmarks::{
    Entry, Root, Snapshot, checkpoint_file, cycle, is_url, local_id,
};
use orlo_sync_client::client::Client;
use zeroize::Zeroizing;

use crate::core::Bookmarks;
use crate::error::{CoreError, CoreResult, SyncCode};

const TOOLBAR: &str = "4bc131d9-517b-4bdb-a8f2-853425813e46";

struct Native {
    snapshot: Snapshot,
    ids: BTreeMap<String, String>,
    local_only: Vec<Bookmark>,
}

fn capture(rows: &[Bookmark]) -> Result<Native, String> {
    let mut ids = BTreeMap::new();
    let mut entries = Vec::new();
    let mut assigned = BTreeSet::new();
    let mut local_only = Vec::new();
    let mut places: BTreeMap<(Root, Option<String>), u32> = BTreeMap::new();
    let native: BTreeMap<&str, &Bookmark> = rows.iter().map(|n| (n.id.as_str(), n)).collect();
    if native
        .get(TOOLBAR)
        .is_some_and(|n| n.kind != BookmarkKind::Folder || n.parent_id.is_some())
    {
        return Err("The local bookmarks bar is invalid.".into());
    }
    for node in rows {
        if node.space_id.is_some() {
            return Err("Only the main bookmark collection can be synced.".into());
        }
        if node.id == TOOLBAR {
            continue;
        }
        let id = local_id("android-primary", &node.id);
        if id == TOOLBAR || !assigned.insert(id.clone()) {
            return Err("Conflicting local bookmark identifier.".into());
        }
        ids.insert(id.clone(), node.id.clone());
        if node.kind == BookmarkKind::Bookmark && node.url.as_ref().is_none_or(|url| !is_url(url)) {
            local_only.push(node.clone());
            continue;
        }
        let mut root = Root::Other;
        let mut ancestor = node.parent_id.as_deref();
        let mut seen: BTreeSet<&str> = [node.id.as_str()].into_iter().collect();
        while let Some(parent) = ancestor {
            if !seen.insert(parent) || seen.len() > orlo_sync_client::bookmarks::MAX_DEPTH {
                return Err("The local bookmark folders are invalid.".into());
            }
            if parent == TOOLBAR {
                root = Root::Toolbar;
                break;
            }
            ancestor = native
                .get(parent)
                .filter(|p| p.kind == BookmarkKind::Folder)
                .ok_or("A local bookmark folder is missing.")?
                .parent_id
                .as_deref();
        }
        let parent = node
            .parent_id
            .as_ref()
            .filter(|parent| parent.as_str() != TOOLBAR)
            .map(|parent| local_id("android-primary", parent));
        let position = places.entry((root, parent.clone())).or_default();
        entries.push(Entry {
            id,
            root,
            parent,
            title: node.title.clone(),
            url: node.url.clone(),
            position: *position,
        });
        *position = position.saturating_add(1);
    }
    Ok(Native {
        snapshot: Snapshot::capture(entries).map_err(|e| e.to_string())?,
        ids,
        local_only,
    })
}

fn order(rows: &mut [Bookmark]) {
    rows.sort_by(|a, b| {
        a.parent_id
            .cmp(&b.parent_id)
            .then_with(|| a.position.total_cmp(&b.position))
            .then_with(|| a.id.cmp(&b.id))
    });
}

fn replay(
    rows: &[Bookmark],
    native: &Native,
    updates: Vec<Entry>,
) -> Result<Vec<Bookmark>, String> {
    let expected = Snapshot::capture(updates.clone()).map_err(|e| e.to_string())?;
    let latest = ardia_mobile_store::now_ms();
    let old: BTreeMap<&str, &Bookmark> = rows.iter().map(|n| (n.id.as_str(), n)).collect();
    let local_id = |id: &str| native.ids.get(id).cloned().unwrap_or_else(|| id.to_owned());
    let local_only_ids: BTreeSet<&str> = native
        .local_only
        .iter()
        .map(|row| row.id.as_str())
        .collect();
    let allowed: BTreeSet<String> = updates
        .iter()
        .filter(|i| i.is_folder())
        .map(|i| local_id(&i.id))
        .collect();
    if updates
        .iter()
        .any(|row| row.id == TOOLBAR || local_only_ids.contains(local_id(&row.id).as_str()))
    {
        return Err("A local-only bookmark conflicts with a synced bookmark.".into());
    }
    let mut next = Vec::with_capacity(updates.len() + native.local_only.len() + 1);
    for row in updates {
        let id = local_id(&row.id);
        let parent = row
            .parent
            .as_ref()
            .map(|p| local_id(p))
            .or_else(|| (row.root == Root::Toolbar).then(|| TOOLBAR.to_owned()));
        let previous = old.get(id.as_str());
        next.push(Bookmark {
            id,
            parent_id: parent,
            space_id: None,
            kind: if row.is_folder() {
                BookmarkKind::Folder
            } else {
                BookmarkKind::Bookmark
            },
            title: row.title,
            url: row.url,
            position: f64::from(row.position),
            updated_ms: previous.map_or(latest, |old| old.updated_ms),
        });
    }
    let mut needs_toolbar = next
        .iter()
        .any(|row| row.parent_id.as_deref() == Some(TOOLBAR));
    for bookmark in &native.local_only {
        let mut bookmark = bookmark.clone();
        if bookmark
            .parent_id
            .as_deref()
            .is_some_and(|parent| parent != TOOLBAR && !allowed.contains(parent))
        {
            bookmark.parent_id = None;
        }
        needs_toolbar |= bookmark.parent_id.as_deref() == Some(TOOLBAR);
        bookmark.position += 20_001.0;
        next.push(bookmark);
    }
    if needs_toolbar {
        next.push(Bookmark {
            id: TOOLBAR.to_owned(),
            kind: BookmarkKind::Folder,
            parent_id: None,
            space_id: None,
            title: old
                .get(TOOLBAR)
                .map_or_else(|| "Bookmarks Bar".into(), |entry| entry.title.clone()),
            url: None,
            position: -1.0,
            updated_ms: old.get(TOOLBAR).map_or(latest, |entry| entry.updated_ms),
        });
    }
    order(&mut next);
    if capture(&next)?.snapshot != expected {
        return Err("The bookmark folders did not round-trip. No data was changed.".into());
    }
    Ok(next)
}

#[uniffi::export]
impl Bookmarks {
    pub async fn add_orlo_primary(
        &self,
        url: String,
        title: String,
        is_private: bool,
    ) -> CoreResult<bool> {
        if is_private || !is_url(&url) {
            return Err(CoreError::Sync {
                code: SyncCode::Failed,
            });
        }
        let store = Arc::clone(&self.inner.store);
        self.inner
            .worker
            .run(move || {
                Ok(store.add_primary_bookmark(url, title, ardia_mobile_store::now_ms())?)
            })
            .await
    }

    pub async fn orlo_sync_primary(
        &self,
        root: String,
        origin: String,
        account: String,
        token: String,
        epoch: u64,
        vault_key: Vec<u8>,
        is_private: bool,
    ) -> CoreResult<String> {
        let invalid = || CoreError::Sync {
            code: SyncCode::Failed,
        };
        if is_private {
            return Err(invalid());
        }
        let token = Zeroizing::new(token);
        let vault_key = Zeroizing::new(vault_key);
        let store = Arc::clone(&self.inner.store);
        let (reply, result) = tokio::sync::oneshot::channel();
        std::thread::Builder::new()
            .name("orlo-bookmark-sync".into())
            .spawn(move || {
                let answer = (|| {
                    let key = vault_key.as_slice().try_into().map_err(|_| invalid())?;
                    let root = Path::new(&root);
                    let client = Client::new(root, &origin, &account, &token, epoch, key)
                        .map_err(|_| invalid())?;
                    if !client
                        .browser_data_settings()
                        .map_err(|_| invalid())?
                        .bookmarks
                    {
                        return Err(invalid());
                    }
                    let file = checkpoint_file(
                        &root.join("bookmark-checkpoints"),
                        &origin,
                        &account,
                        epoch,
                    );
                    let status = cycle(
                        &client,
                        &file,
                        || {
                            let rows = store
                                .primary_bookmarks_for_sync()
                                .map_err(|e| e.to_string())?;
                            Ok(capture(&rows)?.snapshot)
                        },
                        |before, entries| {
                            let rows = store
                                .primary_bookmarks_for_sync()
                                .map_err(|e| e.to_string())?;
                            let native = capture(&rows)?;
                            if &native.snapshot != before {
                                return Err("The local bookmarks changed during sync.".into());
                            }
                            let next = replay(&rows, &native, entries)?;
                            if store
                                .replace_primary_bookmarks_if_matches(rows, next)
                                .map_err(|e| e.to_string())?
                            {
                                Ok(())
                            } else {
                                Err("The local bookmarks changed during sync.".into())
                            }
                        },
                    )
                    .map_err(|_| invalid())?;
                    serde_json::to_string(&status).map_err(|_| invalid())
                })();
                let _ = reply.send(answer);
            })
            .map_err(|_| invalid())?;
        result.await.map_err(|_| invalid())?
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn item(n: u8, parent: Option<u8>, url: Option<&str>, position: f64) -> Bookmark {
        Bookmark {
            id: format!("this-phone-{n}"),
            kind: if url.is_none() {
                BookmarkKind::Folder
            } else {
                BookmarkKind::Bookmark
            },
            parent_id: parent.map(|id| format!("this-phone-{id}")),
            space_id: None,
            title: format!("item {n}"),
            url: url.map(str::to_owned),
            position,
            updated_ms: 0,
        }
    }

    #[test]
    fn native_bookmarks_round_trip_preserves_a_nested_folder_and_local_only_url() {
        let mut bookmarks = vec![
            item(5, None, Some("file:///local-only.pdf"), 2.0),
            item(1, None, None, 1.0),
            item(2, Some(1), Some("https://example.com/1"), 0.0),
            item(3, Some(1), Some("https://example.com/2"), 1.0),
        ];
        order(&mut bookmarks);
        let observed = capture(&bookmarks).unwrap();
        assert_eq!(observed.snapshot.entries().count(), 3);
        let result = replay(
            &bookmarks,
            &observed,
            observed.snapshot.entries().cloned().collect(),
        )
        .unwrap();
        assert_eq!(result.len(), 4);
        assert!(result.iter().any(|row| row.id == "this-phone-5"));
        assert_eq!(capture(&result).unwrap().snapshot, observed.snapshot);
    }

    #[test]
    fn desktop_toolbar_root_round_trips_as_a_folder_without_becoming_a_favorite() {
        let observed = capture(&[]).unwrap();
        let favorite = Entry {
            id: "cbb666fe-a764-4bdc-aaaa-a13cb8549601".into(),
            root: Root::Toolbar,
            title: "Work".into(),
            url: Some("https://example.com".into()),
            ..Entry::default()
        };
        let result = replay(&[], &observed, vec![favorite.clone()]).unwrap();
        assert!(result.iter().any(|r| r.id == TOOLBAR));
        assert_eq!(
            capture(&result)
                .unwrap()
                .snapshot
                .entries()
                .cloned()
                .collect::<Vec<_>>(),
            vec![favorite]
        );
    }
}
