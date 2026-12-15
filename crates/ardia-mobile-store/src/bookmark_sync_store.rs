use crate::{
    Store, StoreEvent, StoreResult,
    bookmarks::{self, Bookmark},
};

impl Store {
    pub fn add_scoped_bookmark(
        &self,
        space: Option<String>,
        url: String,
        title: String,
        now: i64,
    ) -> StoreResult<bool> {
        let changed = self
            .db
            .write(move |tx| bookmarks::add_scoped(tx, space.as_deref(), &url, &title, now))?;
        if changed {
            self.emit(StoreEvent::BookmarksChanged);
        }
        Ok(changed)
    }

    pub fn scoped_bookmarks_for_sync(&self, space: Option<&str>) -> StoreResult<Vec<Bookmark>> {
        self.db.writer().flush()?;
        self.db.read(|conn| bookmarks::scoped(conn, space))
    }

    pub fn remove_scoped_bookmark(&self, space: Option<String>, id: String) -> StoreResult<bool> {
        let removed = self
            .db
            .write(move |tx| bookmarks::remove_scoped_leaf(tx, space.as_deref(), &id))?;
        if removed {
            self.emit(StoreEvent::BookmarksChanged);
        }
        Ok(removed)
    }

    pub fn search_scoped_bookmarks(
        &self,
        query: &str,
        limit: u32,
        space: &str,
        include_unattributed: bool,
    ) -> StoreResult<Vec<Bookmark>> {
        self.db.writer().flush()?;
        self.db
            .read(|conn| bookmarks::search_scoped(conn, query, limit, space, include_unattributed))
    }

    pub fn replace_scoped_bookmarks_if_matches(
        &self,
        space: Option<String>,
        expected: Vec<Bookmark>,
        next: Vec<Bookmark>,
    ) -> StoreResult<bool> {
        let applied = self.db.write(move |tx| {
            bookmarks::replace_scoped_if_matches(tx, space.as_deref(), &expected, &next)
        })?;
        if applied {
            self.emit(StoreEvent::BookmarksChanged);
        }
        Ok(applied)
    }
}
