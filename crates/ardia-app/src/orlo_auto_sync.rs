use std::sync::Arc;
use std::time::{Duration, Instant};

use parking_lot::{Condvar, Mutex};

use crate::coordinator::AppCoordinator;

const EDIT_DELAY: Duration = Duration::from_secs(5);
const POLL_DELAY: Duration = Duration::from_secs(30);

#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) enum Outcome {
    Idle,
    More,
    Offline,
    Busy,
}

#[derive(Default)]
struct Schedule {
    foreground: bool,
    stopped: bool,
    poll: Option<Instant>,
    edit: Option<Instant>,
    not_before: Option<Instant>,
    offline_streak: u32,
}

impl Schedule {
    fn activate(&mut self, now: Instant) {
        self.foreground = true;
        self.poll = Some(now);
        self.not_before = None;
    }

    fn due(&self) -> Option<Instant> {
        if self.stopped || !self.foreground {
            return None;
        }
        let at = self.poll.into_iter().chain(self.edit).min()?;
        Some(self.not_before.map_or(at, |limit| limit.max(at)))
    }

    fn begin(&mut self, now: Instant) {
        self.poll = None;
        if self.edit.is_some_and(|at| at <= now) {
            self.edit = None;
        }
    }

    fn finished(&mut self, now: Instant, outcome: Outcome) {
        if outcome != Outcome::Offline {
            self.offline_streak = 0;
        }
        let wait = match outcome {
            Outcome::Idle => POLL_DELAY,
            Outcome::Busy | Outcome::More => EDIT_DELAY,
            Outcome::Offline => {
                let seconds = (5_u64 << self.offline_streak.min(3)).min(30);
                self.offline_streak = self.offline_streak.saturating_add(1);
                Duration::from_secs(seconds)
            }
        };
        let next = now + wait;
        self.not_before = (outcome == Outcome::Offline).then_some(next);
        self.poll = Some(self.poll.map_or(next, |requested| requested.min(next)));
    }
}

#[derive(Default)]
pub(crate) struct AutoSync {
    state: Mutex<Schedule>,
    changed: Condvar,
    pub(crate) flight: Mutex<()>,
}

impl AutoSync {
    pub(crate) fn in_foreground(&self) -> bool {
        let state = self.state.lock();
        state.foreground && !state.stopped
    }

    pub(crate) fn schedule_local_change(&self) {
        self.state.lock().edit = Some(Instant::now() + EDIT_DELAY);
        self.changed.notify_one();
    }

    pub(crate) fn stop(&self) {
        self.state.lock().stopped = true;
        self.changed.notify_one();
    }

    #[cfg(target_os = "macos")]
    fn foreground(&self, active: bool) {
        let mut state = self.state.lock();
        if active {
            state.activate(Instant::now());
        } else {
            state.foreground = false;
        }
        self.changed.notify_one();
    }

    fn wait(&self) -> bool {
        let mut state = self.state.lock();
        while !state.stopped {
            if let Some(deadline) = state.due() {
                let now = Instant::now();
                if deadline <= now {
                    state.begin(now);
                    return true;
                }
                self.changed.wait_for(&mut state, deadline - now);
            } else {
                self.changed.wait(&mut state);
            }
        }
        false
    }
}

pub(crate) fn start(app: &AppCoordinator) {
    if !crate::orlo_browser_data::eligible(app) {
        return;
    }
    {
        let mut state = app.orlo_auto_sync.state.lock();
        // Keep the periodic clock anchored even when edits arrive continuously.
        state.activate(Instant::now());
    }
    let schedule = Arc::clone(&app.orlo_auto_sync);
    let owner = app.weak();
    if std::thread::Builder::new()
        .name("orlo-browser-data-auto".into())
        .spawn(move || {
            let mut cursor = 0;
            while schedule.wait() {
                let Some(app) = owner.upgrade() else { break };
                let result = crate::orlo_browser_data::refresh_linked_profiles(&app, &mut cursor);
                drop(app);
                schedule.state.lock().finished(Instant::now(), result);
            }
        })
        .is_err()
    {
        log::warn!("Volta could not start browser data auto-sync");
    }
}

pub(crate) fn observe_foreground(app: &AppCoordinator) {
    if !crate::orlo_browser_data::eligible(app) {
        return;
    }
    #[cfg(target_os = "macos")]
    {
        use crate::note_center::{Center, Queue, observe_forever};
        use block2::RcBlock;
        use objc2::runtime::AnyObject;
        use std::ptr::NonNull;

        for (name, active) in [
            ("NSApplicationDidBecomeActiveNotification", true),
            ("NSApplicationDidResignActiveNotification", false),
        ] {
            let owner = app.weak();
            let block = RcBlock::new(move |_: NonNull<AnyObject>| {
                if let Some(app) = owner.upgrade() {
                    app.orlo_auto_sync.foreground(active);
                }
            });
            observe_forever(Center::App, name, Queue::Main, &block);
        }
        let owner = app.weak();
        let wake = RcBlock::new(move |_: NonNull<AnyObject>| {
            if let Some(app) = owner.upgrade()
                && app.orlo_auto_sync.in_foreground()
            {
                app.orlo_auto_sync.foreground(true);
            }
        });
        observe_forever(
            Center::Workspace,
            "NSWorkspaceDidWakeNotification",
            Queue::Main,
            &wake,
        );
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn startup_edits_and_foreground_poll_keep_an_independent_deadline() {
        let now = Instant::now();
        let mut s = Schedule::default();
        assert_eq!(s.due(), None);
        s.activate(now);
        assert_eq!(s.due(), Some(now));
        s.begin(now);
        s.finished(now, Outcome::Idle);
        s.edit = Some(now + Duration::from_secs(8));
        assert_eq!(s.due(), s.edit);
        s.edit = Some(now + Duration::from_secs(40));
        assert_eq!(s.due(), Some(now + POLL_DELAY));
        s.begin(now + POLL_DELAY);
        assert!(s.edit.is_some());
        s.foreground = false;
        assert_eq!(s.due(), None);
        s.activate(now + Duration::from_secs(60));
        assert!(
            s.due()
                .is_some_and(|due| due <= now + Duration::from_secs(60))
        );
        s.stopped = true;
        assert_eq!(s.due(), None);
    }

    #[test]
    fn manual_contention_retries_and_server_backlog_does_not_wait_a_full_poll() {
        for outcome in [Outcome::Busy, Outcome::More] {
            let now = Instant::now();
            let mut s = Schedule::default();
            s.activate(now);
            s.begin(now);
            s.finished(now, outcome);
            assert_eq!(s.due(), Some(now + EDIT_DELAY));
        }
    }

    #[test]
    fn edits_do_not_bypass_the_capped_offline_backoff() {
        let now = Instant::now();
        let mut s = Schedule::default();
        s.activate(now);
        for seconds in [5, 10, 20, 30, 30] {
            s.begin(now);
            s.finished(now, Outcome::Offline);
            s.edit = Some(now);
            assert_eq!(s.due(), Some(now + Duration::from_secs(seconds)));
        }
        s.activate(now);
        assert_eq!(s.due(), Some(now));
        s.begin(now);
        s.finished(now, Outcome::Idle);
        assert_eq!(s.offline_streak, 0);
    }
}
