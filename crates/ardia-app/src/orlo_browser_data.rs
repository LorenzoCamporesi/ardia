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
    let snapshot = app.store().snapshot();
    let engine =
        regular_engine(&snapshot, profile).ok_or("Only regular profiles can sync browser data.")?;
    let effective = snapshot
        .settings
        .orlo_sync_server
        .clone()
        .or_else(ardia_state::settings::default_orlo_sync_server);
    if effective.as_deref() != Some(origin) {
        return Err("Save the server address first.".into());
    }
    let root = app
        .data_dir()
        .ok_or("Orlo could not open browser data sync.")?
        .join("orlo-saved-links");
    let (token, key, account, epoch) = crate::orlo_registration::pairing_secrets(origin)?;
    let client = Client::from_encoded_key(&root, origin, &account, &token, epoch, &key)
        .map_err(|error| error.to_string())?;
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
    let scope = scope_for(&client, &engine)?;
    let settings = match &command {
        BrowserDataCommand::Set { kind, enabled } if scope.is_some() => {
            client.set_browser_data(*kind, *enabled)
        }
        _ => client.browser_data_settings(),
    }
    .map_err(|error| error.to_string())?;

    let mut view = BrowserDataView {
        settings,
        ..Default::default()
    };
    let Some(scope_value) = scope.as_deref() else {
        return Ok(OrloBrowserDataView { data: view, scope });
    };
    if settings.history {
        let result = match &command {
            BrowserDataCommand::Refresh => {
                crate::orlo_history::refresh(app, profile, &client, &engine, scope_value)
            }
            BrowserDataCommand::ForgetVisit { url, time } => {
                let operation = history::erase_url(url, Some(*time), *time)
                    .map_err(|error| error.to_string())?;
                crate::orlo_history::queue_erase(
                    app,
                    profile,
                    operation,
                    &client,
                    &engine,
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

    if matches!(command, BrowserDataCommand::Refresh) && settings.bookmarks {
        let checkpoint = bookmarks::scoped_checkpoint_file(
            &root.join("bookmark-checkpoints"),
            origin,
            &account,
            epoch,
            scope_value,
        );
        view.bookmarks = Some(
            crate::orlo_bookmarks::sync(app, &client, &checkpoint, profile, &engine, scope_value)
                .unwrap_or(Status::Rejected),
        );
    }
    Ok(OrloBrowserDataView { data: view, scope })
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
        assert_eq!(regular_engine(&state, &ProfileId::new("missing")), None);
    }
}
