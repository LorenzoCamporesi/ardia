use std::sync::Arc;

use futures::{
    StreamExt,
    channel::{mpsc, oneshot},
};
use gpui::{Context, Image, ImageFormat};

use super::SettingsWindowView;
use crate::host::OrloPairingEvent;

#[derive(Default)]
pub(crate) enum Stage {
    #[default]
    Idle,
    Starting,
    Code(Arc<Image>),
    Compare(String),
    Approving,
    Sent,
    Failed(String),
}

#[derive(Default)]
pub(crate) struct PairingUi {
    pub stage: Stage,
    generation: u64,
    approval: Option<oneshot::Sender<()>>,
    cancellation: Option<oneshot::Sender<()>>,
}

impl SettingsWindowView {
    pub(super) fn cancel_orlo_pairing(&mut self) {
        self.orlo_pairing.generation += 1;
        self.orlo_pairing.approval = None;
        self.orlo_pairing.cancellation = None;
        self.orlo_pairing.stage = Stage::Idle;
    }

    pub(super) fn start_orlo_pairing(&mut self, cx: &mut Context<Self>) {
        if !cfg!(target_os = "macos") || !self.orlo_registered || self.orlo_sync_server_dirty {
            return;
        }
        self.cancel_orlo_pairing();
        let generation = self.orlo_pairing.generation;
        let (events, mut updates) = mpsc::unbounded();
        let (approved, approve) = oneshot::channel();
        let (cancelled, cancel) = oneshot::channel();
        self.orlo_pairing.stage = Stage::Starting;
        self.orlo_pairing.approval = Some(approved);
        self.orlo_pairing.cancellation = Some(cancelled);
        self.host.orlo_pair_phone(
            self.orlo_registration_origin.clone(),
            events,
            approve,
            cancel,
        );
        cx.spawn(async move |this, cx| {
            while let Some(event) = updates.next().await {
                let finished = matches!(&event, OrloPairingEvent::Finished(_));
                let applied = this
                    .update(cx, |view, cx| {
                        let pairing = &mut view.orlo_pairing;
                        if pairing.generation != generation {
                            return false;
                        }
                        pairing.stage = match event {
                            OrloPairingEvent::Code(bytes) => {
                                Stage::Code(Arc::new(Image::from_bytes(ImageFormat::Png, bytes)))
                            }
                            OrloPairingEvent::Compare(code) => Stage::Compare(code),
                            OrloPairingEvent::Finished(result) => {
                                pairing.approval.take();
                                pairing.cancellation.take();
                                match result {
                                    Ok(()) => Stage::Sent,
                                    Err(problem) => Stage::Failed(problem),
                                }
                            }
                        };
                        cx.notify();
                        true
                    })
                    .unwrap_or(false);
                if finished || !applied {
                    return;
                }
            }
            let _ = this.update(cx, |view, cx| {
                if view.orlo_pairing.generation == generation {
                    view.cancel_orlo_pairing();
                    view.orlo_pairing.stage = Stage::Failed("Couldn't start pairing.".into());
                    cx.notify();
                }
            });
        })
        .detach();
        cx.notify();
    }

    pub(super) fn approve_orlo_pairing(&mut self, cx: &mut Context<Self>) {
        if matches!(self.orlo_pairing.stage, Stage::Compare(_))
            && let Some(approval) = self.orlo_pairing.approval.take()
        {
            self.orlo_pairing.stage = if approval.send(()).is_ok() {
                Stage::Approving
            } else {
                Stage::Failed("This pairing has expired.".into())
            };
            cx.notify();
        }
    }
}
