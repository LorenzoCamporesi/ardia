use base64::{Engine as _, engine::general_purpose::URL_SAFE_NO_PAD};
use snow::{Builder, HandshakeState, TransportState};
use zeroize::Zeroizing;

const NOISE: &str = "Noise_NNpsk0_25519_ChaChaPoly_SHA256";
const HANDSHAKE_BYTES: usize = 48;
const TAG_BYTES: usize = 16;
const MAX_PAYLOAD: usize = 128;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct PairingError;

impl From<snow::Error> for PairingError {
    fn from(_: snow::Error) -> Self {
        Self
    }
}

pub enum Side {
    Phone,
    Desktop,
}

pub type Secret = Zeroizing<[u8; 32]>;

pub fn identifier(value: &str) -> Result<Secret, PairingError> {
    if value.len() != 43 {
        return Err(PairingError);
    }
    let bytes = Zeroizing::new(URL_SAFE_NO_PAD.decode(value).map_err(|_| PairingError)?);
    let mut secret = Zeroizing::new([0; 32]);
    if bytes.len() != secret.len() {
        return Err(PairingError);
    }
    secret.copy_from_slice(bytes.as_slice());
    Ok(secret)
}

pub fn handshake(side: Side, origin: &str, session: &str, qr_key: &str) -> Result<HandshakeState, PairingError> {
    if origin.len() > 512 || !origin.starts_with("https://") || origin.chars().any(char::is_control) {
        return Err(PairingError);
    }
    identifier(session)?;
    let secret = identifier(qr_key)?;
    let prologue = format!("orlo-pairing/v1\n{origin}\n{session}\nphone->desktop");
    let builder = Builder::new(NOISE.parse()?)
        .prologue(prologue.as_bytes())?
        .psk(0, &secret)?;
    match side {
        Side::Phone => Ok(builder.build_initiator()?),
        Side::Desktop => Ok(builder.build_responder()?),
    }
}

pub fn hello(state: &mut HandshakeState) -> Result<Vec<u8>, PairingError> {
    let mut frame = vec![0; HANDSHAKE_BYTES];
    if state.write_message(&[], &mut frame)? != HANDSHAKE_BYTES {
        return Err(PairingError);
    }
    Ok(frame)
}

pub fn accept_hello(state: &mut HandshakeState, frame: &[u8]) -> Result<(), PairingError> {
    if frame.len() != HANDSHAKE_BYTES || state.read_message(frame, &mut [])? != 0 {
        return Err(PairingError);
    }
    Ok(())
}

pub struct Channel {
    transport: TransportState,
    code: u32,
}

impl Channel {
    pub fn from_handshake(state: HandshakeState) -> Result<Self, PairingError> {
        let hash = state.get_handshake_hash();
        let code = u32::from_be_bytes(
            hash.get(..4)
                .and_then(|bytes| bytes.try_into().ok())
                .ok_or(PairingError)?,
        ) % 100_000_000;
        Ok(Self {
            transport: state.into_transport_mode()?,
            code,
        })
    }

    pub fn code(&self) -> String {
        format!("{:08}", self.code)
    }

    pub fn seal(&mut self, data: &[u8]) -> Result<Vec<u8>, PairingError> {
        if data.is_empty() || data.len() > MAX_PAYLOAD {
            return Err(PairingError);
        }
        let mut frame = vec![0; data.len() + TAG_BYTES];
        let size = self.transport.write_message(data, &mut frame)?;
        frame.truncate(size);
        Ok(frame)
    }

    pub fn open(&mut self, frame: &[u8], expected_size: usize) -> Result<Zeroizing<Vec<u8>>, PairingError> {
        if expected_size == 0 || expected_size > MAX_PAYLOAD || frame.len() != expected_size + TAG_BYTES {
            return Err(PairingError);
        }
        let mut data = Zeroizing::new(vec![0; expected_size]);
        if self.transport.read_message(frame, &mut data)? != expected_size {
            return Err(PairingError);
        }
        Ok(data)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn peers(origin: &str) -> (HandshakeState, HandshakeState) {
        let session = URL_SAFE_NO_PAD.encode([1; 32]);
        let key = URL_SAFE_NO_PAD.encode([2; 32]);
        (
            handshake(Side::Phone, origin, &session, &key).unwrap(),
            handshake(Side::Desktop, "https://orlo.example", &session, &key).unwrap(),
        )
    }

    #[test]
    fn both_sides_agree_and_an_accepted_frame_cannot_be_replayed() {
        let (mut phone, mut desktop) = peers("https://orlo.example");
        accept_hello(&mut desktop, &hello(&mut phone).unwrap()).unwrap();
        accept_hello(&mut phone, &hello(&mut desktop).unwrap()).unwrap();
        let mut phone = Channel::from_handshake(phone).unwrap();
        let mut desktop = Channel::from_handshake(desktop).unwrap();
        assert_eq!(phone.code(), desktop.code());
        let approved = phone.seal(&[3; 32]).unwrap();
        assert_eq!(&*desktop.open(&approved, 32).unwrap(), &[3; 32]);
        assert!(desktop.open(&approved, 32).is_err());
        let vault = desktop.seal(&[4; 72]).unwrap();
        assert_eq!(&*phone.open(&vault, 72).unwrap(), &[4; 72]);
    }

    #[test]
    fn a_frame_from_a_different_origin_or_qr_is_refused() {
        let (mut phone, mut desktop) = peers("https://another.example");
        assert!(accept_hello(&mut desktop, &hello(&mut phone).unwrap()).is_err());
        let id = URL_SAFE_NO_PAD.encode([1; 32]);
        let bad_key = URL_SAFE_NO_PAD.encode([8; 32]);
        let mut impostor = handshake(Side::Phone, "https://orlo.example", &id, &bad_key).unwrap();
        let (_, mut desktop) = peers("https://orlo.example");
        assert!(accept_hello(&mut desktop, &hello(&mut impostor).unwrap()).is_err());
    }
}
