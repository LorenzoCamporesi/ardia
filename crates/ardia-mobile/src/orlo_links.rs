use std::path::Path;

use crate::error::{CoreError, CoreResult, SyncCode};
use orlo_sync_client::client::Client;
use zeroize::Zeroizing;

#[uniffi::export]
pub fn orlo_sync_links(
    root: String,
    origin: String,
    account: String,
    token: String,
    epoch: u64,
    vault_key: Vec<u8>,
    command: String,
) -> CoreResult<String> {
    let invalid = || CoreError::Sync {
        code: SyncCode::Failed,
    };
    let token = Zeroizing::new(token);
    let vault_key = Zeroizing::new(vault_key);
    let key = vault_key.as_slice().try_into().map_err(|_| invalid())?;
    let command = serde_json::from_str(&command).map_err(|_| invalid())?;
    let client = Client::new(Path::new(&root), &origin, &account, &token, epoch, key)
        .map_err(|_| invalid())?;
    let view = client.execute(command).map_err(|_| invalid())?;
    serde_json::to_string(&view).map_err(|_| invalid())
}

#[uniffi::export]
pub fn orlo_browser_data_settings(
    root: String,
    origin: String,
    account: String,
    token: String,
    epoch: u64,
    vault_key: Vec<u8>,
    change: Option<String>,
) -> CoreResult<String> {
    use orlo_sync_client::browser_data::BrowserDataCommand;
    let invalid = || CoreError::Sync {
        code: SyncCode::Failed,
    };
    let token = Zeroizing::new(token);
    let vault_key = Zeroizing::new(vault_key);
    let map_key = vault_key.as_slice().try_into().map_err(|_| invalid())?;
    let client = Client::new(Path::new(&root), &origin, &account, &token, epoch, map_key)
        .map_err(|_| invalid())?;
    let settings = if let Some(change) = change {
        let BrowserDataCommand::Set { kind, enabled } =
            serde_json::from_str(&change).map_err(|_| invalid())?
        else {
            return Err(invalid());
        };
        client.set_browser_data(kind, enabled)
    } else {
        client.browser_data_settings()
    }
    .map_err(|_| invalid())?;
    serde_json::to_string(&settings).map_err(|_| invalid())
}
