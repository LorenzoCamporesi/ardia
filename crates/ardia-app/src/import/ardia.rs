use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};

use ardia_state::groups::{GroupColor, Groups, group_index};
use ardia_state::ids::ProfileId;
use ardia_state::model::TabPin;
use ardia_state::persistence::session::{SessionData, read_import_session};
use ardia_state::profiles::Profile;
use ardia_state::{DataDir, ProfilePatch};
use ardia_theme::profile_theme::{ThemeLook, ThemeMode};
use ardia_theme::{ProfileColor, ProfileTheme};
use ardia_ui::host_data::{ImportBrowser, ImportBrowserProfile, ImportPlan};

use super::{Places, Platform, chromium_has, inside_root};
use crate::import_readers::{ImportedTab, PinNode, SpaceSuggestion, is_web_url};
use crate::import_run::{IncomingTab, ReadProfile};

pub const SOURCE_ID: &str = "ardia";
pub const RELEASE_BUNDLE_ID: &str = "com.ardia.browser";
pub const SPACE_COLOR: &str = "profileColor";

struct Source {
    session: Option<SessionData>,
    profiles: Vec<ImportBrowserProfile>,
}

fn roots(places: &Places) -> Vec<PathBuf> {
    let home = &places.home;
    match places.platform {
        Platform::Mac => [RELEASE_BUNDLE_ID, "Ardia", "Ardia GPUI"]
            .map(|name| home.join("Library/Application Support").join(name))
            .to_vec(),
        Platform::Windows => vec![places.local_app_data().join("Ardia")],
        Platform::Linux => vec![
            home.join(".local/share/ardia-gpui"),
            home.join(".var/app/dev.ardia.Ardia/data/ardia-gpui"),
            home.join(".config/ardia"),
        ],
    }
}

fn profile_dir(root: &Path, engine: &str) -> Option<PathBuf> {
    if engine.contains(['/', '\\', ':', '\0']) {
        return None;
    }
    let mut names = vec![crate::reconcile::chromium_profile_folder(engine)];
    if engine.is_empty() {
        names.push("Ardia default".to_owned());
    } else {
        names.push(format!("Ardia {engine}"));
    }
    ["Chromium", "User Data", "."]
        .into_iter()
        .filter_map(|directory| inside_root(root, directory))
        .flat_map(|base| {
            names
                .iter()
                .filter_map(move |name| inside_root(&base, name))
        })
        .find(|path| path.is_dir())
}

#[derive(Default)]
pub(crate) struct Sidebar {
    pub space: SpaceSuggestion,
    pub tiles: Vec<IncomingTab>,
}

#[derive(Clone, Copy)]
struct Folder<'a> {
    parent: Option<&'a str>,
    title: &'a str,
    icon: Option<&'a str>,
    color: Option<GroupColor>,
}

enum Row<'a> {
    Folder(&'a str),
    Link(PinNode),
}

#[derive(Default)]
struct Tree<'a> {
    rows: HashMap<Option<&'a str>, Vec<Row<'a>>>,
    seen: HashSet<&'a str>,
}

impl<'a> Tree<'a> {
    fn insert(&mut self, folder: &'a str, folders: &HashMap<&'a str, Folder<'a>>, link: PinNode) {
        let mut path = vec![folder];
        while let Some(parent) = folders[path[path.len() - 1]].parent {
            if path.len() == 64 || path.contains(&parent) || !folders.contains_key(parent) {
                break;
            }
            path.push(parent);
        }
        let mut parent = None;
        for id in path.into_iter().rev() {
            if self.seen.insert(id) {
                self.rows.entry(parent).or_default().push(Row::Folder(id));
            }
            parent = Some(id);
        }
        self.rows.entry(parent).or_default().push(Row::Link(link));
    }

    fn take(
        &mut self,
        parent: Option<&'a str>,
        folders: &HashMap<&'a str, Folder<'a>>,
        depth: usize,
    ) -> Vec<PinNode> {
        if depth > 64 {
            return Vec::new();
        }
        self.rows
            .remove(&parent)
            .unwrap_or_default()
            .into_iter()
            .map(|row| match row {
                Row::Link(link) => link,
                Row::Folder(id) => {
                    let folder = folders[id];
                    PinNode {
                        title: folder.title.into(),
                        icon: folder.icon.map(str::to_owned),
                        color: folder.color.map(|color| color.key().to_owned()),
                        children: self.take(Some(id), folders, depth + 1),
                        ..PinNode::default()
                    }
                }
            })
            .collect()
    }
}

fn leaf(url: &str, title: &str, custom_title: Option<&str>) -> PinNode {
    PinNode {
        title: custom_title.unwrap_or(title).into(),
        page_title: custom_title.map(|_| title.to_owned()),
        url: Some(url.to_owned()),
        ..PinNode::default()
    }
}

fn saved_url<'a>(url: &'a str, home: Option<&'a str>) -> Option<&'a str> {
    home.filter(|u| is_web_url(u))
        .or_else(|| is_web_url(url).then_some(url))
}

fn sidebar(session: &SessionData, profile: &ProfileId) -> Sidebar {
    let mut result = Sidebar::default();
    let mut tile_ids = HashMap::new();
    let mut tile = |url: String, title: String, custom_title: Option<String>, pin: &TabPin| {
        let mut pin = pin.clone();
        if let TabPin::Tile {
            folder: Some(folder),
        } = &mut pin
        {
            folder.id = tile_ids
                .entry(folder.id.clone())
                .or_insert_with(|| uuid::Uuid::new_v4().to_string())
                .clone();
        }
        result.tiles.push(IncomingTab {
            url,
            title,
            custom_title,
            pin: Some(pin),
            split_id: None,
        });
    };
    let groups: Groups = session
        .groups
        .iter()
        .filter(|(_, group)| &group.profile_id == profile)
        .map(|(id, group)| (id.clone(), std::sync::Arc::new(group.clone())))
        .collect();
    let index = group_index(&groups);
    let mut live_pins = Tree::default();
    let mut open_groups = Tree::default();
    let folders: HashMap<_, _> = groups
        .values()
        .map(|group| {
            (
                group.id.as_str(),
                Folder {
                    parent: group.parent_id.as_ref().and_then(|id| {
                        groups
                            .get(id)
                            .filter(|parent| parent.window_id == group.window_id)
                            .map(|p| p.id.as_str())
                    }),
                    title: &group.name,
                    icon: group.icon.as_deref(),
                    color: group.color,
                },
            )
        })
        .collect();

    for (window_index, window) in session
        .window_order
        .iter()
        .filter_map(|id| session.windows.get(id))
        .enumerate()
    {
        for id in &window.tab_ids {
            let Some(tab) = session.tabs.get(id).filter(|tab| {
                &tab.profile_id == profile && tab.window_id == window.id && !tab.is_incognito()
            }) else {
                continue;
            };
            let pinned = tab.is_pinned() || index.pinned.contains(id);
            let Some(url) = saved_url(
                &tab.url,
                pinned.then_some(tab.pinned_url.as_deref()).flatten(),
            ) else {
                continue;
            };
            if let Some(group) = index
                .innermost
                .get(id)
                .and_then(|group| groups.get(group))
                .filter(|group| group.window_id == window.id)
            {
                let tree = if pinned {
                    &mut live_pins
                } else {
                    &mut open_groups
                };
                tree.insert(
                    group.id.as_str(),
                    &folders,
                    leaf(url, &tab.title, tab.custom_title.as_deref()),
                );
            } else if let Some(pin @ TabPin::Tile { .. }) = &tab.pin {
                tile(
                    url.to_owned(),
                    tab.title.clone(),
                    tab.custom_title.clone(),
                    pin,
                );
            } else if pinned {
                live_pins.rows.entry(None).or_default().push(Row::Link(leaf(
                    url,
                    &tab.title,
                    tab.custom_title.as_deref(),
                )));
            } else {
                result.space.tabs.push(ImportedTab {
                    url: url.into(),
                    title: tab.title.clone(),
                    custom_title: tab.custom_title.clone(),
                    window_index,
                    active: window.active_tab_ids.get(profile) == Some(id),
                    ..ImportedTab::default()
                });
            }
        }
    }
    result.space.pinned = live_pins.take(None, &folders, 0);
    result.space.open_groups = open_groups.take(None, &folders, 0);

    if let Some(parked) = session.parked_pins.get(profile) {
        let folders: HashMap<_, _> = parked
            .groups
            .iter()
            .map(|group| {
                (
                    group.id.as_str(),
                    Folder {
                        parent: group.parent_id.as_deref(),
                        title: &group.name,
                        icon: group.icon.as_deref(),
                        color: group.color,
                    },
                )
            })
            .collect();
        let mut saved = Tree::default();
        for row in &parked.tabs {
            let tab = &row.snapshot;
            if &tab.profile_id != profile || tab.profile_id.is_incognito() {
                continue;
            }
            let Some(url) = saved_url(&tab.url, tab.pinned_url.as_deref()) else {
                continue;
            };
            if let Some(group) = row
                .group_id
                .as_deref()
                .filter(|id| folders.contains_key(id))
            {
                saved.insert(
                    group,
                    &folders,
                    leaf(url, &tab.title, tab.custom_title.as_deref()),
                );
            } else if let Some(pin @ TabPin::Tile { .. }) = &tab.pin {
                tile(
                    url.to_owned(),
                    tab.title.clone(),
                    tab.custom_title.clone(),
                    pin,
                );
            } else {
                saved.rows.entry(None).or_default().push(Row::Link(leaf(
                    url,
                    &tab.title,
                    tab.custom_title.as_deref(),
                )));
            }
        }
        result.space.pinned.extend(saved.take(None, &folders, 0));
    }
    result
}

fn has_tabs(session: &SessionData, profile: &ProfileId) -> bool {
    session.tabs.values().any(|tab| {
        &tab.profile_id == profile
            && !tab.is_incognito()
            && saved_url(&tab.url, tab.pinned_url.as_deref()).is_some()
    }) || session.parked_pins.get(profile).is_some_and(|parked| {
        parked.tabs.iter().any(|row| {
            let tab = &row.snapshot;
            &tab.profile_id == profile && saved_url(&tab.url, tab.pinned_url.as_deref()).is_some()
        })
    })
}

#[derive(Clone, Debug, PartialEq)]
pub struct SpaceColor {
    preset: ProfileColor,
    background: Option<Arc<ProfileTheme>>,
}

impl SpaceColor {
    pub fn preset(preset: ProfileColor) -> Self {
        Self {
            preset,
            background: None,
        }
    }

    pub(crate) fn from_theme(theme: &ProfileTheme) -> Self {
        let color_only = |look: &ThemeLook| ThemeLook {
            stops: look
                .stops
                .iter()
                .map(|stop| {
                    let mut stop = *stop;
                    stop.color.a = 1.0;
                    stop
                })
                .collect(),
            angle: look.angle,
            // Imported colors represent the Space's own background, not the
            // colors or text of whatever happens to be behind this window.
            translucency: 0.0,
            intensity: 0.6,
            grain: 0.0,
            texture: Default::default(),
        };
        Self {
            preset: ardia_theme::profile_theme::nearest_preset(theme.accent()),
            background: Some(Arc::new(ProfileTheme {
                look: color_only(&theme.look),
                dark: theme.dark.as_ref().map(color_only),
                mode: ThemeMode::Auto,
            })),
        }
    }

    pub fn patch_for(&self, profile: &Profile) -> Result<Option<ProfilePatch>, &'static str> {
        let same_preset = profile.color.key() == self.preset.key();
        let wanted = self.background.as_deref();
        let current = profile.theme.as_deref();
        let saved = profile
            .preset_themes
            .as_ref()
            .and_then(|presets| presets.get(self.preset.key()))
            .map(Arc::as_ref);

        // A recolor can switch presets, but it must not replace a theme the
        // destination already saved under that preset.
        if saved.is_some_and(|theme| Some(theme) != wanted)
            || (same_preset && current.is_some_and(|theme| Some(theme) != wanted))
        {
            return Err(
                "The destination already has a custom theme for this color. Its theme was kept.",
            );
        }
        if same_preset && current == wanted {
            return Ok(None);
        }
        Ok(Some(ProfilePatch {
            color: Some(self.preset),
            theme: self.background.clone().map(Some),
            ..ProfilePatch::default()
        }))
    }
}

fn space_color(profile: &Profile) -> Option<SpaceColor> {
    match profile.theme.as_deref() {
        Some(theme) => Some(SpaceColor::from_theme(theme)),
        None => ProfileColor::from_key(profile.color.key()).map(SpaceColor::preset),
    }
}

fn data_kinds(path: &Path) -> Vec<String> {
    ["bookmarks", "history"]
        .into_iter()
        .filter(|kind| chromium_has(path, kind))
        .map(str::to_owned)
        .collect()
}

fn scan_root(root: &Path) -> Option<Source> {
    if !root.is_dir() {
        return None;
    }
    let session = inside_root(root, "session.json")
        .and_then(|_| read_import_session(&DataDir::new(root)).ok().flatten());
    let mut profiles = Vec::new();
    if let Some(session) = &session {
        let ordered = session.profile_order.iter().chain(
            session
                .profiles
                .keys()
                .filter(|id| !session.profile_order.contains(id)),
        );
        for id in ordered.filter(|id| !id.is_incognito()) {
            let Some(profile) = session.profiles.get(id) else {
                continue;
            };
            let path = profile_dir(root, &profile.engine_profile());
            let mut kinds = path.as_deref().map(data_kinds).unwrap_or_default();
            if has_tabs(session, id) {
                kinds.push("tabs".into());
            }
            if space_color(profile).is_some() {
                kinds.push(SPACE_COLOR.into());
            }
            if !kinds.is_empty() {
                profiles.push(ImportBrowserProfile {
                    id: id.as_str().into(),
                    name: profile.name.clone(),
                    path: path
                        .map(|path| path.to_string_lossy().into_owned())
                        .unwrap_or_default(),
                    is_default: id == &ProfileId::default_profile(),
                    kinds,
                    ..ImportBrowserProfile::default()
                });
            }
        }
    }
    if profiles.is_empty()
        && let Some(path) = profile_dir(root, "")
    {
        let mut kinds = data_kinds(&path);
        if chromium_has(&path, "tabs")
            && !crate::import_readers::chromium_sessions::needs_key(&path)
        {
            kinds.push("tabs".into());
        }
        if !kinds.is_empty() {
            profiles.push(ImportBrowserProfile {
                name: "Default".into(),
                path: path.to_string_lossy().into_owned(),
                is_default: true,
                kinds,
                ..ImportBrowserProfile::default()
            });
        }
    }
    (!profiles.is_empty()).then_some(Source { session, profiles })
}

fn source(places: &Places) -> Option<Source> {
    roots(places).into_iter().find_map(|root| scan_root(&root))
}

pub fn detect(places: &Places) -> Option<ImportBrowser> {
    let Source { profiles, .. } = source(places)?;
    let kinds = ["bookmarks", "history", "tabs", SPACE_COLOR]
        .into_iter()
        .filter(|kind| profiles.iter().any(|p| p.kinds.iter().any(|k| k == kind)))
        .map(str::to_owned)
        .collect();
    Some(ImportBrowser {
        id: SOURCE_ID.into(),
        name: "Ardia".into(),
        profiles,
        kinds,
        ..ImportBrowser::default()
    })
}

pub fn read(
    plan: &ImportPlan,
    home: Option<&Path>,
    cancel: &AtomicBool,
) -> Result<Vec<ReadProfile>, String> {
    let home = home.ok_or("No home folder to look in for Ardia")?;
    read_from(plan, &Places::current(home), cancel)
}

fn read_from(
    plan: &ImportPlan,
    places: &Places,
    cancel: &AtomicBool,
) -> Result<Vec<ReadProfile>, String> {
    let source = source(places).ok_or("No readable Ardia profile found")?;
    let mut out = Vec::new();
    for selected in &plan.profiles {
        if cancel.load(Ordering::Acquire) {
            break;
        }
        let profile = source
            .profiles
            .iter()
            .find(|p| p.id == selected.id && p.path == selected.path)
            .ok_or("Ardia profiles changed. Reopen Import Data and choose the profile again.")?;
        let wants = |kind: &str| {
            plan.kinds.iter().any(|k| k == kind) && profile.kinds.iter().any(|k| k == kind)
        };
        let path = Path::new(&profile.path);
        let bookmarks = wants("bookmarks").then(|| {
            ardia_state::import::import_chromium_profile(path).map_err(|error| error.to_string())
        });
        let history = (wants("history") && !cancel.load(Ordering::Acquire))
            .then(|| crate::import_readers::chromium_history::read_cancellable(path, cancel));
        let want_tabs = wants("tabs") && !cancel.load(Ordering::Acquire);
        let ardia_sidebar = source
            .session
            .as_ref()
            .filter(|_| want_tabs && !profile.id.is_empty())
            .map(|session| sidebar(session, &ProfileId::new(&profile.id)));
        let tabs = (want_tabs && ardia_sidebar.is_none()).then(|| {
            crate::import_readers::chromium_sessions::load(path, None).map(|session| session.tabs)
        });
        let color = wants(SPACE_COLOR)
            .then(|| {
                source
                    .session
                    .as_ref()?
                    .profiles
                    .get(&ProfileId::new(&profile.id))
            })
            .flatten()
            .and_then(|profile| space_color(profile));
        out.push(ReadProfile {
            space_color: color,
            name: profile.name.clone(),
            default_profile: profile.is_default,
            bookmarks,
            history,
            tabs,
            ardia_sidebar,
            ..ReadProfile::default()
        });
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn ardia_color_only_import_preserves_opaque_sidebar_gradient_and_no_other_data() {
        let home = tempfile::tempdir().unwrap();
        let places = Places::on(Platform::Mac, home.path());
        let root = &roots(&places)[0];
        std::fs::create_dir_all(root).unwrap();
        let fixture = json!({
            "version": ardia_state::persistence::migrations::WRITTEN_SESSION_VERSION,
            "profiles": { "default": {
                "id": "default", "name": "Cyan gradient", "color": "blue",
                "theme": {
                    "stops": [
                        {"color":{"r":0.32,"g":0.86,"b":0.84,"a":0.7},"x":0.09,"y":0.1},
                        {"color":{"r":0.81,"g":0.68,"b":0.55,"a":0.9},"x":0.9,"y":0.92}
                    ],
                    "angle": 117,
                    "intensity": 0.8,
                    "translucency": 0.9,
                    "grain": 0.75,
                    "texture": "denim",
                    "mode": "dark",
                    "dark": {
                        "stops": [
                            {"color":{"r":0.2,"g":0.3,"b":0.4,"a":1},"x":0.4,"y":0.5}
                        ],
                        "angle": 50
                    }
                }
            }},
            "profileOrder": ["default"],
            "windows": [{
                "id": "main", "profileId": "default",
                "tabIds": ["t1"], "activeTabIds": { "default": "t1" }
            }],
            "windowOrder": ["main"],
            "tabs": [{"id":"t1","windowId":"main","profileId":"default",
                "url":"https://example.test/keep-out"}]
        })
        .to_string();
        std::fs::write(root.join("session.json"), &fixture).unwrap();

        let browser = detect(&places).unwrap();
        assert_eq!(browser.kinds, ["tabs", SPACE_COLOR]);
        let plan = ImportPlan {
            profiles: browser.profiles,
            kinds: vec![SPACE_COLOR.into()],
            ..ImportPlan::default()
        };
        let row = read_from(&plan, &places, &AtomicBool::new(false))
            .unwrap()
            .remove(0);
        assert!(row.tabs.is_none() && row.ardia_sidebar.is_none());
        assert!(row.bookmarks.is_none() && row.history.is_none());
        assert_eq!(
            std::fs::read_to_string(root.join("session.json")).unwrap(),
            fixture
        );
        let imported = row.space_color.unwrap();
        let theme = imported.background.as_ref().unwrap();
        assert_eq!(theme.look.stops.len(), 2);
        let first = theme.look.stops[0];
        assert_eq!(
            (first.color.r, first.color.g, first.color.b),
            (0.32, 0.86, 0.84)
        );
        assert_eq!((first.x, first.y), (0.09, 0.1));
        assert_eq!(theme.look.stops[1].color.a, 1.0);
        assert_eq!(theme.look.angle, Some(117.0));
        assert_eq!(theme.look.layer_alpha(), 1.0);
        assert_eq!(theme.look.grain, 0.0);
        assert_eq!(theme.look.texture, Default::default());
        assert_eq!(theme.mode, ThemeMode::Auto);
        let alternate = theme.dark.as_ref().expect("dark palette");
        assert_eq!(alternate.angle, Some(50.0));
        assert_eq!(alternate.layer_alpha(), 1.0);

        use ardia_theme::{LookSource, RgbaColor, Theme};
        let native = Theme::for_profile(imported.preset, Some(theme), false, LookSource::App, true)
            .treatment();
        assert_eq!(native.custom.as_ref().unwrap().opacity, 1.0);
        let top = native.composite(0.0, 0.0, RgbaColor::BLACK);
        let bottom = native.composite(1.0, 1.0, RgbaColor::BLACK);
        assert_ne!(
            top.to_u8(),
            bottom.to_u8(),
            "the section remains a gradient"
        );
        for (x, y) in [(0.0, 0.0), (0.5, 0.5), (1.0, 1.0)] {
            assert_eq!(
                native.composite(x, y, RgbaColor::BLACK).to_u8(),
                native.composite(x, y, RgbaColor::WHITE).to_u8()
            );
        }
    }

    #[test]
    fn imports_selected_ardia_data_without_copying_the_profile() {
        let home = tempfile::tempdir().unwrap();
        let places = Places::on(Platform::Mac, home.path());
        let root = &roots(&places)[0];
        let engine = root.join("Chromium/Default");
        std::fs::create_dir_all(&engine).unwrap();
        std::fs::write(engine.join("Bookmarks"), br#"{"roots":{"bookmark_bar":{"name":"Bookmarks Bar","type":"folder","children":[{"name":"Sample","type":"url","url":"https://example.test/bookmark"}]}}}"#).unwrap();
        let fixture = json!({
            "version": ardia_state::persistence::migrations::WRITTEN_SESSION_VERSION,
            "profiles": { "default": { "id": "default", "name": "Personal", "color": "green" } },
            "profileOrder": ["default"],
            "windows": [{
                "id": "main", "profileId": "default",
                "tabIds": ["visible", "private", "internal"],
                "activeTabIds": { "default": "visible" }
            }],
            "windowOrder": ["main"],
            "tabs": [
                {"id": "visible", "windowId": "main", "profileId": "default",
                    "url": "https://example.test/page?key=value#section", "title": "Sample"},
                {"id": "private", "windowId": "main", "profileId": "incognito:main@default",
                    "url": "https://example.test/private"},
                {"id": "internal", "windowId": "main", "profileId": "default",
                    "url": "file:///local"}
            ]
        })
        .to_string();
        std::fs::write(root.join("session.json"), &fixture).unwrap();
        std::fs::write(engine.join("Login Data"), "not copied").unwrap();
        let browser = detect(&places).unwrap();
        assert_eq!(browser.kinds, ["bookmarks", "tabs", SPACE_COLOR]);
        assert_eq!(browser.profiles[0].name, "Personal");
        assert!(!browser.needs_keychain);
        let mut plan = ImportPlan {
            profiles: browser.profiles,
            kinds: ["bookmarks", "tabs", "passwords", "cookies", SPACE_COLOR]
                .map(str::to_owned)
                .to_vec(),
            ..ImportPlan::default()
        };
        let mut read = read_from(&plan, &places, &AtomicBool::new(false)).unwrap();
        let profile = read.pop().unwrap();
        assert_eq!(profile.bookmarks.unwrap().unwrap().link_count(), 1);
        let tabs = profile.ardia_sidebar.unwrap().space.tabs;
        assert_eq!(tabs.len(), 1);
        assert!(tabs[0].active);
        assert_eq!(tabs[0].url, "https://example.test/page?key=value#section");
        assert!(profile.passwords.is_none() && profile.cookies.is_none());
        assert_eq!(
            profile.space_color,
            Some(SpaceColor::preset(ProfileColor::Green))
        );
        plan.kinds.retain(|kind| kind != SPACE_COLOR);
        let unchecked = read_from(&plan, &places, &AtomicBool::new(false)).unwrap();
        assert_eq!(unchecked[0].space_color, None);
        assert_eq!(
            std::fs::read_to_string(root.join("session.json")).unwrap(),
            fixture
        );
        plan.profiles[0].path = home.path().to_string_lossy().into_owned();
        assert!(read_from(&plan, &places, &AtomicBool::new(false)).is_err());
    }

    #[test]
    fn stable_session_import_keeps_nested_folders_pin_homes_tiles_and_parked_profiles() {
        let home = tempfile::tempdir().unwrap();
        let places = Places::on(Platform::Mac, home.path());
        let root = &roots(&places)[0];
        std::fs::create_dir_all(root).unwrap();
        let fixture = json!({
            "version": 11,
            "profiles": {
                "default": {"id": "default", "name": "Personal"},
                "work": {"id": "work", "name": "Work"}
            },
            "profileOrder": ["default", "work"],
            "windows": [{"id": "main", "profileId": "default", "tabIds": ["nested", "open", "tile1", "tile2", "private"], "activeTabIds": {"default":"open"}}],
            "windowOrder": ["main"],
            "groups": [
                {"id": "saved", "windowId": "main", "profileId": "default", "tabIds": ["nested", "private"], "name": "Research", "pinned": true, "color": "blue"},
                {"id": "sub", "parentId": "saved", "windowId": "main", "profileId": "default", "tabIds": ["nested"], "name": "Sources", "pinned": true},
                {"id": "open-group", "windowId": "main", "profileId": "default", "tabIds": ["open"], "name": "Reading"}
            ],
            "tabs": [
                {"id": "nested", "windowId": "main", "profileId": "default", "url": "https://example.test/temporary", "pinnedUrl": "https://example.test/saved", "title": "Original", "customTitle": "Renamed"},
                {"id": "open", "windowId": "main", "profileId": "default", "url": "https://example.test/open"},
                {"id": "tile1", "windowId": "main", "profileId": "default", "url": "https://example.test/one", "pin": {"as":"tile","folder":{"id":"tiles","name":"Favorites"}}},
                {"id": "tile2", "windowId": "main", "profileId": "default", "url": "https://example.test/two", "pin": {"as":"tile","folder":{"id":"tiles","name":"Favorites"}}},
                {"id": "private", "windowId": "main", "profileId": "incognito:main@default", "url": "https://example.test/private"}
            ],
            "parkedPins": {"work": {
                "groups": [{"id":"parked","name":"Offline folder"}],
                "tabs": [{"id":"parked-tab","groupId":"parked","profileId":"work","url":"https://example.test/parked"}]
            }}
        }).to_string();
        std::fs::write(root.join("session.json"), &fixture).unwrap();
        let browser = detect(&places).unwrap();
        assert_eq!(browser.profiles.len(), 2);
        assert!(
            browser
                .profiles
                .iter()
                .all(|p| p.kinds.iter().any(|k| k == "tabs"))
        );
        let plan = ImportPlan {
            profiles: browser.profiles,
            kinds: vec!["tabs".into()],
            ..ImportPlan::default()
        };
        let read = read_from(&plan, &places, &AtomicBool::new(false)).unwrap();
        let personal = read[0].ardia_sidebar.as_ref().unwrap();
        let work = read[1].ardia_sidebar.as_ref().unwrap();
        assert_eq!(personal.space.pinned.len(), 1);
        let root_folder = &personal.space.pinned[0];
        assert_eq!(root_folder.title, "Research");
        assert_eq!(root_folder.color.as_deref(), Some("blue"));
        let nested = &root_folder.children[0];
        assert_eq!(nested.title, "Sources");
        assert_eq!(nested.children.len(), 1);
        assert_eq!(nested.children[0].title, "Renamed");
        assert_eq!(
            nested.children[0].url.as_deref(),
            Some("https://example.test/saved")
        );
        assert_eq!(personal.space.open_groups[0].title, "Reading");
        assert_eq!(personal.space.open_groups[0].link_count(), 1);
        assert!(personal.space.tabs.is_empty());
        assert_eq!(personal.tiles.len(), 2);
        let first = personal.tiles[0].pin.as_ref().unwrap().folder().unwrap();
        let second = personal.tiles[1].pin.as_ref().unwrap().folder().unwrap();
        assert_eq!(first, second);
        assert_ne!(first.id, "tiles");
        assert_eq!(first.name, "Favorites");
        assert_eq!(work.space.pinned[0].title, "Offline folder");
        assert_eq!(
            work.space.pinned[0].children[0].url.as_deref(),
            Some("https://example.test/parked")
        );
        assert_eq!(
            std::fs::read_to_string(root.join("session.json")).unwrap(),
            fixture
        );
    }

    #[test]
    fn finds_legacy_ardia_chromium_bookmarks_without_a_session() {
        let home = tempfile::tempdir().unwrap();
        let places = Places::on(Platform::Windows, home.path());
        let engine = roots(&places)[0].join("User Data/Ardia default");
        std::fs::create_dir_all(&engine).unwrap();
        std::fs::write(engine.join("Bookmarks"), "{}").unwrap();
        let browser = detect(&places).unwrap();
        assert_eq!(browser.profiles[0].path, engine.to_str().unwrap());
        assert_eq!(browser.kinds, ["bookmarks"]);
    }
}
