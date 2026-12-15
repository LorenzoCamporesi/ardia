use std::path::Path;

use orlo_sync_client::{client::Client, history::PRIMARY_SCOPE};
use serde::Deserialize;
use zeroize::Zeroizing;

use crate::error::{CoreError, CoreResult, SyncCode};

fn invalid() -> CoreError {
    CoreError::Sync {
        code: SyncCode::Failed,
    }
}

// Legacy NULL rows predate section attribution and are never uploaded via this namespace.
pub(crate) fn native_space(profile: Option<&str>) -> CoreResult<String> {
    match profile {
        None => Ok("orlo-section:default".into()),
        Some(id)
            if id.len() == 36
                && id.bytes().enumerate().all(|(i, b)| {
                    if matches!(i, 8 | 13 | 18 | 23) {
                        b == b'-'
                    } else {
                        b.is_ascii_digit() || (b'a'..=b'f').contains(&b)
                    }
                }) =>
        {
            Ok(format!("orlo-section:{id}"))
        }
        Some(_) => Err(invalid()),
    }
}

pub(crate) fn sync_scope(client: &Client, profile: Option<&str>) -> CoreResult<String> {
    match profile {
        None => Ok(PRIMARY_SCOPE.into()),
        Some(id) => client
            .profile_scope(&native_space(Some(id))?)
            .map_err(|_| invalid())?
            .ok_or_else(invalid),
    }
}

#[derive(Deserialize)]
#[serde(tag = "action", rename_all = "snake_case", deny_unknown_fields)]
enum Command {
    Read,
    Create,
    Bind { code: String },
}

#[uniffi::export]
pub fn orlo_profile_link(
    root: String,
    origin: String,
    account: String,
    token: String,
    epoch: u64,
    vault_key: Vec<u8>,
    profile: String,
    command: String,
) -> CoreResult<String> {
    if command.len() > 256 {
        return Err(invalid());
    }
    let id = native_space(Some(&profile))?;
    let token = Zeroizing::new(token);
    let vault_key = Zeroizing::new(vault_key);
    let key = vault_key.as_slice().try_into().map_err(|_| invalid())?;
    let client = Client::new(Path::new(&root), &origin, &account, &token, epoch, key)
        .map_err(|_| invalid())?;
    let code = match serde_json::from_str(&command).map_err(|_| invalid())? {
        Command::Read => client.profile_scope(&id),
        Command::Create => client.create_profile_scope(&id).map(Some),
        Command::Bind { code } => client.bind_profile(&id, &code).map(|()| Some(code)),
    }
    .map_err(|_| invalid())?;
    serde_json::to_string(&code).map_err(|_| invalid())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn only_a_regular_profile_identifier_can_address_a_native_section() {
        let uuid = "4bc131d9-517b-4bdb-a8f2-853425813e46";
        assert_eq!(native_space(None).unwrap(), "orlo-section:default");
        assert_eq!(
            native_space(Some(uuid)).unwrap(),
            format!("orlo-section:{uuid}")
        );
        for invalid in ["", "primary", "Incognito", "default", "Work"] {
            assert!(native_space(Some(invalid)).is_err());
        }
    }
}
