use std::path::Path;

use orlo_sync_client::client::{Client, Status};
use zeroize::Zeroizing;

use crate::error::{CoreError, CoreResult, SyncCode};

/// Android reads Mac snapshots only. No path in this bridge publishes or opens a tab.
#[uniffi::export]
pub fn orlo_read_open_tabs(
    root: String,
    origin: String,
    account: String,
    token: String,
    epoch: u64,
    vault_key: Vec<u8>,
    profile: Option<String>,
    refresh: bool,
) -> CoreResult<String> {
    let invalid = || CoreError::Sync {
        code: SyncCode::Failed,
    };
    let token = Zeroizing::new(token);
    let vault_key = Zeroizing::new(vault_key);
    let key = vault_key.as_slice().try_into().map_err(|_| invalid())?;
    let client = Client::new(Path::new(&root), &origin, &account, &token, epoch, key)
        .map_err(|_| invalid())?;
    if !client
        .browser_data_settings()
        .map_err(|_| invalid())?
        .open_tabs
    {
        return Err(invalid());
    }
    let scope = crate::orlo_profiles::sync_scope(&client, profile.as_deref())?;
    let result = client
        .read_open_tabs(&scope, refresh)
        .map_err(|_| invalid())?;
    let remote_tabs = match result.status {
        Status::AccountChanged | Status::Rejected => Vec::new(),
        _ => result.projection.visible(),
    };
    serde_json::to_string(&serde_json::json!({
        "tabs_status": result.status,
        "remote_tabs": remote_tabs,
    }))
    .map_err(|_| invalid())
}
