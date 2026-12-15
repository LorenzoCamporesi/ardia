use futures::channel::oneshot;
use gpui::Context;
use orlo_sync_client::browser_data::{BrowserDataCommand, BrowserDataView, Kind};

use super::{SettingsWindowView, panes};

#[derive(Default)]
pub(super) struct BrowserDataUi {
    pub(super) view: Option<BrowserDataView>,
    pub(super) failure: Option<String>,
    pub(super) busy: bool,
    generation: u64,
}

impl BrowserDataUi {
    pub(super) fn reset(&mut self) {
        self.generation += 1;
        self.view = None;
        self.failure = None;
        self.busy = false;
    }
}

impl SettingsWindowView {
    pub(super) fn orlo_browser_data_command(&mut self, command: &str, cx: &mut Context<Self>) {
        if !cfg!(target_os = "macos")
            || !self.orlo_registered
            || self.orlo_sync_server_dirty
            || self.orlo_browser_data.busy
        {
            return;
        }
        let Some(profile) = panes::selected_profile(self)
            .filter(|id| id == &ardia_state::ProfileId::default_profile())
        else {
            return;
        };
        let settings = self
            .orlo_browser_data
            .view
            .as_ref()
            .map(|view| view.settings);
        let action = match command {
            "orloDataRead" => BrowserDataCommand::Read,
            "orloDataHistory" => BrowserDataCommand::Set {
                kind: Kind::History,
                enabled: !settings.is_some_and(|s| s.history),
            },
            "orloDataBookmarks" => BrowserDataCommand::Set {
                kind: Kind::Bookmarks,
                enabled: !settings.is_some_and(|s| s.bookmarks),
            },
            "orloDataRefresh" => BrowserDataCommand::Refresh,
            _ => {
                let Some((action, index)) = command.split_once(':') else {
                    return;
                };
                let Ok(index) = index.parse::<usize>() else {
                    return;
                };
                let Some(row) = self
                    .orlo_browser_data
                    .view
                    .as_ref()
                    .and_then(|view| view.recent_history.get(index))
                else {
                    return;
                };
                match action {
                    "orloDataOpenHistory" => {
                        self.host.dispatch(ardia_state::Action::OpenWindow {
                            kind: ardia_state::windows::WindowKind::Main,
                            profile: Some(profile),
                            url: Some(row.url.clone()),
                            frame: None,
                        });
                        return;
                    }
                    "orloDataForgetHistory" => BrowserDataCommand::ForgetVisit {
                        url: row.url.clone(),
                        time: row.visited_at_ms,
                    },
                    _ => return,
                }
            }
        };
        let state = &mut self.orlo_browser_data;
        state.busy = true;
        state.failure = None;
        let generation = state.generation;
        let (reply, result) = oneshot::channel();
        self.host.orlo_browser_data(
            self.orlo_registration_origin.clone(),
            profile,
            action,
            reply,
        );
        cx.spawn(async move |this, cx| {
            let result = result
                .await
                .unwrap_or_else(|_| Err("Browser data sync is unavailable in this build.".into()));
            let _ = this.update(cx, |view, cx| {
                let state = &mut view.orlo_browser_data;
                if state.generation != generation {
                    return;
                }
                state.busy = false;
                match result {
                    Ok(data) => state.view = Some(data),
                    Err(error) => state.failure = Some(error),
                }
                cx.notify();
            });
        })
        .detach();
        cx.notify();
    }
}
