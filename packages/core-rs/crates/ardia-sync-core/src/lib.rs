#![forbid(unsafe_code)]

mod base32;
mod error;
pub mod foundation_base64;
mod keys;
mod lowercase_letters;
pub mod phrase;
pub mod vault;
pub mod wordlist;

pub use ardia_crypto::wipe;
pub use base32::{TAG_LENGTH, base32_encode, is_tag};
pub use error::{Error, PhraseError};
pub use keys::{
    LOCAL_SCOPE_TAG, MAGIC, NONCE_BYTES, PADDING, PASSWORD_PADDING, PASSWORD_VERSION, SALT, SyncKeys, SyncKeysWith,
    TAG_BYTES, new_file_id,
};

pub mod orlo_pairing;
