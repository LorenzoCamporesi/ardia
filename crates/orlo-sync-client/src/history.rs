use std::collections::{BTreeMap, BTreeSet};

use serde::{Deserialize, Serialize};
use url::Url;

use crate::{
    EventError,
    category::{Category, CategoryBatch},
    client::{CategoryView, Client, ClientError, Status},
};

pub const KIND: &str = "history_v1";
pub const PRIMARY_SCOPE: &str = "primary";
pub const CAPTURE_LIMIT: usize = 2_000;
pub const RETENTION_MS: i64 = 90 * 86_400_000;
pub const MAX_VISITS_PER_OPERATION: usize = 64;
const MAX_OPERATION_BYTES: usize = 48 * 1024;
const MAX_VISITS: usize = 10_000;
const MAX_URL_BYTES: usize = 4096;
const MAX_TITLE_BYTES: usize = 1024;
const MAX_ERASE_SCOPES: usize = 20_000;
const MAX_INTERVALS: usize = 16_384;
const MAX_VISITED_AT_MS: i64 = 253_402_300_799_999;

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Visit {
    pub url: String,
    pub title: String,
    pub visited_at_ms: i64,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Interval {
    pub from_ms: i64,
    pub through_ms: i64,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "op", rename_all = "snake_case", deny_unknown_fields)]
pub enum Operation {
    Record {
        visits: Vec<Visit>,
    },
    Erase {
        url: Option<String>,
        interval: Interval,
    },
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Projection {
    visits: BTreeMap<i64, BTreeMap<String, String>>,
    all_erased: Vec<Interval>,
    erased_by_page: BTreeMap<String, Vec<Interval>>,
    visit_count: usize,
    dropped_through_ms: i64,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CaptureScope {
    PairedRegularProfile,
    UnpairedOrPrivate,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SourceVisit<'a> {
    pub url: &'a str,
    pub title: &'a str,
    pub visited_at_ms: i64,
    pub private: bool,
}

impl Projection {
    pub fn visits(&self) -> impl Iterator<Item = Visit> + '_ {
        self.visits
            .iter()
            .rev()
            .flat_map(|(&visited_at_ms, pages)| {
                pages.iter().map(move |(url, title)| Visit {
                    url: url.clone(),
                    title: title.clone(),
                    visited_at_ms,
                })
            })
    }

    pub fn missing_local<'a>(
        &'a self,
        local: impl IntoIterator<Item = SourceVisit<'a>>,
    ) -> Vec<Visit> {
        let local: BTreeSet<(i64, String)> = local
            .into_iter()
            .filter_map(|row| clean_native(CaptureScope::PairedRegularProfile, row))
            .map(|visit| (visit.visited_at_ms, visit.url))
            .collect();
        self.visits()
            .filter(|visit| !local.contains(&(visit.visited_at_ms, visit.url.clone())))
            .collect()
    }

    pub fn native_erasures<'a>(
        &self,
        scope: CaptureScope,
        local: impl IntoIterator<Item = SourceVisit<'a>>,
    ) -> Vec<Visit> {
        local
            .into_iter()
            .filter_map(|row| clean_native(scope, row))
            .filter(|row| self.erased(&row.url, row.visited_at_ms))
            .collect()
    }

    pub fn plan_capture<'a>(
        &self,
        scope: CaptureScope,
        local: impl IntoIterator<Item = SourceVisit<'a>>,
    ) -> Result<Vec<Operation>, EventError> {
        let mut unique = BTreeMap::new();
        for row in local.into_iter().filter_map(|row| clean_native(scope, row)) {
            if self.erased(&row.url, row.visited_at_ms)
                || row.visited_at_ms <= self.dropped_through_ms
                || self
                    .visits
                    .get(&row.visited_at_ms)
                    .and_then(|pages| pages.get(&row.url))
                    .is_some()
            {
                continue;
            }
            unique.insert((row.visited_at_ms, row.url.clone()), row);
        }
        let mut result = Vec::new();
        let mut batch = Vec::new();
        let mut bytes = 64;
        for row in unique.into_values() {
            let item_bytes = serde_json::to_vec(&row)
                .map_err(|_| EventError::Format)?
                .len()
                + 1;
            if batch.len() >= MAX_VISITS_PER_OPERATION || bytes + item_bytes > MAX_OPERATION_BYTES {
                result.push(Operation::Record {
                    visits: std::mem::take(&mut batch),
                });
                bytes = 64;
            }
            batch.push(row);
            bytes += item_bytes;
        }
        if !batch.is_empty() {
            result.push(Operation::Record { visits: batch });
        }
        Ok(result)
    }

    fn erased(&self, url: &str, time: i64) -> bool {
        contains(&self.all_erased, time)
            || self
                .erased_by_page
                .get(url)
                .is_some_and(|ranges| contains(ranges, time))
    }

    fn insert_visits(&mut self, visits: Vec<Visit>) {
        for visit in visits {
            if self.erased(&visit.url, visit.visited_at_ms)
                || visit.visited_at_ms <= self.dropped_through_ms
            {
                continue;
            }
            let pages = self.visits.entry(visit.visited_at_ms).or_default();
            if pages.insert(visit.url, visit.title).is_none() {
                self.visit_count += 1;
            }
        }
        while self.visit_count > MAX_VISITS {
            let Some(mut earliest) = self.visits.first_entry() else {
                break;
            };
            if earliest.get_mut().pop_first().is_some() {
                self.dropped_through_ms = self.dropped_through_ms.max(*earliest.key());
                self.visit_count -= 1;
            }
            if earliest.get().is_empty() {
                earliest.remove_entry();
            }
        }
    }

    fn erase(&mut self, url: Option<&str>, interval: Interval) -> Result<(), EventError> {
        let existing = match url {
            None => self.all_erased.as_slice(),
            Some(url) => {
                if !self.erased_by_page.contains_key(url)
                    && self.erased_by_page.len() >= MAX_ERASE_SCOPES
                {
                    return Err(EventError::QueueFull);
                }
                self.erased_by_page
                    .get(url)
                    .map(Vec::as_slice)
                    .unwrap_or_default()
            }
        };
        let merged = merge(existing, interval);
        let old_count = existing.len();
        let total =
            self.all_erased.len() + self.erased_by_page.values().map(Vec::len).sum::<usize>();
        if total - old_count + merged.len() > MAX_INTERVALS {
            return Err(EventError::QueueFull);
        }
        match url {
            None => self.all_erased = merged,
            Some(url) => {
                self.erased_by_page.insert(url.to_owned(), merged);
            }
        }
        let mut remove_times = Vec::new();
        for (&time, pages) in self
            .visits
            .range_mut(interval.from_ms..=interval.through_ms)
        {
            match url {
                None => {
                    self.visit_count -= pages.len();
                    pages.clear();
                }
                Some(url) => {
                    if pages.remove(url).is_some() {
                        self.visit_count -= 1;
                    }
                }
            }
            if pages.is_empty() {
                remove_times.push(time);
            }
        }
        for time in remove_times {
            self.visits.remove(&time);
        }
        Ok(())
    }
}

impl Category for Projection {
    type Change = Operation;
    const KIND: &'static str = KIND;

    fn apply(&mut self, change: Self::Change) -> Result<(), EventError> {
        match change {
            Operation::Record { visits } => {
                if visits.is_empty()
                    || visits.len() > MAX_VISITS_PER_OPERATION
                    || visits.iter().any(|visit| {
                        canonical_url(&visit.url).as_ref() != Some(&visit.url)
                            || !valid_time(visit.visited_at_ms)
                            || visit.title.len() > MAX_TITLE_BYTES
                            || visit.title.chars().any(char::is_control)
                    })
                {
                    return Err(EventError::Format);
                }
                self.insert_visits(visits);
                Ok(())
            }
            Operation::Erase { url, interval } => {
                if !valid_time(interval.from_ms)
                    || !valid_time(interval.through_ms)
                    || interval.from_ms > interval.through_ms
                    || url
                        .as_ref()
                        .is_some_and(|url| canonical_url(url).as_ref() != Some(url))
                {
                    return Err(EventError::Format);
                }
                self.erase(url.as_deref(), interval)
            }
        }
    }
}

pub fn refresh<'a>(
    client: &Client,
    now_ms: i64,
    local: impl IntoIterator<Item = SourceVisit<'a>>,
) -> Result<CategoryView<Projection>, ClientError> {
    refresh_scoped(client, PRIMARY_SCOPE, now_ms, local)
}

pub fn refresh_scoped<'a>(
    client: &Client,
    scope: &str,
    now_ms: i64,
    local: impl IntoIterator<Item = SourceVisit<'a>>,
) -> Result<CategoryView<Projection>, ClientError> {
    let current = client.execute_category_batch::<Projection>(scope, None, true)?;
    if !matches!(current.status, Status::Synced) {
        return Ok(current);
    }
    let changes = current.projection.plan_capture(
        CaptureScope::PairedRegularProfile,
        local
            .into_iter()
            .filter(|visit| {
                visit.visited_at_ms >= now_ms.saturating_sub(RETENTION_MS)
                    && visit.visited_at_ms <= now_ms
            })
            .take(CAPTURE_LIMIT),
    )?;
    if changes.is_empty() {
        return Ok(current);
    }
    enqueue(client, scope, current, changes, true)
}

pub fn queue(client: &Client, change: Operation) -> Result<CategoryView<Projection>, ClientError> {
    queue_many(client, vec![change])
}

pub fn queue_scoped(
    client: &Client,
    scope: &str,
    change: Operation,
) -> Result<CategoryView<Projection>, ClientError> {
    queue_many_scoped(client, scope, vec![change])
}

pub fn queue_many(
    client: &Client,
    changes: Vec<Operation>,
) -> Result<CategoryView<Projection>, ClientError> {
    queue_many_scoped(client, PRIMARY_SCOPE, changes)
}

pub fn queue_many_scoped(
    client: &Client,
    scope: &str,
    changes: Vec<Operation>,
) -> Result<CategoryView<Projection>, ClientError> {
    let current = client.execute_category_batch::<Projection>(scope, None, false)?;
    if changes.is_empty() {
        return Ok(current);
    }
    enqueue(client, scope, current, changes, false)
}

fn enqueue(
    client: &Client,
    scope: &str,
    current: CategoryView<Projection>,
    changes: Vec<Operation>,
    refresh: bool,
) -> Result<CategoryView<Projection>, ClientError> {
    let sequence = current
        .accepted_batch
        .unwrap_or_default()
        .checked_add(1)
        .ok_or(EventError::QueueFull)?;
    client.execute_category_batch::<Projection>(
        scope,
        Some(CategoryBatch { sequence, changes }),
        refresh,
    )
}

pub fn forget(url: &str, through_ms: i64) -> Result<Operation, EventError> {
    erase_url(url, None, through_ms)
}

pub fn erase_url(
    url: &str,
    from_ms: Option<i64>,
    through_ms: i64,
) -> Result<Operation, EventError> {
    let url = canonical_url(url).ok_or(EventError::Format)?;
    erase(Some(url), from_ms, through_ms)
}

pub fn clear(from_ms: Option<i64>, through_ms: i64) -> Result<Operation, EventError> {
    erase(None, from_ms, through_ms)
}

fn erase(
    url: Option<String>,
    from_ms: Option<i64>,
    through_ms: i64,
) -> Result<Operation, EventError> {
    let interval = Interval {
        from_ms: from_ms.unwrap_or(1),
        through_ms,
    };
    if !valid_time(interval.from_ms) || !valid_time(through_ms) || interval.from_ms > through_ms {
        return Err(EventError::Format);
    }
    Ok(Operation::Erase { url, interval })
}

fn clean_native(scope: CaptureScope, row: SourceVisit<'_>) -> Option<Visit> {
    if scope != CaptureScope::PairedRegularProfile || row.private || !valid_time(row.visited_at_ms)
    {
        return None;
    }
    let url = canonical_url(row.url)?;
    let title: String = row
        .title
        .chars()
        .filter(|ch| !ch.is_control())
        .scan(0, |bytes, ch| {
            *bytes += ch.len_utf8();
            (*bytes <= MAX_TITLE_BYTES).then_some(ch)
        })
        .collect();
    Some(Visit {
        url,
        title,
        visited_at_ms: row.visited_at_ms,
    })
}

fn canonical_url(raw: &str) -> Option<String> {
    if raw.is_empty()
        || raw.len() > MAX_URL_BYTES
        || raw
            .chars()
            .any(|ch| ch.is_control() || ch.is_whitespace() || ch == '\\')
    {
        return None;
    }
    let mut url = Url::parse(raw).ok()?;
    if !matches!(url.scheme(), "http" | "https")
        || url.host().is_none()
        || !url.username().is_empty()
        || url.password().is_some()
    {
        return None;
    }
    url.set_fragment(None);
    let canonical = url.to_string();
    (canonical.len() <= MAX_URL_BYTES).then_some(canonical)
}

fn valid_time(time: i64) -> bool {
    (1..=MAX_VISITED_AT_MS).contains(&time)
}

fn contains(ranges: &[Interval], time: i64) -> bool {
    let i = ranges.partition_point(|range| range.through_ms < time);
    ranges.get(i).is_some_and(|range| range.from_ms <= time)
}

fn merge(ranges: &[Interval], new: Interval) -> Vec<Interval> {
    let mut sorted = ranges.to_vec();
    sorted.push(new);
    sorted.sort_unstable_by_key(|range| range.from_ms);
    let mut result: Vec<Interval> = Vec::new();
    for range in sorted {
        if let Some(last) = result.last_mut()
            && range.from_ms <= last.through_ms.saturating_add(1)
        {
            last.through_ms = last.through_ms.max(range.through_ms);
        } else {
            result.push(range);
        }
    }
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    fn row(url: &str, time: i64) -> SourceVisit<'_> {
        SourceVisit {
            url,
            title: "title",
            visited_at_ms: time,
            private: false,
        }
    }

    fn ingest(projection: &mut Projection, rows: &[SourceVisit<'_>]) {
        for operation in projection
            .plan_capture(CaptureScope::PairedRegularProfile, rows.iter().cloned())
            .unwrap()
        {
            projection.apply(operation).unwrap();
        }
    }

    #[test]
    fn only_explicitly_paired_regular_web_visits_leave_the_device() {
        let history = Projection::default();
        let rows = [
            row("https://normal.example/a#ignored", 1),
            SourceVisit {
                private: true,
                ..row("https://private.example/a", 2)
            },
            row("https://person:token@hidden.example/a", 3),
            row("file:///private/doc", 4),
            row("https://bad.example a", 5),
        ];
        assert!(
            history
                .plan_capture(CaptureScope::UnpairedOrPrivate, rows.clone())
                .unwrap()
                .is_empty()
        );
        assert_eq!(
            history
                .plan_capture(CaptureScope::PairedRegularProfile, rows)
                .unwrap(),
            vec![Operation::Record {
                visits: vec![Visit {
                    url: "https://normal.example/a".into(),
                    title: "title".into(),
                    visited_at_ms: 1,
                }]
            }]
        );
    }

    #[test]
    fn native_imports_are_not_recaptured_and_absence_is_not_deletion() {
        let first = row("https://one.example/", 1);
        let second = row("https://two.example/", 2);
        let mut history = Projection::default();
        ingest(&mut history, &[first.clone()]);
        assert_eq!(history.missing_local([second.clone()]).len(), 1);
        let updates = history
            .plan_capture(CaptureScope::PairedRegularProfile, [first, second])
            .unwrap();
        assert_eq!(updates.len(), 1);
        ingest(&mut history, &[row("https://two.example/", 2)]);
        assert!(
            history
                .plan_capture(CaptureScope::PairedRegularProfile, [])
                .unwrap()
                .is_empty()
        );
        assert_eq!(history.visits().count(), 2);
    }

    #[test]
    fn a_retried_offline_visit_does_not_resurrect_a_deleted_url() {
        let rows = [
            row("https://one.example/", 10),
            row("https://two.example/", 15),
        ];
        let mut history = Projection::default();
        let offline = history
            .plan_capture(CaptureScope::PairedRegularProfile, rows.clone())
            .unwrap();
        ingest(&mut history, &rows);
        history.apply(forget(rows[0].url, 20).unwrap()).unwrap();
        for retry in offline {
            history.apply(retry).unwrap();
        }
        assert_eq!(
            history.visits().map(|r| r.url).collect::<Vec<_>>(),
            ["https://two.example/"]
        );
        assert_eq!(
            history
                .native_erasures(CaptureScope::PairedRegularProfile, rows)
                .len(),
            1
        );
        ingest(&mut history, &[row("https://one.example/", 21)]);
        assert_eq!(history.visits().count(), 2);
    }

    #[test]
    fn selective_range_and_full_clear_preserve_only_newer_or_unaffected_visits() {
        let rows = [
            row("https://one.example/", 1),
            row("https://one.example/", 20),
            row("https://one.example/", 30),
            row("https://two.example/", 25),
        ];
        let mut history = Projection::default();
        let offline = history
            .plan_capture(CaptureScope::PairedRegularProfile, rows.clone())
            .unwrap();
        ingest(&mut history, &rows);
        history.apply(clear(Some(15), 25).unwrap()).unwrap();
        assert_eq!(
            history
                .visits()
                .map(|r| r.visited_at_ms)
                .collect::<Vec<_>>(),
            [30, 1]
        );
        history.apply(clear(None, 30).unwrap()).unwrap();
        for retry in offline {
            history.apply(retry).unwrap();
        }
        assert_eq!(history.visits().count(), 0);
        ingest(&mut history, &[row("https://new.example/", 31)]);
        assert_eq!(history.visits().count(), 1);
    }

    #[test]
    fn invalid_remote_batch_does_not_partially_apply() {
        let mut history = Projection::default();
        let visits = vec![
            Visit {
                url: "https://safe.example/".into(),
                title: "title".into(),
                visited_at_ms: 1,
            },
            Visit {
                url: "file:///local".into(),
                title: "bad".into(),
                visited_at_ms: 2,
            },
        ];
        assert_eq!(
            history.apply(Operation::Record { visits }),
            Err(EventError::Format)
        );
        assert_eq!(history.visits().count(), 0);
    }
}
