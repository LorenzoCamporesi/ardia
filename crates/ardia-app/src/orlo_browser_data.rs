use std::sync::Arc;

use ardia_state::{BrowserState, ProfileId};
use ardia_ui::host::{OrloBrowserDataCommand, OrloBrowserDataView};
use orlo_sync_client::{
    bookmarks,
    browser_data::{BrowserDataCommand, BrowserDataView},
    client::{Client, Status},
    history,
};

use crate::coordinator::AppCoordinator;

/// Normal aliases which explicitly share browser data (e.g. desktop containers)
/// are one logical sync unit. A second binding would duplicate visits and could
/// apply bookmarks from one account slot into a different slot's data store.
pub(crate) fn regular_engine(state: &BrowserState, profile: &ProfileId) -> Option<String> {
    (state.profiles.contains_key(profile) && !profile.is_incognito())
        .then(|| state.engine_profile(profile))
        .filter(|engine| !ProfileId::new(engine).is_incognito())
}

pub(crate) fn scope_for(client: &Client, engine: &str) -> Result<Option<String>, String> {
    if engine.is_empty() {
        return Ok(Some(history::PRIMARY_SCOPE.to_owned()));
    }
    client
        .profile_scope(engine)
        .map_err(|error| error.to_string())
}

pub(crate) fn eligible(app: &AppCoordinator) -> bool {
    cfg!(target_os = "macos")
        && crate::cli::is_orlo_bundle()
        && !app.config.scratch
        && !app.config.background
        && !app.config.safe_mode
        && !app.is_shutting_down()
}

pub(crate) fn execute(
    app: &Arc<AppCoordinator>,
    origin: &str,
    profile: &ProfileId,
    command: OrloBrowserDataCommand,
) -> Result<OrloBrowserDataView, String> {
    if !eligible(app) {
        return Err("Browser data sync is unavailable in this build.".into());
    }
    let _flight = app.orlo_auto_sync.flight.lock();
    let snapshot = app.store().snapshot();
    let engine =
        regular_engine(&snapshot, profile).ok_or("Only regular profiles can sync browser data.")?;
    let effective = configured_origin(&snapshot);
    if effective.as_deref() != Some(origin) {
        return Err("Save the server address first.".into());
    }
    let connection = Connection::open(app, origin)?;
    let client = &connection.client;
    let changes_preferences = matches!(
        &command,
        OrloBrowserDataCommand::CreateProfileCode
            | OrloBrowserDataCommand::JoinProfileCode(_)
            | OrloBrowserDataCommand::Data(BrowserDataCommand::Set { enabled: true, .. })
    );
    let command = match command {
        OrloBrowserDataCommand::Data(command) => command,
        OrloBrowserDataCommand::CreateProfileCode if !engine.is_empty() => {
            client
                .create_profile_scope(&engine)
                .map_err(|error| error.to_string())?;
            BrowserDataCommand::Read
        }
        OrloBrowserDataCommand::JoinProfileCode(code) if !engine.is_empty() => {
            client
                .bind_profile(&engine, code.trim())
                .map_err(|error| error.to_string())?;
            BrowserDataCommand::Read
        }
        _ => return Err("The main browser data store is already linked.".into()),
    };
    let scope = scope_for(client, &engine)?;
    let settings = match &command {
        BrowserDataCommand::Set { kind, enabled } if scope.is_some() => {
            client.set_browser_data(*kind, *enabled)
        }
        _ => client.browser_data_settings(),
    }
    .map_err(|error| error.to_string())?;

    if changes_preferences && scope.is_some() {
        app.orlo_auto_sync.schedule_local_change();
    }
    let view = connection.refresh_profile(
        app,
        origin,
        profile,
        &engine,
        scope.as_deref(),
        settings,
        &command,
    )?;
    Ok(OrloBrowserDataView { data: view, scope })
}

pub(super) fn configured_origin(state: &BrowserState) -> Option<String> {
    state
        .settings
        .orlo_sync_server
        .clone()
        .or_else(ardia_state::settings::default_orlo_sync_server)
}

struct Connection {
    root: std::path::PathBuf,
    account: String,
    epoch: u64,
    client: Client,
}

impl Connection {
    fn open(app: &AppCoordinator, origin: &str) -> Result<Self, String> {
        let root = app
            .data_dir()
            .ok_or("Volta could not open browser data sync.")?
            .join("orlo-saved-links");
        let (token, key, account, epoch) = crate::orlo_registration::pairing_secrets(origin)?;
        let client = Client::from_encoded_key(&root, origin, &account, &token, epoch, &key)
            .map_err(|error| error.to_string())?;
        Ok(Self {
            root,
            account,
            epoch,
            client,
        })
    }

    fn refresh_profile(
        &self,
        app: &Arc<AppCoordinator>,
        origin: &str,
        profile: &ProfileId,
        engine: &str,
        scope: Option<&str>,
        settings: orlo_sync_client::browser_data::BrowserDataSettings,
        command: &BrowserDataCommand,
    ) -> Result<BrowserDataView, String> {
        let client = &self.client;
        let mut view = BrowserDataView {
            settings,
            ..Default::default()
        };
        let Some(scope_value) = scope else {
            return Ok(view);
        };
        if !profile_still_matches(app, origin, profile, engine) {
            return Err("The browser profile or sync server changed.".into());
        }
        if settings.history {
            let result = match command {
                BrowserDataCommand::Refresh => {
                    crate::orlo_history::refresh(app, profile, client, engine, scope_value)
                }
                BrowserDataCommand::ForgetVisit { url, time } => {
                    let operation = history::erase_url(url, Some(*time), *time)
                        .map_err(|error| error.to_string())?;
                    crate::orlo_history::queue_erase(
                        app,
                        profile,
                        operation,
                        client,
                        engine,
                        scope_value,
                    )?;
                    client
                        .execute_category_batch::<history::Projection>(scope_value, None, true)
                        .map_err(|error| error.to_string())
                }
                _ => client
                    .execute_category_batch::<history::Projection>(scope_value, None, false)
                    .map_err(|error| error.to_string()),
            };
            match result {
                Ok(result) => {
                    view.history = Some(result.status);
                    view.recent_history = result.projection.visits().take(20).collect();
                }
                Err(_) => view.history = Some(Status::Rejected),
            }
        }

        if matches!(command, BrowserDataCommand::Refresh)
            && settings.bookmarks
            && !outage(view.history)
            && profile_still_matches(app, origin, profile, engine)
        {
            let checkpoint = bookmarks::scoped_checkpoint_file(
                &self.root.join("bookmark-checkpoints"),
                origin,
                &self.account,
                self.epoch,
                scope_value,
            );
            view.bookmarks = Some(
                crate::orlo_bookmarks::sync(
                    app,
                    client,
                    &checkpoint,
                    profile,
                    engine,
                    scope_value,
                    origin,
                )
                .unwrap_or(Status::Rejected),
            );
        }
        Ok(view)
    }
}

fn outage(status: Option<Status>) -> bool {
    matches!(status, Some(Status::Offline | Status::AccountChanged))
}

pub(super) fn profile_still_matches(
    app: &AppCoordinator,
    origin: &str,
    profile: &ProfileId,
    engine: &str,
) -> bool {
    let snapshot = app.store().snapshot();
    eligible(app)
        && configured_origin(&snapshot).as_deref() == Some(origin)
        && regular_engine(&snapshot, profile).as_deref() == Some(engine)
}

fn normal_engines(state: &BrowserState) -> std::collections::BTreeMap<String, ProfileId> {
    let mut profiles = std::collections::BTreeMap::new();
    for profile in state.profiles.keys() {
        if let Some(engine) = regular_engine(state, profile) {
            profiles.entry(engine).or_insert_with(|| profile.clone());
        }
    }
    profiles
}

pub(crate) fn refresh_linked_profiles(
    app: &Arc<AppCoordinator>,
    offset: &mut usize,
) -> crate::orlo_auto_sync::Outcome {
    use crate::orlo_auto_sync::Outcome;
    let Some(_flight) = app.orlo_auto_sync.flight.try_lock() else {
        return Outcome::Busy;
    };
    if !eligible(app)
        || app
            .data_dir()
            .is_none_or(|dir| !dir.join("orlo-saved-links").is_dir())
    {
        return Outcome::Idle;
    }
    let state = app.store().snapshot();
    let Some(origin) = configured_origin(&state) else {
        return Outcome::Idle;
    };
    let Ok(connection) = Connection::open(app, &origin) else {
        return Outcome::Idle;
    };
    let Ok(settings) = connection.client.browser_data_settings() else {
        return Outcome::Idle;
    };
    if !settings.history && !settings.bookmarks {
        return Outcome::Idle;
    }
    let profiles: Vec<_> = normal_engines(&state)
        .into_iter()
        .filter_map(|(engine, profile)| {
            scope_for(&connection.client, &engine)
                .ok()
                .flatten()
                .map(|scope| (profile, engine, scope))
        })
        .collect();
    if profiles.is_empty() {
        *offset = 0;
        return Outcome::Idle;
    }
    let mut pending = false;
    let mut loading = Vec::new();
    let mut visited = 0;
    for (profile, engine, scope) in profiles
        .iter()
        .cycle()
        .skip(*offset % profiles.len())
        .take(profiles.len().min(4))
    {
        if !app.orlo_auto_sync.in_foreground()
            || !profile_still_matches(app, &origin, profile, engine)
        {
            break;
        }
        let loaded = state.profiles.keys().any(|id| {
            regular_engine(&state, id).as_deref() == Some(engine.as_str())
                && app.engine_profile(id).is_some()
        });
        let ready = loaded && app.engine_bookmarks_read(engine);
        if !loaded || (settings.bookmarks && !ready) {
            loading.push((profile.clone(), engine.clone()));
        }
        let mut ready_settings = settings;
        ready_settings.bookmarks &= ready;
        if let Ok(view) = connection.refresh_profile(
            app,
            &origin,
            profile,
            engine,
            Some(scope),
            ready_settings,
            &BrowserDataCommand::Refresh,
        ) {
            match (view.history, view.bookmarks) {
                (Some(Status::AccountChanged), _) | (_, Some(Status::AccountChanged)) => {
                    return Outcome::Idle;
                }
                (a, b) if outage(a) || outage(b) => return Outcome::Offline,
                (Some(Status::More), _) | (_, Some(Status::More)) => pending = true,
                _ => {}
            }
        }
        visited += 1;
    }
    *offset = (*offset + visited) % profiles.len();
    if !loading.is_empty() {
        app.post(move |app| {
            if !app.orlo_auto_sync.in_foreground() || !eligible(app) {
                return;
            }
            for (profile, engine) in loading {
                if profile_still_matches(app, &origin, &profile, &engine) {
                    let _ = app.resolve_profile(&profile);
                }
            }
            app.load_engine_history();
            if settings.bookmarks {
                app.load_engine_bookmarks();
            }
        });
    }
    if pending {
        Outcome::More
    } else {
        Outcome::Idle
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use ardia_state::persistence::session::{LoadOptions, SessionData};
    use ardia_state::profiles::Profile;
    use ardia_theme::ProfileColor;

    #[test]
    fn data_store_identity_is_not_the_name_and_never_uses_incognito() {
        let mut state = BrowserState::from_session(SessionData::fresh(LoadOptions::default()), 1);
        let primary = ProfileId::default_profile();
        let other = ProfileId::new("other");
        let alias = ProfileId::new("alias");
        let mut alias_profile = Profile::new(alias.clone(), "Another name", ProfileColor::Plum, 0);
        alias_profile.data_id = Some(other.to_string());
        let profiles = Arc::make_mut(&mut state.profiles);
        profiles.insert(
            other.clone(),
            Arc::new(Profile::new(
                other.clone(),
                "Personal",
                ProfileColor::Plum,
                0,
            )),
        );
        profiles.insert(alias.clone(), Arc::new(alias_profile));
        assert_eq!(regular_engine(&state, &primary).as_deref(), Some(""));
        assert_eq!(regular_engine(&state, &other).as_deref(), Some("other"));
        assert_eq!(
            regular_engine(&state, &alias),
            regular_engine(&state, &other)
        );
        let private = ProfileId::incognito(&ardia_state::WindowId::new("private-window"), &other);
        Arc::make_mut(&mut state.profiles).insert(
            private.clone(),
            Arc::new(Profile::new(
                private.clone(),
                "Private",
                ProfileColor::Plum,
                0,
            )),
        );
        assert_eq!(regular_engine(&state, &private), None);
        let engines = normal_engines(&state);
        assert!(engines.contains_key(""));
        assert!(engines.contains_key("other"));
        assert!(!engines.values().any(ProfileId::is_incognito));
        assert_eq!(engines.len(), 2);
        assert_eq!(regular_engine(&state, &ProfileId::new("missing")), None);
    }
}
