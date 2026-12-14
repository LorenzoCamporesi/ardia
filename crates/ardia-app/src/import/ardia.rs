use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};

use ardia_state::DataDir;
use ardia_state::ids::ProfileId;
use ardia_state::persistence::session::{SessionData, read_import_session};
use ardia_ui::host_data::{ImportBrowser, ImportBrowserProfile, ImportPlan};

use super::{Places, Platform, chromium_has, inside_root};
use crate::import_readers::{ImportedTab, is_web_url};
use crate::import_run::ReadProfile;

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

fn tabs(session: &SessionData, profile: &ProfileId) -> Vec<ImportedTab> {
    if profile.is_incognito() {
        return Vec::new();
    }
    session
        .window_order
        .iter()
        .filter_map(|id| session.windows.get(id))
        .enumerate()
        .flat_map(|(window_index, window)| {
            window.tab_ids.iter().filter_map(move |id| {
                let tab = session.tabs.get(id)?;
                (&tab.profile_id == profile
                    && tab.window_id == window.id
                    && !tab.is_incognito()
                    && is_web_url(&tab.url))
                .then(|| ImportedTab {
                    url: tab.url.clone(),
                    title: tab.title.clone(),
                    pinned: tab.is_pinned(),
                    custom_title: tab.custom_title.clone(),
                    window_index,
                    active: window.active_tab_ids.get(profile) == Some(id),
                    ..ImportedTab::default()
                })
            })
        })
        .collect()
}

fn space_color(profile: &ardia_state::profiles::Profile) -> Option<ardia_theme::ProfileColor> {
    profile.theme.as_ref().map_or_else(
        || ardia_theme::ProfileColor::from_key(profile.color.key()),
        |theme| Some(ardia_theme::profile_theme::nearest_preset(theme.accent())),
    )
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
            if !tabs(session, id).is_empty() {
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
        let tabs = (wants("tabs") && !cancel.load(Ordering::Acquire)).then(|| {
            if !profile.id.is_empty()
                && let Some(session) = &source.session
            {
                return Ok(tabs(session, &ProfileId::new(&profile.id)));
            }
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
        let tabs = profile.tabs.unwrap().unwrap();
        assert_eq!(tabs.len(), 1);
        assert!(tabs[0].active);
        assert_eq!(tabs[0].url, "https://example.test/page?key=value#section");
        assert!(profile.passwords.is_none() && profile.cookies.is_none());
        assert_eq!(profile.space_color, Some(ardia_theme::ProfileColor::Green));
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
