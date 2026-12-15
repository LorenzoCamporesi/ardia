use crate::{
    Store, StoreEvent, StoreResult,
    bookmarks::{self, Bookmark},
};

impl Store {
    pub fn add_primary_bookmark(&self, url: String, title: String, now: i64) -> StoreResult<bool> {
        let changed = self
            .db
            .write(move |tx| bookmarks::add_primary(tx, &url, &title, now))?;
        if changed {
            self.emit(StoreEvent::BookmarksChanged);
        }
        Ok(changed)
    }

    pub fn primary_bookmarks_for_sync(&self) -> StoreResult<Vec<Bookmark>> {
        self.db.writer().flush()?;
        self.db.read(bookmarks::primary)
    }

    pub fn replace_primary_bookmarks_if_matches(
        &self,
        expected: Vec<Bookmark>,
        next: Vec<Bookmark>,
    ) -> StoreResult<bool> {
        let applied = self
            .db
            .write(move |tx| bookmarks::replace_primary_if_matches(tx, &expected, &next))?;
        if applied {
            self.emit(StoreEvent::BookmarksChanged);
        }
        Ok(applied)
    }
}
