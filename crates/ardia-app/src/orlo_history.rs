use std::sync::Arc;

use ardia_state::{BrowserState, ProfileId};
use base64::{Engine as _, engine::general_purpose::URL_SAFE_NO_PAD};
use orlo_sync_client::client::{CategoryView, Client};
use orlo_sync_client::history::{self, Operation, Projection, SourceVisit};
use zeroize::Zeroizing;

use crate::coordinator::AppCoordinator;

static ACCESS: parking_lot::Mutex<()> = parking_lot::Mutex::new(());
const OPT_IN: &str = "History sync requires the explicitly paired regular default profile.";

fn permits(state: &BrowserState, profile: &ProfileId) -> bool {
    if profile != &ProfileId::default_profile()
        || profile.is_incognito()
        || !state.profiles.contains_key(profile)
    {
        return false;
    }
    let engine = state.engine_profile(profile);
    !state.profiles.keys().any(|other| {
        other != profile && !other.is_incognito() && state.engine_profile(other) == engine
    })
}

fn eligible(app: &AppCoordinator, state: &BrowserState, profile: &ProfileId) -> bool {
    let config = app.config();
    cfg!(target_os = "macos")
        && crate::cli::is_orlo_bundle()
        && !config.scratch
        && !config.background
        && !config.safe_mode
        && !app.is_shutting_down()
        && permits(state, profile)
}

fn client(app: &AppCoordinator, state: &BrowserState) -> Result<Option<Client>, String> {
    let Some(origin) = state
        .settings
        .orlo_sync_server
        .clone()
        .or_else(ardia_state::settings::default_orlo_sync_server)
        .filter(|origin| !origin.is_empty())
    else {
        return Ok(None);
    };
    let root = app
        .config()
        .data_dir
        .as_ref()
        .ok_or(OPT_IN)?
        .join("orlo-saved-links");
    let (token, key, account, epoch) = match crate::orlo_registration::pairing_secrets(&origin) {
        Ok(credentials) => credentials,
        Err(problem) if problem == "Register this Mac first." => return Ok(None),
        Err(problem) => return Err(problem),
    };
    let mut vault = Zeroizing::new([0u8; 32]);
    if URL_SAFE_NO_PAD
        .decode_slice(&*key, &mut *vault)
        .map_err(|_| OPT_IN)?
        != 32
    {
        return Err(OPT_IN.into());
    }
    let client = Client::new(&root, &origin, &account, &token, epoch, &vault)
        .map_err(|error| error.to_string())?;
    if !client
        .browser_data_settings()
        .map_err(|error| error.to_string())?
        .history
    {
        return Ok(None);
    }
    Ok(Some(client))
}

pub(crate) fn refresh(
    app: &Arc<AppCoordinator>,
    profile: &ProfileId,
    enabled: bool,
) -> Result<CategoryView<Projection>, String> {
    let _guard = ACCESS.lock();
    let state = app.store().snapshot();
    if !enabled || !eligible(app, &state, profile) {
        return Err(OPT_IN.into());
    }
    let client = client(app, &state)?.ok_or(OPT_IN)?;
    let visits = state
        .history_of(profile)
        .into_iter()
        .flat_map(|page| page.entries())
        .flat_map(|entry| {
            let times = if entry.visit_times.is_empty() {
                std::slice::from_ref(&entry.last_visit)
            } else {
                entry.visit_times.as_slice()
            };
            times.iter().rev().map(move |&visited_at_ms| SourceVisit {
                url: &entry.url,
                title: &entry.title,
                visited_at_ms,
                private: false,
            })
        })
        .collect::<Vec<_>>();
    let mut visits = visits;
    visits.sort_unstable_by_key(|row| std::cmp::Reverse(row.visited_at_ms));
    history::refresh(&client, ardia_state::store::now_ms(), visits)
        .map_err(|error| error.to_string())
}

pub(crate) fn queue_erase(
    app: &AppCoordinator,
    profile: &ProfileId,
    operation: Operation,
    enabled: bool,
) -> Result<(), String> {
    let _guard = ACCESS.lock();
    let state = app.store().snapshot();
    if !enabled || !eligible(app, &state, profile) || !matches!(operation, Operation::Erase { .. })
    {
        return Err(OPT_IN.into());
    }
    let client = client(app, &state)?.ok_or(OPT_IN)?;
    history::queue(&client, operation).map_err(|error| error.to_string())?;
    Ok(())
}

fn queue_native(
    app: &AppCoordinator,
    profile: &ProfileId,
    operations: Vec<Operation>,
) -> Result<(), String> {
    let _guard = ACCESS.lock();
    let state = app.store().snapshot();
    if !eligible(app, &state, profile) || operations.is_empty() {
        return Ok(());
    }
    if let Some(client) = client(app, &state)? {
        history::queue_many(&client, operations).map_err(|error| error.to_string())?;
    }
    Ok(())
}

pub(crate) fn defer_page_erase(app: &AppCoordinator, action: &ardia_state::Action) -> bool {
    let until = ardia_state::store::now_ms();
    let (profile, urls) = match action {
        ardia_state::Action::RemoveHistory { profile, url } => (profile, std::slice::from_ref(url)),
        ardia_state::Action::RemoveHistoryPages { profile, urls } => (profile, urls.as_slice()),
        _ => return false,
    };
    if !eligible(app, &app.store().snapshot(), profile) {
        return false;
    }
    let operations: Vec<_> = urls
        .iter()
        .filter_map(|url| history::forget(url, until).ok())
        .collect();
    if operations.is_empty() {
        return false;
    }
    let action = action.clone();
    let profile = profile.clone();
    let owner = app.weak();
    std::thread::Builder::new()
        .name("orlo-history-delete".into())
        .spawn(move || {
            let Some(app) = owner.upgrade() else {
                return;
            };
            let queue_failed = queue_native(&app, &profile, operations).is_err();
            app.post(move |app| {
                if app.dispatch_action(action).is_ok() && queue_failed {
                    local_only_notice(app);
                }
            });
        })
        .is_ok()
}

pub(crate) async fn queue_native_clear(
    app: &AppCoordinator,
    profile: &ProfileId,
    since: Option<i64>,
    until: i64,
) -> bool {
    if !eligible(app, &app.store().snapshot(), profile) {
        return true;
    }
    let Ok(operation) = history::clear(since, until) else {
        return false;
    };
    let (send, receive) = futures::channel::oneshot::channel();
    let owner = app.weak();
    let profile = profile.clone();
    if std::thread::Builder::new()
        .name("orlo-history-clear".into())
        .spawn(move || {
            let queued = owner
                .upgrade()
                .is_some_and(|app| queue_native(&app, &profile, vec![operation]).is_ok());
            let _ = send.send(queued);
        })
        .is_err()
    {
        return false;
    }
    receive.await.unwrap_or(false)
}

pub(crate) fn local_only_notice(app: &AppCoordinator) {
    let state = app.store().snapshot();
    if let Some(window) = crate::approval_notices::notice_window(&state) {
        let message = ardia_ui::i18n::tr(
            "History was deleted only on this device. The synced deletion could not be saved.",
        );
        let _ = app.dispatch_quietly(ardia_state::Action::PushToast {
            window,
            toast: crate::approval_notices::notice_toast(
                message.to_owned(),
                ardia_state::store::now_ms(),
            ),
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use ardia_state::persistence::session::{LoadOptions, SessionData};

    #[test]
    fn only_the_normal_default_history_can_be_captured() {
        let state = BrowserState::from_session(SessionData::fresh(LoadOptions::default()), 1);
        assert!(permits(&state, &ProfileId::default_profile()));
        assert!(!permits(&state, &ProfileId::new("other")));
        assert!(!permits(&state, &ProfileId::new("incognito")));
    }
}
