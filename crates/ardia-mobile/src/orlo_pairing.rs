use std::sync::{Arc, Mutex};

use ardia_sync_core::orlo_pairing::{self as noise, Channel, Side};
use base64::{Engine as _, engine::general_purpose::URL_SAFE_NO_PAD};
use zeroize::Zeroizing;

use crate::{CoreError, CoreResult, SyncCode};

fn invalid() -> CoreError {
    CoreError::Sync {
        code: SyncCode::Refused,
    }
}

#[derive(uniffi::Object)]
pub struct OrloPhonePairing {
    state: Mutex<Phase>,
}

enum Phase {
    Hello(snow::HandshakeState, Vec<u8>),
    Compare(Channel),
    Sent(Channel),
    Finished,
}

#[derive(uniffi::Record)]
pub struct OrloVaultOffer {
    pub account_id: String,
    pub key_epoch: u64,
    pub vault_key: Vec<u8>,
}

#[uniffi::export]
impl OrloPhonePairing {
    #[uniffi::constructor]
    pub fn from_code(origin: String, id: String, qr_key: String) -> CoreResult<Arc<Self>> {
        let qr_key = Zeroizing::new(qr_key);
        let mut state =
            noise::handshake(Side::Phone, &origin, &id, &qr_key).map_err(|_| invalid())?;
        let hello = noise::hello(&mut state).map_err(|_| invalid())?;
        Ok(Arc::new(Self {
            state: Mutex::new(Phase::Hello(state, hello)),
        }))
    }

    pub fn first_frame(&self) -> CoreResult<Vec<u8>> {
        let state = self.state.lock().map_err(|_| invalid())?;
        match &*state {
            Phase::Hello(_, hello) => Ok(hello.clone()),
            _ => Err(invalid()),
        }
    }

    pub fn verify_desktop(&self, frame: Vec<u8>) -> CoreResult<String> {
        let mut phase = self.state.lock().map_err(|_| invalid())?;
        let Phase::Hello(mut state, _) = std::mem::replace(&mut *phase, Phase::Finished) else {
            return Err(invalid());
        };
        noise::accept_hello(&mut state, &frame).map_err(|_| invalid())?;
        let channel = Channel::from_handshake(state).map_err(|_| invalid())?;
        let code = channel.code();
        *phase = Phase::Compare(channel);
        Ok(code)
    }

    pub fn confirm_code(&self, claim_secret: String) -> CoreResult<Vec<u8>> {
        let secret = noise::identifier(&Zeroizing::new(claim_secret)).map_err(|_| invalid())?;
        let mut phase = self.state.lock().map_err(|_| invalid())?;
        let Phase::Compare(mut channel) = std::mem::replace(&mut *phase, Phase::Finished) else {
            return Err(invalid());
        };
        let frame = channel.seal(&*secret).map_err(|_| invalid())?;
        *phase = Phase::Sent(channel);
        Ok(frame)
    }

    pub fn read_vault(&self, frame: Vec<u8>) -> CoreResult<OrloVaultOffer> {
        let mut phase = self.state.lock().map_err(|_| invalid())?;
        let Phase::Sent(mut channel) = std::mem::replace(&mut *phase, Phase::Finished) else {
            return Err(invalid());
        };
        let bytes = channel.open(&frame, 72).map_err(|_| invalid())?;
        let epoch: [u8; 8] = bytes
            .get(32..40)
            .ok_or_else(invalid)?
            .try_into()
            .map_err(|_| invalid())?;
        let key_epoch = u64::from_be_bytes(epoch);
        if key_epoch == 0 || key_epoch > i64::MAX as u64 {
            return Err(invalid());
        }
        Ok(OrloVaultOffer {
            account_id: URL_SAFE_NO_PAD.encode(bytes.get(..32).ok_or_else(invalid)?),
            key_epoch,
            vault_key: bytes.get(40..).ok_or_else(invalid)?.to_vec(),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn phone_receives_the_vault_only_after_the_comparison_step() {
        let origin = "https://orlo.example".to_owned();
        let id = URL_SAFE_NO_PAD.encode([10; 32]);
        let key = URL_SAFE_NO_PAD.encode([20; 32]);
        let phone = OrloPhonePairing::from_code(origin.clone(), id.clone(), key.clone()).unwrap();
        let mut mac = noise::handshake(Side::Desktop, &origin, &id, &key).unwrap();
        noise::accept_hello(&mut mac, &phone.first_frame().unwrap()).unwrap();
        let code = phone
            .verify_desktop(noise::hello(&mut mac).unwrap())
            .unwrap();
        let mut mac = Channel::from_handshake(mac).unwrap();
        assert_eq!(code, mac.code());
        let approved = phone
            .confirm_code(URL_SAFE_NO_PAD.encode([30; 32]))
            .unwrap();
        assert_eq!(&*mac.open(&approved, 32).unwrap(), &[30; 32]);
        let mut offer = vec![40; 32];
        offer.extend_from_slice(&7_u64.to_be_bytes());
        offer.extend_from_slice(&[50; 32]);
        let encrypted = mac.seal(&offer).unwrap();
        let got = phone.read_vault(encrypted.clone()).unwrap();
        assert_eq!(got.account_id, URL_SAFE_NO_PAD.encode([40; 32]));
        assert_eq!(got.key_epoch, 7);
        assert_eq!(got.vault_key, vec![50; 32]);
        assert!(phone.read_vault(encrypted).is_err());
    }
}
