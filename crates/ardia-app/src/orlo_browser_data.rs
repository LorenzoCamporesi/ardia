use std::sync::Arc;

use ardia_state::ProfileId;
use orlo_sync_client::{
    bookmarks,
    browser_data::{BrowserDataCommand, BrowserDataView},
    client::{Client, Status},
    history,
};

use crate::coordinator::AppCoordinator;

pub(crate) fn execute(
    app: &Arc<AppCoordinator>,
    origin: &str,
    profile: &ProfileId,
    command: BrowserDataCommand,
) -> Result<BrowserDataView, String> {
    if !cfg!(target_os = "macos")
        || !crate::cli::is_orlo_bundle()
        || app.config.scratch
        || app.config.background
        || app.config.safe_mode
        || app.is_shutting_down()
        || profile != &ProfileId::default_profile()
        || profile.is_incognito()
    {
        return Err("Browser data sync is available only for the regular default profile.".into());
    }
    let snapshot = app.store().snapshot();
    let effective = snapshot
        .settings
        .orlo_sync_server
        .clone()
        .or_else(ardia_state::settings::default_orlo_sync_server);
    if snapshot.profile(profile.as_str()).is_none() || effective.as_deref() != Some(origin) {
        return Err("Save the server address first.".into());
    }
    let root = app
        .data_dir()
        .ok_or("Orlo could not open browser data sync.")?
        .join("orlo-saved-links");
    let (token, key, account, epoch) = crate::orlo_registration::pairing_secrets(origin)?;
    let client = Client::from_encoded_key(&root, origin, &account, &token, epoch, &key)
        .map_err(|error| error.to_string())?;
    let settings = match &command {
        BrowserDataCommand::Set { kind, enabled } => client.set_browser_data(*kind, *enabled),
        _ => client.browser_data_settings(),
    }
    .map_err(|error| error.to_string())?;

    let mut view = BrowserDataView {
        settings,
        ..Default::default()
    };
    if settings.history {
        let result = match &command {
            BrowserDataCommand::Refresh => crate::orlo_history::refresh(app, profile, true),
            BrowserDataCommand::ForgetVisit { url, time } => {
                let operation = history::erase_url(url, Some(*time), *time)
                    .map_err(|error| error.to_string())?;
                crate::orlo_history::queue_erase(app, profile, operation, true)?;
                client
                    .execute_category_batch::<history::Projection>(
                        history::PRIMARY_SCOPE,
                        None,
                        true,
                    )
                    .map_err(|error| error.to_string())
            }
            _ => client
                .execute_category_batch::<history::Projection>(history::PRIMARY_SCOPE, None, false)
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

    if matches!(command, BrowserDataCommand::Refresh) {
        if settings.bookmarks {
            let checkpoint = bookmarks::checkpoint_file(
                &root.join("bookmark-checkpoints"),
                origin,
                &account,
                epoch,
            );
            view.bookmarks = Some(
                crate::orlo_bookmarks::sync(app, &client, &checkpoint, profile)
                    .unwrap_or(Status::Rejected),
            );
        }
    }
    Ok(view)
}
