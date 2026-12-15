use rusqlite::{Connection, Row, Transaction, params};

use ardia_omnibox::safety::{LONGEST_TITLE, clamp_text, is_clean_id};

use crate::error::{StoreError, StoreResult};
use crate::history::keeps_url;
use crate::rows::like_pattern;

const MOST_BOOKMARKS_PER_SPACE: usize = 50_000;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum BookmarkKind {
    Folder,
    Bookmark,
}

impl BookmarkKind {
    #[must_use]
    pub const fn key(self) -> &'static str {
        match self {
            Self::Folder => "folder",
            Self::Bookmark => "bookmark",
        }
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct Bookmark {
    pub id: String,
    pub parent_id: Option<String>,
    pub space_id: Option<String>,
    pub kind: BookmarkKind,
    pub title: String,
    pub url: Option<String>,
    pub position: f64,
    pub updated_ms: i64,
}

fn from_row(row: &Row<'_>) -> rusqlite::Result<Bookmark> {
    let kind: String = row.get(3)?;
    let position: f64 = row.get(6)?;
    Ok(Bookmark {
        id: row.get(0)?,
        parent_id: row.get(1)?,
        space_id: row.get(2)?,
        kind: if kind == "folder" {
            BookmarkKind::Folder
        } else {
            BookmarkKind::Bookmark
        },
        title: row.get(4)?,
        url: row.get(5)?,
        position: if position.is_finite() { position } else { 0.0 },
        updated_ms: row.get(7)?,
    })
}

const COLUMNS: &str = "id, parent_id, space_id, kind, title, url, position, updated_ms";

fn clean(bookmark: &Bookmark) -> Option<Bookmark> {
    if !is_clean_id(&bookmark.id)
        || bookmark
            .parent_id
            .as_deref()
            .is_some_and(|p| !is_clean_id(p) || p == bookmark.id)
    {
        return None;
    }
    let url = match bookmark.kind {
        BookmarkKind::Folder => None,
        BookmarkKind::Bookmark => Some(bookmark.url.clone().filter(|url| keeps_url(url))?),
    };
    Some(Bookmark {
        title: clamp_text(bookmark.title.trim(), LONGEST_TITLE),
        url,
        position: if bookmark.position.is_finite() {
            bookmark.position
        } else {
            0.0
        },
        ..bookmark.clone()
    })
}

pub fn replace_space(
    tx: &Transaction<'_>,
    space_id: Option<&str>,
    items: &[Bookmark],
) -> StoreResult<u64> {
    if items.len() > MOST_BOOKMARKS_PER_SPACE {
        return Err(StoreError::TooLarge {
            field: "bookmarks",
            limit: u64::try_from(MOST_BOOKMARKS_PER_SPACE).unwrap_or(u64::MAX),
        });
    }
    match space_id {
        Some(space) => tx.execute("DELETE FROM bookmarks WHERE space_id = ?1", params![space])?,
        None => tx.execute("DELETE FROM bookmarks WHERE space_id IS NULL", [])?,
    };
    tx.execute_batch("PRAGMA defer_foreign_keys = ON")?;
    let ids: std::collections::HashSet<&str> = items.iter().map(|b| b.id.as_str()).collect();
    let mut stored = 0u64;
    for item in items {
        let Some(mut bookmark) = clean(item) else {
            continue;
        };
        bookmark.space_id = space_id.map(str::to_owned);
        if bookmark
            .parent_id
            .as_deref()
            .is_some_and(|parent| !ids.contains(parent))
        {
            bookmark.parent_id = None;
        }
        tx.prepare_cached(&format!(
            "INSERT INTO bookmarks ({COLUMNS}) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8) \
             ON CONFLICT(id) DO UPDATE SET parent_id = excluded.parent_id, space_id = excluded.space_id, \
             kind = excluded.kind, title = excluded.title, url = excluded.url, position = excluded.position, \
             updated_ms = excluded.updated_ms"
        ))?
        .execute(params![
            bookmark.id,
            bookmark.parent_id,
            bookmark.space_id,
            bookmark.kind.key(),
            bookmark.title,
            bookmark.url,
            bookmark.position,
            bookmark.updated_ms,
        ])?;
        stored = stored.saturating_add(1);
    }
    tx.execute(
        "UPDATE bookmarks SET parent_id = NULL WHERE parent_id IS NOT NULL AND parent_id NOT IN (SELECT id FROM bookmarks)",
        [],
    )?;
    Ok(stored)
}

pub fn add_scoped(
    tx: &Transaction<'_>,
    space: Option<&str>,
    url: &str,
    title: &str,
    now: i64,
) -> StoreResult<bool> {
    if !keeps_url(url) {
        return Err(StoreError::Invalid("bookmark URL"));
    }
    let exists = tx.query_row(
        "SELECT EXISTS(SELECT 1 FROM bookmarks WHERE space_id IS ?2 AND url = ?1)",
        params![url, space],
        |row| row.get::<_, bool>(0),
    )?;
    if exists {
        return Ok(false);
    }
    let count = tx.query_row(
        "SELECT COUNT(*) FROM bookmarks WHERE space_id IS ?1",
        params![space],
        |row| row.get::<_, i64>(0),
    )?;
    if count >= 20_000 {
        return Err(StoreError::TooLarge {
            field: "profile bookmarks",
            limit: 20_000,
        });
    }
    tx.execute(
        "INSERT INTO bookmarks(id,parent_id,space_id,kind,title,url,position,updated_ms) \
         VALUES (?1,NULL,?5,'bookmark',?2,?3,(SELECT COALESCE(MAX(position),-1)+1 FROM bookmarks WHERE space_id IS ?5 AND parent_id IS NULL),?4)",
        params![uuid::Uuid::new_v4().hyphenated().to_string(), clamp_text(title.trim(), LONGEST_TITLE), url, now, space],
    )?;
    Ok(true)
}

pub fn scoped(conn: &Connection, space: Option<&str>) -> StoreResult<Vec<Bookmark>> {
    let mut statement = conn.prepare_cached(&format!(
        "SELECT {COLUMNS} FROM bookmarks WHERE space_id IS ?1 ORDER BY parent_id, position, id LIMIT 20001"
    ))?;
    let rows = statement.query_map(params![space], from_row)?;
    let result = rows.collect::<rusqlite::Result<Vec<_>>>()?;
    if result.len() > 20_000 {
        return Err(StoreError::TooLarge {
            field: "profile bookmarks",
            limit: 20_000,
        });
    }
    Ok(result)
}

pub fn replace_scoped_if_matches(
    tx: &Transaction<'_>,
    space: Option<&str>,
    expected: &[Bookmark],
    items: &[Bookmark],
) -> StoreResult<bool> {
    if scoped(tx, space)? != expected {
        return Ok(false);
    }
    if tx.query_row(
        "SELECT EXISTS(SELECT 1 FROM bookmarks child JOIN bookmarks parent ON child.parent_id = parent.id WHERE (child.space_id IS ?1 OR parent.space_id IS ?1) AND child.space_id IS NOT parent.space_id)",
        params![space], |row| row.get::<_, bool>(0),
    )? {
        return Err(StoreError::Invalid("bookmark tree has a parent in another space"));
    }
    let old: std::collections::BTreeMap<&str, &Bookmark> =
        expected.iter().map(|b| (b.id.as_str(), b)).collect();
    let ids: std::collections::HashSet<&str> = items.iter().map(|b| b.id.as_str()).collect();
    if ids.len() != items.len()
        || items.iter().any(|b| {
            let unchanged_local_data = old.get(b.id.as_str()).is_some_and(|existing| {
                existing.kind == b.kind && existing.url == b.url && existing.title == b.title
            });
            b.space_id.as_deref() != space
                || !b.position.is_finite()
                || (!unchanged_local_data && clean(b).is_none())
                || b.parent_id
                    .as_deref()
                    .is_some_and(|parent| !ids.contains(parent))
        })
    {
        return Err(StoreError::Invalid("invalid profile bookmark tree"));
    }
    tx.execute_batch("PRAGMA defer_foreign_keys = ON")?;
    let mut other_space = tx.prepare_cached(
        "SELECT EXISTS(SELECT 1 FROM bookmarks WHERE id = ?1 AND space_id IS NOT ?2)",
    )?;
    let sql = format!(
        "INSERT INTO bookmarks ({COLUMNS}) VALUES (?1, ?2, ?8, ?3, ?4, ?5, ?6, ?7) \
         ON CONFLICT(id) DO UPDATE SET parent_id=excluded.parent_id, kind=excluded.kind, title=excluded.title, \
         url=excluded.url, position=excluded.position, updated_ms=excluded.updated_ms WHERE bookmarks.space_id IS excluded.space_id"
    );
    let mut assign = tx.prepare_cached(&sql)?;
    for item in items {
        if other_space.query_row(params![item.id, space], |row| row.get::<_, bool>(0))? {
            return Err(StoreError::Invalid("bookmark belongs to another space"));
        }
        if old.get(item.id.as_str()).copied() != Some(item) {
            assign.execute(params![
                item.id,
                item.parent_id,
                item.kind.key(),
                item.title,
                item.url,
                item.position,
                item.updated_ms,
                space
            ])?;
        }
    }
    let mut remove = tx.prepare_cached("DELETE FROM bookmarks WHERE id = ?1 AND space_id IS ?2")?;
    for removed in expected
        .iter()
        .filter(|item| !ids.contains(item.id.as_str()))
    {
        remove.execute(params![removed.id, space])?;
    }
    if scoped(tx, space)?.len() != items.len() {
        return Err(StoreError::Invalid(
            "bookmark changes did not apply atomically",
        ));
    }
    Ok(true)
}

pub fn children(
    conn: &Connection,
    space_id: Option<&str>,
    parent_id: Option<&str>,
) -> StoreResult<Vec<Bookmark>> {
    let mut statement = conn.prepare_cached(&format!(
        "SELECT {COLUMNS} FROM bookmarks WHERE space_id IS ?1 AND parent_id IS ?2 ORDER BY position, id"
    ))?;
    let rows = statement.query_map(params![space_id, parent_id], from_row)?;
    Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
}

pub fn search(conn: &Connection, text: &str, limit: u32) -> StoreResult<Vec<Bookmark>> {
    let pattern = like_pattern(text.trim());
    let mut statement = conn.prepare_cached(&format!(
        "SELECT {COLUMNS} FROM bookmarks WHERE kind = 'bookmark' AND (title LIKE ?1 ESCAPE '\\' OR url LIKE ?1 ESCAPE '\\') \
         ORDER BY updated_ms DESC LIMIT ?2"
    ))?;
    let rows = statement.query_map(params![pattern, limit.min(1000)], from_row)?;
    Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
}

pub fn remove_scoped_leaf(
    tx: &Transaction<'_>,
    space: Option<&str>,
    id: &str,
) -> StoreResult<bool> {
    Ok(tx.execute(
        "DELETE FROM bookmarks WHERE id = ?1 AND space_id IS ?2 AND kind = 'bookmark' AND NOT EXISTS (SELECT 1 FROM bookmarks child WHERE child.parent_id = ?1)",
        params![id, space],
    )? == 1)
}

pub fn search_scoped(
    conn: &Connection,
    pattern: &str,
    limit: u32,
    space: &str,
    include_unattributed: bool,
) -> StoreResult<Vec<Bookmark>> {
    let pattern = like_pattern(pattern);
    let mut statement = conn.prepare_cached(&format!(
        "SELECT {COLUMNS} FROM bookmarks WHERE kind = 'bookmark' AND (title LIKE ?1 ESCAPE '\\' OR url LIKE ?1 ESCAPE '\\') AND (space_id IS ?3 OR (?4 AND space_id IS NULL)) ORDER BY updated_ms DESC LIMIT ?2"
    ))?;
    let rows = statement.query_map(
        params![pattern, limit.min(1000), space, include_unattributed],
        from_row,
    )?;
    Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
}

pub fn all_urls(conn: &Connection, limit: u32) -> StoreResult<Vec<(String, String)>> {
    let mut statement = conn.prepare_cached(
        "SELECT url, title FROM bookmarks WHERE kind = 'bookmark' AND url IS NOT NULL ORDER BY updated_ms DESC LIMIT ?1",
    )?;
    let rows = statement.query_map(params![limit], |row| Ok((row.get(0)?, row.get(1)?)))?;
    Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
}

#[cfg(test)]
mod orlo_sync_tests {
    use super::*;

    fn fixture() -> Connection {
        let conn = Connection::open_in_memory().unwrap();
        conn.execute_batch("PRAGMA foreign_keys=ON; CREATE TABLE bookmarks (
            id TEXT PRIMARY KEY NOT NULL, parent_id TEXT REFERENCES bookmarks(id) ON DELETE CASCADE,
            space_id TEXT, kind TEXT NOT NULL, title TEXT NOT NULL, url TEXT, position REAL NOT NULL,
            updated_ms INTEGER NOT NULL
        ); INSERT INTO bookmarks VALUES ('folder',NULL,NULL,'folder','Folder',NULL,0,1);
        INSERT INTO bookmarks VALUES ('child','folder',NULL,'bookmark','Child','https://example.com',0,1);
        INSERT INTO bookmarks VALUES ('unrelated',NULL,'private-space','bookmark','Other','https://example.net',0,1);").unwrap();
        conn
    }

    #[test]
    fn reparenting_before_a_delete_preserves_the_child_and_unrelated_spaces() {
        let mut conn = fixture();
        let before = scoped(&conn, None).unwrap();
        let mut child = before.iter().find(|r| r.id == "child").unwrap().clone();
        child.parent_id = None;
        let tx = conn.transaction().unwrap();
        assert!(replace_scoped_if_matches(&tx, None, &before, &[child]).unwrap());
        tx.commit().unwrap();
        let remaining = scoped(&conn, None).unwrap();
        assert_eq!(remaining.len(), 1);
        assert!(remaining.first().is_some_and(|row| row.id == "child"));
        assert_eq!(
            children(&conn, Some("private-space"), None).unwrap().len(),
            1
        );
    }

    #[test]
    fn an_other_space_id_cannot_be_moved_and_a_stale_capture_cannot_replace_the_tree() {
        let mut conn = fixture();
        let before = scoped(&conn, None).unwrap();
        let mut collision = children(&conn, Some("private-space"), None)
            .unwrap()
            .remove(0);
        collision.space_id = None;
        {
            let tx = conn.transaction().unwrap();
            assert!(replace_scoped_if_matches(&tx, None, &before, &[collision]).is_err());
        }
        conn.execute("UPDATE bookmarks SET title='edited' WHERE id='child'", [])
            .unwrap();
        {
            let tx = conn.transaction().unwrap();
            assert!(!replace_scoped_if_matches(&tx, None, &before, &[]).unwrap());
        }
        assert_eq!(scoped(&conn, None).unwrap().len(), 2);
    }
    #[test]
    fn adding_a_star_without_legacy_pairing_writes_a_native_primary_bookmark_once() {
        let mut conn = fixture();
        let tx = conn.transaction().unwrap();
        assert!(add_scoped(&tx, None, "https://example.net", "Main collection", 2).unwrap());
        assert!(!add_scoped(&tx, None, "https://example.net", "Main collection", 2).unwrap());
        tx.commit().unwrap();
        assert!(
            scoped(&conn, None)
                .unwrap()
                .iter()
                .any(|b| b.title == "Main collection")
        );
        assert_eq!(
            children(&conn, Some("private-space"), None).unwrap().len(),
            1
        );
    }
    #[test]
    fn native_sections_keep_legacy_local_and_remove_only_the_target_leaf() {
        let mut conn = fixture();
        let scoped_a = Some("orlo-section:a");
        let scoped_b = Some("orlo-section:b");
        let tx = conn.transaction().unwrap();
        assert!(add_scoped(&tx, scoped_a, "https://same.example", "Work", 2).unwrap());
        assert!(add_scoped(&tx, scoped_b, "https://same.example", "Personal", 2).unwrap());
        let a = scoped(&tx, scoped_a).unwrap();
        let b = scoped(&tx, scoped_b).unwrap();
        assert!(!remove_scoped_leaf(&tx, scoped_a, &b[0].id).unwrap());
        assert!(remove_scoped_leaf(&tx, scoped_a, &a[0].id).unwrap());
        tx.commit().unwrap();
        assert!(scoped(&conn, scoped_a).unwrap().is_empty());
        assert_eq!(scoped(&conn, scoped_b).unwrap(), b);
        assert_eq!(scoped(&conn, None).unwrap().len(), 2);
    }
}
