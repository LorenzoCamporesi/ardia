use std::time::Duration;

use ardia_sync_core::orlo_pairing::{self as noise, Channel, Side};
use ardia_ui::host::OrloPairingEvent;
use base64::{
    Engine as _,
    engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD},
};
use futures::{
    channel::{mpsc, oneshot},
    future::{Either, select},
    pin_mut,
};
use serde::Deserialize;
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use zeroize::Zeroizing;

const NETWORK: &str = "Couldn't reach the Volta pairing server.";
const INVALID: &str = "The pairing code or encrypted reply was invalid.";
const TIMED_OUT: &str = "This code has expired. Start a new pairing.";

#[derive(Deserialize)]
struct Relay {
    id: String,
    desktop_token: String,
    phone_token: String,
}

struct Api {
    origin: String,
    http: reqwest::Client,
}

impl Api {
    async fn request(
        &self,
        path: &str,
        token: Option<&str>,
        body: Option<Value>,
        status: u16,
    ) -> Result<Value, String> {
        let url = format!("{}/api/v1{path}", self.origin);
        let mut req = match body {
            Some(data) => self
                .http
                .post(url)
                .header("Content-Type", "application/json")
                .body(data.to_string()),
            None if status == 201 => self.http.post(url),
            None => self.http.get(url),
        };
        if let Some(token) = token {
            req = req.bearer_auth(token);
        }
        let mut response = req
            .header("Accept", "application/json")
            .send()
            .await
            .map_err(|_| NETWORK)?;
        if response.status().as_u16() != status {
            return Err(
                "The Volta server declined pairing. Check your account and try again.".into(),
            );
        }
        if status == 204 {
            return Ok(Value::Null);
        }
        let mut bytes = Vec::new();
        while let Some(chunk) = response.chunk().await.map_err(|_| NETWORK)? {
            if chunk.len() > 14_000usize.saturating_sub(bytes.len()) {
                return Err(INVALID.into());
            }
            bytes.extend_from_slice(&chunk);
        }
        serde_json::from_slice(&bytes).map_err(|_| INVALID.into())
    }

    async fn frame(&self, path: &str, token: &str, sequence: u32) -> Result<Vec<u8>, String> {
        loop {
            let frame = self
                .request(
                    &format!("{path}?after={}", sequence - 1),
                    Some(token),
                    None,
                    200,
                )
                .await?;
            let frames = frame["frames"].as_array().ok_or(INVALID)?;
            if let Some(value) = frames
                .iter()
                .find(|value| value["sequence"].as_u64() == Some(u64::from(sequence)))
            {
                return STANDARD
                    .decode(value["body"].as_str().ok_or(INVALID)?)
                    .map_err(|_| INVALID.into());
            }
            tokio::time::sleep(Duration::from_secs(1)).await;
        }
    }

    async fn send(
        &self,
        path: &str,
        token: &str,
        sequence: u32,
        data: &[u8],
    ) -> Result<(), String> {
        self.request(
            path,
            Some(token),
            Some(json!({"sequence":sequence, "body":STANDARD.encode(data)})),
            204,
        )
        .await?;
        Ok(())
    }
}

fn random_key() -> Result<Zeroizing<String>, String> {
    let mut bytes = Zeroizing::new([0u8; 32]);
    rustls::crypto::ring::default_provider()
        .secure_random
        .fill(&mut *bytes)
        .map_err(|_| "Couldn't generate a secure pairing code.")?;
    Ok(Zeroizing::new(URL_SAFE_NO_PAD.encode(&*bytes)))
}

async fn connect(
    origin: String,
    events: &mpsc::UnboundedSender<OrloPairingEvent>,
    approval: oneshot::Receiver<()>,
) -> Result<(), String> {
    let (device, vault, account, epoch) = crate::orlo_registration::pairing_secrets(&origin)?;
    let http = reqwest::Client::builder()
        .use_rustls_tls()
        .https_only(true)
        .redirect_policy(reqwest::redirect::Policy::none())
        .connect_timeout(Duration::from_secs(6))
        .timeout(Duration::from_secs(10))
        .build()
        .map_err(|_| NETWORK)?;
    let api = Api { origin, http };
    let relay: Relay = serde_json::from_value(api.request("/pairings", None, None, 201).await?)
        .map_err(|_| INVALID)?;
    for token in [&relay.id, &relay.desktop_token, &relay.phone_token] {
        noise::identifier(token).map_err(|_| INVALID)?;
    }
    let key = random_key()?;
    let invite = Zeroizing::new(format!(
        "orlo-pair-v1.{}",
        URL_SAFE_NO_PAD.encode(
            json!({
                "origin": api.origin,
                "id": relay.id,
                "phone": relay.phone_token,
                "key": &*key,
            })
            .to_string()
        ),
    ));
    let qr = crate::sync_engine::recovery_kit::qr_png_text(&invite, 7.)
        .ok_or("Couldn't draw the pairing code.")?;
    events
        .unbounded_send(OrloPairingEvent::Code(qr))
        .map_err(|_| "Pairing cancelled.")?;
    let path = format!("/pairings/{}/frames", relay.id);
    let mut noise_state =
        noise::handshake(Side::Desktop, &api.origin, &relay.id, &key).map_err(|_| INVALID)?;
    let first = api.frame(&path, &relay.desktop_token, 1).await?;
    noise::accept_hello(&mut noise_state, &first).map_err(|_| INVALID)?;
    let hello = noise::hello(&mut noise_state).map_err(|_| INVALID)?;
    api.send(&path, &relay.desktop_token, 1, &hello).await?;
    let mut channel = Channel::from_handshake(noise_state).map_err(|_| INVALID)?;
    events
        .unbounded_send(OrloPairingEvent::Compare(channel.code()))
        .map_err(|_| "Pairing cancelled.")?;
    approval.await.map_err(|_| "Pairing cancelled.")?;
    let claim_frame = api.frame(&path, &relay.desktop_token, 2).await?;
    let claim = channel.open(&claim_frame, 32).map_err(|_| INVALID)?;
    let digest = URL_SAFE_NO_PAD.encode(Sha256::digest(&*claim));
    let out = api
        .request(
            &format!("/pairings/{}/approve", relay.id),
            Some(&device),
            Some(json!({"role_token":relay.desktop_token, "claim_digest":digest})),
            200,
        )
        .await?;
    if out["key_epoch"].as_u64() != Some(epoch) {
        return Err("The vault key changed. Update this device before pairing.".into());
    }
    let vault = noise::identifier(&vault).map_err(|_| INVALID)?;
    let account = noise::identifier(&account).map_err(|_| INVALID)?;
    let mut payload = Zeroizing::new(Vec::with_capacity(72));
    payload.extend_from_slice(&*account);
    payload.extend_from_slice(&epoch.to_be_bytes());
    payload.extend_from_slice(&*vault);
    let frame = channel.seal(&payload).map_err(|_| INVALID)?;
    api.send(&path, &relay.desktop_token, 2, &frame).await
}

pub(crate) fn run(
    origin: &str,
    events: mpsc::UnboundedSender<OrloPairingEvent>,
    approve: oneshot::Receiver<()>,
    cancelled: oneshot::Receiver<()>,
) {
    let result = if let Some(origin) = ardia_state::settings::normalize_orlo_sync_server(origin) {
        tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .map_err(|_| NETWORK.to_owned())
            .and_then(|runtime| {
                runtime.block_on(async {
                    let operation = tokio::time::timeout(
                        Duration::from_secs(300),
                        connect(origin, &events, approve),
                    );
                    pin_mut!(operation);
                    match select(operation, cancelled).await {
                        Either::Left((result, _)) => {
                            result.unwrap_or_else(|_| Err(TIMED_OUT.into()))
                        }
                        Either::Right(_) => Err("Pairing cancelled.".into()),
                    }
                })
            })
    } else {
        Err("Save the HTTPS server address first.".into())
    };
    let _ = events.unbounded_send(OrloPairingEvent::Finished(result));
}
