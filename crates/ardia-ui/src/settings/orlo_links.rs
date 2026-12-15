use futures::channel::oneshot;
use gpui::{AppContext, Context, Entity};

use super::{SettingsWindowView, TextInput};
use orlo_sync_client::{
    client::{Command, ResultView},
    links::SavedLink,
};

pub(super) struct LinksUi {
    pub(super) url: Entity<TextInput>,
    pub(super) title: Entity<TextInput>,
    pub(super) view: Option<ResultView>,
    pub(super) busy: bool,
    pub(super) error: Option<String>,
    editing: Option<String>,
    generation: u64,
}

impl LinksUi {
    pub(super) fn new(cx: &mut Context<SettingsWindowView>) -> Self {
        Self {
            url: cx.new(|cx| TextInput::new("https://example.com", cx).tab_to_next()),
            title: cx.new(|cx| TextInput::new("Link title", cx).tab_to_next()),
            view: None,
            busy: false,
            error: None,
            editing: None,
            generation: 0,
        }
    }

    pub(super) fn reset(&mut self, cx: &mut Context<SettingsWindowView>) {
        self.generation += 1;
        self.view = None;
        self.busy = false;
        self.error = None;
        self.clear_editor(cx);
    }

    fn clear_editor(&mut self, cx: &mut Context<SettingsWindowView>) {
        self.editing = None;
        self.url
            .update(cx, |input, cx| input.set_text(String::new(), false, cx));
        self.title
            .update(cx, |input, cx| input.set_text(String::new(), false, cx));
    }
}

impl SettingsWindowView {
    pub(super) fn orlo_link_command(&mut self, command: &str, cx: &mut Context<Self>) {
        if !cfg!(target_os = "macos")
            || !self.orlo_registered
            || self.orlo_sync_server_dirty
            || self.orlo_links.busy
        {
            return;
        }
        let links = &mut self.orlo_links;
        let action = match command {
            "orloLinksRead" => Command::Read,
            "orloLinksRefresh" => Command::Refresh,
            "orloLinksSave" => {
                let existing = links
                    .editing
                    .as_ref()
                    .and_then(|id| links.view.as_ref()?.rows.iter().find(|row| &row.id == id));
                Command::Save {
                    id: links.editing.clone(),
                    link: SavedLink {
                        url: links.url.read(cx).text().trim().to_owned(),
                        title: links.title.read(cx).text().trim().to_owned(),
                        tags: existing.map_or_else(Vec::new, |row| row.link.tags.clone()),
                        description: existing
                            .map_or_else(String::new, |row| row.link.description.clone()),
                    },
                }
            }
            "orloLinksClear" => {
                links.clear_editor(cx);
                cx.notify();
                return;
            }
            _ => {
                let Some((kind, id)) = command.split_once(':') else {
                    return;
                };
                let Some(row) = links
                    .view
                    .as_ref()
                    .and_then(|view| view.rows.iter().find(|row| row.id == id))
                else {
                    return;
                };
                match kind {
                    "orloLinksEdit" => {
                        links.editing = Some(row.id.clone());
                        links.url.update(cx, |input, cx| {
                            input.set_text(row.link.url.clone(), false, cx)
                        });
                        links.title.update(cx, |input, cx| {
                            input.set_text(row.link.title.clone(), false, cx)
                        });
                        cx.notify();
                        return;
                    }
                    "orloLinksOpen" => {
                        self.host.dispatch(ardia_state::Action::OpenWindow {
                            kind: ardia_state::windows::WindowKind::Main,
                            profile: None,
                            url: Some(row.link.url.clone()),
                            frame: None,
                        });
                        return;
                    }
                    "orloLinksRemove" => Command::Remove { id: row.id.clone() },
                    _ => return,
                }
            }
        };
        let clear = matches!(&action, Command::Save { .. } | Command::Remove { .. });
        links.busy = true;
        links.error = None;
        let generation = links.generation;
        let (reply, result) = oneshot::channel();
        self.host
            .orlo_links(self.orlo_registration_origin.clone(), action, reply);
        cx.spawn(async move |this, cx| {
            let result = result
                .await
                .unwrap_or_else(|_| Err("Volta could not open the saved link collection.".into()));
            let _ = this.update(cx, |view, cx| {
                let links = &mut view.orlo_links;
                if links.generation != generation {
                    return;
                }
                links.busy = false;
                match result {
                    Ok(value) => {
                        links.view = Some(value);
                        if clear {
                            links.clear_editor(cx);
                        }
                    }
                    Err(error) => links.error = Some(error),
                }
                cx.notify();
            });
        })
        .detach();
        cx.notify();
    }
}
