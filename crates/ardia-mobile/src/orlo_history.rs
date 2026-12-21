use std::path::Path;
use std::sync::Mutex;

use orlo_sync_client::{
    client::{CategoryView, Client},
    history::{self, Projection, SourceVisit},
};
use serde::Deserialize;
use zeroize::Zeroizing;

use crate::error::{CoreError, CoreResult, SyncCode};

const MAX_COMMAND_BYTES: usize = 16 * 1024 * 1024;
static ACCESS: Mutex<()> = Mutex::new(());

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct MobileVisit {
    url: String,
    title: String,
    visited_at_ms: i64,
    space_id: Option<String>,
    private: bool,
}

#[derive(Deserialize)]
#[serde(tag = "action", rename_all = "snake_case", deny_unknown_fields)]
enum Command {
    Read,
    Refresh {
        now_ms: i64,
        visits: Vec<MobileVisit>,
    },
    Erase {
        url: Option<String>,
        from_ms: Option<i64>,
        through_ms: i64,
    },
}

#[uniffi::export]
pub fn orlo_sync_history(
    root: String,
    origin: String,
    account: String,
    token: String,
    epoch: u64,
    vault_key: Vec<u8>,
    profile: Option<String>,
    command: String,
) -> CoreResult<String> {
    let invalid = || CoreError::Sync {
        code: SyncCode::Failed,
    };
    let token = Zeroizing::new(token);
    let vault_key = Zeroizing::new(vault_key);
    let key = vault_key.as_slice().try_into().map_err(|_| invalid())?;
    if command.len() > MAX_COMMAND_BYTES {
        return Err(invalid());
    }
    let command = serde_json::from_str(&command).map_err(|_| invalid())?;
    let _guard = ACCESS.lock().map_err(|_| invalid())?;
    let client = Client::new(Path::new(&root), &origin, &account, &token, epoch, key)
        .map_err(|_| invalid())?;
    if !client
        .browser_data_settings()
        .map_err(|_| invalid())?
        .history
    {
        return Err(invalid());
    }
    let scope = crate::orlo_profiles::sync_scope(&client, profile.as_deref())?;
    let space = crate::orlo_profiles::native_space(profile.as_deref())?;
    let view: CategoryView<Projection> = match command {
        Command::Read => client.execute_category_batch(&scope, None, false),
        Command::Refresh { now_ms, visits } => {
            if visits.len() > history::CAPTURE_LIMIT {
                return Err(invalid());
            }
            history::refresh_scoped(
                &client,
                &scope,
                now_ms,
                visits
                    .iter()
                    .filter(|row| !row.private && row.space_id.as_deref() == Some(space.as_str()))
                    .map(|row| SourceVisit {
                        url: row.url.as_str(),
                        title: row.title.as_str(),
                        visited_at_ms: row.visited_at_ms,
                        private: row.private,
                    }),
            )
        }
        Command::Erase {
            url,
            from_ms,
            through_ms,
        } => {
            let operation = match url {
                Some(url) => history::erase_url(&url, from_ms, through_ms),
                None => history::clear(from_ms, through_ms),
            }
            .map_err(|_| invalid())?;
            history::queue_scoped(&client, &scope, operation)
        }
    }
    .map_err(|_| invalid())?;
    serde_json::to_string(&serde_json::json!({
        "rows": view.projection.visits().collect::<Vec<_>>(),
        "cursor": view.cursor,
        "pending": view.pending,
        "status": view.status,
    }))
    .map_err(|_| invalid())
}
