use ardia_state::ProfileId;
use futures::channel::oneshot;
use gpui::{ClipboardItem, Context};
use orlo_sync_client::browser_data::{BrowserDataCommand, Kind};

use crate::host::{OrloBrowserDataCommand, OrloBrowserDataView};

use super::{SettingsWindowView, panes};

#[derive(Default)]
pub(super) struct BrowserDataUi {
    pub(super) view: Option<OrloBrowserDataView>,
    pub(super) failure: Option<String>,
    pub(super) busy: bool,
    selection: Option<ProfileId>,
    requested: Option<ProfileId>,
    generation: u64,
}

impl BrowserDataUi {
    pub(super) fn reset(&mut self) {
        self.generation += 1;
        self.view = None;
        self.failure = None;
        self.busy = false;
        self.requested = None;
    }
}

impl SettingsWindowView {
    // Don't infer consent from an incognito Settings window. Match only a normal
    // profile that the user selected here, or the normal Settings source.
    pub(super) fn orlo_browser_profile(&self) -> Option<ProfileId> {
        if self.profile.as_ref().is_some_and(ProfileId::is_incognito)
            || (self.profile.is_none()
                && self
                    .state
                    .main_window_for(None)
                    .and_then(|id| self.state.window(id.as_str()))
                    .is_some_and(|window| window.profile_id.is_incognito()))
        {
            return None;
        }
        self.orlo_browser_data
            .selection
            .clone()
            .filter(|id| !id.is_incognito() && self.state.profiles.contains_key(id))
            .or_else(|| panes::selected_profile(self).filter(|id| !id.is_incognito()))
    }

    pub(super) fn orlo_browser_data_current(&self) -> Option<&OrloBrowserDataView> {
        let state = &self.orlo_browser_data;
        (state.requested.is_some() && self.orlo_browser_profile() == state.requested)
            .then_some(state.view.as_ref())
            .flatten()
    }

    pub(super) fn orlo_browser_data_command(&mut self, command: &str, cx: &mut Context<Self>) {
        if !cfg!(target_os = "macos") || !self.orlo_registered || self.orlo_sync_server_dirty {
            return;
        }
        let Some(mut profile) = self.orlo_browser_profile() else {
            return;
        };
        let mut command = command;
        if let Some(id) = command.strip_prefix("orloDataProfile:") {
            let id = ProfileId::new(id);
            if id.is_incognito() || !self.state.profiles.contains_key(&id) || id == profile {
                return;
            }
            self.orlo_browser_data.reset();
            self.orlo_browser_data.selection = Some(id.clone());
            self.orlo_browser_profile_code
                .update(cx, |input, cx| input.set_text(String::new(), false, cx));
            profile = id;
            command = "orloDataRead";
        }
        let state = &self.orlo_browser_data;
        if state.busy && state.requested.as_ref() == Some(&profile) {
            return;
        }
        let current = self.orlo_browser_data_current();
        let data = current.map(|view| &view.data);
        let scope = current.and_then(|view| view.scope.as_deref());
        let action = match command {
            "orloDataRead" => OrloBrowserDataCommand::Data(BrowserDataCommand::Read),
            "orloDataCreateProfile" if current.is_some() && scope.is_none() => {
                OrloBrowserDataCommand::CreateProfileCode
            }
            "orloDataJoinProfile" if current.is_some() && scope.is_none() => {
                let code = self
                    .orlo_browser_profile_code
                    .read(cx)
                    .text()
                    .trim()
                    .to_owned();
                if code.len() != 34
                    || !code.starts_with("p_")
                    || !code.as_bytes()[2..]
                        .iter()
                        .all(|b| b.is_ascii_digit() || matches!(b, b'a'..=b'f'))
                {
                    self.orlo_browser_data.failure = Some("Enter a valid profile code.".into());
                    cx.notify();
                    return;
                }
                OrloBrowserDataCommand::JoinProfileCode(code)
            }
            "orloDataCopyProfile" => {
                if let Some(code) = scope.filter(|code| code.starts_with("p_")) {
                    cx.write_to_clipboard(ClipboardItem::new_string(code.to_owned()));
                }
                return;
            }
            _ if scope.is_none() => return,
            "orloDataHistory" => OrloBrowserDataCommand::Data(BrowserDataCommand::Set {
                kind: Kind::History,
                enabled: !data.is_some_and(|v| v.settings.history),
            }),
            "orloDataBookmarks" => OrloBrowserDataCommand::Data(BrowserDataCommand::Set {
                kind: Kind::Bookmarks,
                enabled: !data.is_some_and(|v| v.settings.bookmarks),
            }),
            "orloDataOpenTabs" => OrloBrowserDataCommand::Data(BrowserDataCommand::Set {
                kind: Kind::OpenTabs,
                enabled: !data.is_some_and(|v| v.settings.open_tabs),
            }),
            "orloDataRefresh" => OrloBrowserDataCommand::Data(BrowserDataCommand::Refresh),
            _ => {
                let Some((action, index)) = command.split_once(':') else {
                    return;
                };
                let Ok(index) = index.parse::<usize>() else {
                    return;
                };
                let Some(row) = data.and_then(|v| v.recent_history.get(index)) else {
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
                    "orloDataForgetHistory" => {
                        OrloBrowserDataCommand::Data(BrowserDataCommand::ForgetVisit {
                            url: row.url.clone(),
                            time: row.visited_at_ms,
                        })
                    }
                    _ => return,
                }
            }
        };
        let state = &mut self.orlo_browser_data;
        if state.requested.as_ref() != Some(&profile) {
            state.reset();
        }
        state.requested = Some(profile.clone());
        state.busy = true;
        state.failure = None;
        let generation = state.generation;
        let (reply, result) = oneshot::channel();
        self.host.orlo_browser_data(
            self.orlo_registration_origin.clone(),
            profile.clone(),
            action,
            reply,
        );
        cx.spawn(async move |this, cx| {
            let result = result
                .await
                .unwrap_or_else(|_| Err("Browser data sync is unavailable in this build.".into()));
            let _ = this.update(cx, |view, cx| {
                let is_current = view.orlo_browser_profile().as_ref() == Some(&profile);
                let state = &mut view.orlo_browser_data;
                if state.generation != generation {
                    return;
                }
                state.busy = false;
                if !is_current {
                    state.reset();
                    return;
                }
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
