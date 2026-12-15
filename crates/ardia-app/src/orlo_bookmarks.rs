use std::collections::{BTreeMap, BTreeSet};
use std::path::Path;
use std::sync::Arc;
use std::time::Duration;

use ardia_state::ProfileId;
use ardia_state::bookmarks::{BookmarkTree, bookmark_uuid_for};
use ardia_state::store::ReplaceBookmarksOutcome;
use ardia_state::sync_engine::IndexMap;
use ardia_sync::adapters::BOOKMARK;
use ardia_sync::adapters::bookmarks::{applied_tree, bookmark_value, extract_values};
use orlo_sync_client::bookmarks::{Entry, Root, Snapshot, cycle_scoped, is_url};
use orlo_sync_client::client::{Client, Status};
use serde_json::{Value, json};

use crate::coordinator::AppCoordinator;

struct Native {
    snapshot: Snapshot,
    raw_keys: BTreeMap<String, String>,
    raw: IndexMap<String, Value>,
    local_only: BTreeSet<String>,
}

fn capture(tree: &BookmarkTree) -> Result<Native, String> {
    let raw = extract_values(tree, &|_| None);
    let mut raw_keys = BTreeMap::new();
    let mut rows = Vec::new();
    let mut roots = BTreeMap::new();
    let mut places: BTreeMap<(Root, Option<String>), u32> = BTreeMap::new();
    let mut local_only = BTreeSet::new();
    for (record, value) in &raw {
        let key = record
            .strip_prefix(BOOKMARK)
            .ok_or("Unexpected bookmark identifier.")?;
        let value = bookmark_value(Some(value)).ok_or("Unexpected bookmark data.")?;
        let id = bookmark_uuid_for(key);
        if raw_keys.insert(id.clone(), key.to_owned()).is_some() {
            return Err(
                "Two local bookmarks have the same identifier. No data was changed.".into(),
            );
        }
        let (root, parent) = match value.p.as_str() {
            "bar" => (Root::Toolbar, None),
            "other" => (Root::Other, None),
            parent => (
                roots
                    .get(parent)
                    .copied()
                    .ok_or("A bookmark folder was not loaded.")?,
                Some(bookmark_uuid_for(parent)),
            ),
        };
        roots.insert(key.to_owned(), root);
        if value.u.as_ref().is_some_and(|url| !is_url(url)) {
            local_only.insert(id);
            continue;
        }
        let position = places.entry((root, parent.clone())).or_default();
        rows.push(Entry {
            id,
            root,
            parent,
            title: value.t,
            url: value.u,
            position: *position,
        });
        *position = position.saturating_add(1);
    }
    let snapshot = Snapshot::capture(rows).map_err(|e| e.to_string())?;
    Ok(Native {
        snapshot,
        raw_keys,
        raw,
        local_only,
    })
}

fn replay(tree: &BookmarkTree, native: &Native, rows: Vec<Entry>) -> Result<BookmarkTree, String> {
    let now = ardia_state::store::now_ms();
    let expected = Snapshot::capture(rows.clone()).map_err(|e| e.to_string())?;
    let key = |id: &str| {
        native
            .raw_keys
            .get(id)
            .cloned()
            .unwrap_or_else(|| id.to_owned())
    };
    let saved: BTreeSet<&str> = rows
        .iter()
        .filter(|row| row.is_folder())
        .map(|r| r.id.as_str())
        .collect();
    let row_ids: BTreeSet<&str> = rows.iter().map(|r| r.id.as_str()).collect();
    if native
        .local_only
        .iter()
        .any(|id| row_ids.contains(id.as_str()))
    {
        return Err(
            "A local-only bookmark conflicts with a synced bookmark. No data was changed.".into(),
        );
    }
    let mut visible = IndexMap::new();
    for row in &rows {
        let root = match row.root {
            Root::Toolbar => "bar",
            Root::Other => "other",
        };
        let parent = row
            .parent
            .as_ref()
            .map_or_else(|| root.to_owned(), |id| key(id));
        let record = format!("{BOOKMARK}{}", key(&row.id));
        let previous = native
            .raw
            .get(&record)
            .and_then(|v| bookmark_value(Some(v)));
        let mut value = json!({
            "k": if row.is_folder() { "f" } else { "u" },
            "p": parent, "t": row.title,
            "a": previous.map_or_else(|| json!(now), |old| old.a),
            "pos": format!("{:08x}", row.position),
        });
        if let Some(url) = &row.url {
            value["u"] = json!(url);
        }
        visible.insert(record, value);
    }
    for (index, id) in native.local_only.iter().enumerate() {
        let native_key = key(id);
        let record = format!("{BOOKMARK}{native_key}");
        if let Some(mut value) = native.raw.get(&record).cloned() {
            value["pos"] = json!(format!("local-{index:08x}"));
            if value["p"].as_str().is_none_or(|parent| {
                parent != "bar"
                    && parent != "other"
                    && !saved.contains(bookmark_uuid_for(parent).as_str())
            }) {
                value["p"] = json!("other");
            }
            visible.insert(record, value);
        }
    }
    let next = applied_tree(tree, &visible, now)
        .ok_or("Volta could not reconstruct the bookmark folders.")?;
    if capture(&next)?.snapshot != expected {
        return Err("The bookmark folders did not round-trip. No data was changed.".into());
    }
    Ok(next)
}

fn tree_at(
    app: &AppCoordinator,
    profile: &ProfileId,
    engine: &str,
) -> Result<Arc<BookmarkTree>, String> {
    let state = app.store().snapshot();
    if !crate::orlo_browser_data::eligible(app)
        || crate::orlo_browser_data::regular_engine(&state, profile).as_deref() != Some(engine)
        || !state.profiles.keys().any(|id| {
            crate::orlo_browser_data::regular_engine(&state, id).as_deref() == Some(engine)
                && app.engine_profile(id).is_some()
        })
        || !app.engine_bookmarks_read(engine)
    {
        return Err(
            "Open the linked regular profile and let bookmarks load before syncing.".into(),
        );
    }
    let tree = state
        .bookmarks_of(profile)
        .cloned()
        .ok_or("Bookmarks are not loaded yet.")?;
    Ok(tree)
}

pub(crate) fn sync(
    app: &AppCoordinator,
    client: &Client,
    checkpoint: &Path,
    profile: &ProfileId,
    engine: &str,
    scope: &str,
    origin: &str,
) -> Result<Status, String> {
    if !client
        .browser_data_settings()
        .map_err(|e| e.to_string())?
        .bookmarks
    {
        return Err("Turn on syncing bookmarks first.".into());
    }
    cycle_scoped(
        client,
        checkpoint,
        scope,
        || {
            if !crate::orlo_browser_data::profile_still_matches(app, origin, profile, engine) {
                return Err("The browser profile or sync server changed.".into());
            }
            let tree = tree_at(app, profile, engine)?;
            Ok(capture(&tree)?.snapshot)
        },
        |before, rows| {
            if !crate::orlo_browser_data::profile_still_matches(app, origin, profile, engine) {
                return Err("The browser profile or sync server changed.".into());
            }
            let tree = tree_at(app, profile, engine)?;
            let native = capture(&tree)?;
            if &native.snapshot != before {
                return Err("Local bookmarks changed. Sync again to include your edits.".into());
            }
            let next = replay(&tree, &native, rows)?;
            match app
                .store()
                .replace_bookmarks_if_current(engine, Some(&tree), Arc::new(next))
            {
                ReplaceBookmarksOutcome::Applied if app.store().flush(Duration::from_secs(5)) => {
                    Ok(())
                }
                ReplaceBookmarksOutcome::Applied => Err(
                    "Volta could not confirm bookmarks were saved. Sync again to recover.".into(),
                ),
                _ => Err("Local bookmarks changed. Sync again to include your edits.".into()),
            }
        },
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use ardia_state::ids::IdGen;

    #[test]
    fn native_tree_round_trip_preserves_nested_and_local_only_bookmarks() {
        let ids = IdGen::new(0);
        let mut tree = BookmarkTree::new("normal", 0);
        let toolbar = tree.bar();
        let other = tree.other();
        let folder = tree.add_folder(&ids, &toolbar, None, "Work", 1).unwrap();
        tree.add_url(&ids, &folder, None, "First", "https://example.com/1", 1)
            .unwrap();
        tree.add_url(&ids, &folder, None, "Second", "https://example.com/2", 1)
            .unwrap();
        let private_file = tree
            .add_url(&ids, &other, None, "Disk", "file:///local-only", 1)
            .unwrap();
        let capture_before = capture(&tree).unwrap();
        assert_eq!(capture_before.snapshot.entries().count(), 3);
        assert!(
            capture_before
                .snapshot
                .entries()
                .all(|row| row.root == Root::Toolbar)
        );
        let rows: Vec<_> = capture_before.snapshot.entries().cloned().collect();
        let result = replay(&tree, &capture_before, rows).unwrap();
        assert_eq!(
            result.children(folder.as_str()),
            tree.children(folder.as_str())
        );
        assert!(result.get(private_file.as_str()).is_some());
    }
}
