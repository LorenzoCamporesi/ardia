use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Kind {
    History,
    Bookmarks,
    OpenTabs,
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq, Deserialize, Serialize)]
#[serde(default, deny_unknown_fields)]
pub struct BrowserDataSettings {
    pub history: bool,
    pub bookmarks: bool,
    #[serde(skip_serializing_if = "is_false")]
    pub open_tabs: bool,
}

fn is_false(value: &bool) -> bool {
    !*value
}

impl BrowserDataSettings {
    pub fn enabled(self, kind: Kind) -> bool {
        match kind {
            Kind::History => self.history,
            Kind::Bookmarks => self.bookmarks,
            Kind::OpenTabs => self.open_tabs,
        }
    }

    pub(crate) fn set(&mut self, kind: Kind, enabled: bool) {
        match kind {
            Kind::History => self.history = enabled,
            Kind::Bookmarks => self.bookmarks = enabled,
            Kind::OpenTabs => self.open_tabs = enabled,
        }
    }
}

#[derive(Clone, Debug, Deserialize)]
#[serde(tag = "action", rename_all = "snake_case", deny_unknown_fields)]
pub enum BrowserDataCommand {
    Read,
    Set { kind: Kind, enabled: bool },
    Refresh,
    ForgetVisit { url: String, time: i64 },
}

#[derive(Clone, Debug, Default, Serialize)]
pub struct BrowserDataView {
    pub settings: BrowserDataSettings,
    pub history: Option<crate::client::Status>,
    pub bookmarks: Option<crate::client::Status>,
    pub tabs_status: Option<crate::client::Status>,
    pub remote_tabs: Vec<crate::open_tabs::DeviceSnapshot>,
    pub recent_history: Vec<crate::history::Visit>,
}
