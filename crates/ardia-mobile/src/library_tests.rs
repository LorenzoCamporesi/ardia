use std::time::Duration;

use ardia_mobile_store::history::{HistoryChange, Transition, VisitInput};
use ardia_mobile_store::{OpenRequest, TabAction, TabOrigin, TabSpaces};

use super::*;
use crate::delivery_tests::{Rig, count_ops};
use crate::tests::{config, phone_browsing};

async fn next_matching(events: &EventStream, wanted: fn(&CoreEvent) -> bool) -> Option<CoreEvent> {
    while let Ok(Some(event)) =
        tokio::time::timeout(Duration::from_millis(500), events.next()).await
    {
        if wanted(&event) {
            return Some(event);
        }
    }
    None
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn spaces_take_their_names_from_sync_and_count_open_tabs() {
    let rig = Rig::new().await;
    let tabs = rig.core.tabs();
    assert_eq!(tabs.spaces(), Vec::new());
    let unnamed = tabs.spaces_revision();
    let events = rig.core.events();
    let (_session, profile) = rig.paired().await;
    assert_eq!(
        next_matching(&events, |e| matches!(e, CoreEvent::SpacesChanged)).await,
        Some(CoreEvent::SpacesChanged)
    );
    assert!(tabs.spaces_revision() > unnamed);
    tabs.set_spaces(TabSpaces {
        current: Some(profile.clone()),
        default_id: Some(profile.clone()),
        known: vec![profile.clone()],
    })
    .unwrap();
    tabs.apply(
        TabAction::Open {
            request: OpenRequest::new("https://counted.example/", TabOrigin::Typed),
        },
        1,
    )
    .unwrap();
    let spaces = tabs.spaces();
    let space = spaces.iter().find(|s| s.id == profile).unwrap();
    assert_ne!(space.name, "");
    assert!(space.is_current);
    assert!(space.is_default);
    assert_eq!(space.open_tabs, 1);
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn a_bookmark_added_on_the_phone_reaches_the_mac_once() {
    let rig = Rig::new().await;
    let (session, profile) = rig.paired().await;
    let added = rig
        .core
        .bookmarks()
        .add(
            "https://added.example/".to_owned(),
            "Added".to_owned(),
            None,
        )
        .await
        .unwrap();
    assert_ne!(added.item_id, "");
    assert_eq!(added.report.map(|r| r.delivered), Some(1));
    session.cycle(phone_browsing(), false, None).await.unwrap();
    let ops = rig.published(&profile);
    assert_eq!(count_ops(&ops, "bm:", "https://added.example/"), 1);
    let refused = rig
        .core
        .bookmarks()
        .add("javascript:alert(1)".to_owned(), "Bad".to_owned(), None)
        .await;
    assert!(refused.is_err());
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn adding_a_bookmark_needs_the_app_group() {
    let dir = tempfile::tempdir().unwrap();
    let core = Core::open(config(dir.path(), None)).await.unwrap();
    let result = core
        .bookmarks()
        .add("https://a.example/".to_owned(), "A".to_owned(), None)
        .await;
    assert!(matches!(result, Err(CoreError::InvalidInput { .. })));
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn library_lists_page_through_the_core_and_changes_arrive_as_events() {
    let dir = tempfile::tempdir().unwrap();
    let core = Core::open(config(dir.path(), None)).await.unwrap();
    let events = core.events();
    let history = core.history();
    let visit = history
        .record_visit(VisitInput {
            url: "https://day.example/".to_owned(),
            title: "Day".to_owned(),
            transition: Transition::Typed,
            space_id: None,
            visited_ms: 3 * 86_400_000,
            is_private: false,
        })
        .await
        .unwrap()
        .unwrap();
    assert_eq!(
        next_matching(&events, |e| matches!(e, CoreEvent::HistoryChanged { .. })).await,
        Some(CoreEvent::HistoryChanged {
            change: HistoryChange::Added {
                visit: visit.clone()
            }
        })
    );
    let days = history.days(None, String::new(), 50, 3600).await.unwrap();
    assert_eq!(days.days.len(), 1);
    assert_eq!(days.days[0].day_start_ms, 3 * 86_400_000 - 3_600_000);
    assert!(
        history
            .days(None, String::new(), 50, 19 * 3600)
            .await
            .is_err()
    );
    assert_eq!(history.delete_visits(vec![visit.id]).await.unwrap(), 1);

    let tabs = core.tabs();
    let opened = tabs
        .apply(
            TabAction::Open {
                request: OpenRequest::new("https://closed.example/", TabOrigin::Typed),
            },
            1,
        )
        .unwrap()
        .opened
        .unwrap();
    tabs.apply(
        TabAction::Close {
            id: opened.id.clone(),
        },
        2,
    )
    .unwrap();
    assert_eq!(tabs.recently_closed(5)[0].id, opened.id);
    let archived = tabs
        .archive_page(None, String::new(), None, 10)
        .await
        .unwrap();
    assert_eq!(archived.len(), 1);

    let downloads = core.downloads();
    assert_eq!(downloads.page(None, 10).await.unwrap(), Vec::new());
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn android_orlo_library_keeps_named_profiles_primary_legacy_and_incognito_separate() {
    let dir = tempfile::tempdir().unwrap();
    let core = Core::open(config(dir.path(), None)).await.unwrap();
    let work = "cbd0386d-d71d-4c99-8866-bc5323d665c6";
    let personal = "d1f9429f-e7cb-43ac-a17e-fac5216e15ab";
    let tabs = core.tabs();
    let history = core.history();
    let bookmarks = core.bookmarks();
    for (profile, url, private) in [
        (Some(work), "https://work.example/", false),
        (Some(personal), "https://personal.example/", false),
        (None, "https://main.example/", false),
        (None, "https://legacy.example/", false),
        (None, "https://incognito.example/", true),
    ] {
        let mut request = OpenRequest::new(url, TabOrigin::Typed);
        request.is_private = private;
        let tab = tabs
            .apply(TabAction::Open { request }, 1)
            .unwrap()
            .opened
            .unwrap();
        let commit = ardia_mobile_store::navigation::NavigationCommit {
            tab_id: tab.id,
            navigation_id: 1,
            url: url.into(),
            title: url.into(),
            favicon_url: None,
            transition: Transition::Typed,
            can_go_back: false,
            can_go_forward: false,
            committed_ms: 100,
        };
        if url.contains("legacy") {
            tabs.commit_navigation(commit).await.unwrap();
        } else {
            tabs.commit_orlo_navigation(commit, profile.map(str::to_owned))
                .await
                .unwrap();
        }
        if !url.contains("legacy") {
            assert_eq!(
                bookmarks
                    .add_orlo_bookmark(url.into(), url.into(), profile.map(str::to_owned), private)
                    .await
                    .is_ok(),
                !private
            );
        }
    }
    for (profile, expected) in [
        (Some(work), "work"),
        (Some(personal), "personal"),
        (None, "main"),
    ] {
        let rows = history
            .orlo_page(None, String::new(), 20, profile.map(str::to_owned), false)
            .await
            .unwrap();
        assert_eq!(rows.len(), 1);
        assert!(rows[0].url.contains(expected));
        let rows = bookmarks
            .search_orlo_profile("https".into(), profile.map(str::to_owned), 20)
            .await
            .unwrap();
        assert_eq!(rows.len(), 1);
        assert!(rows[0].url.as_deref().unwrap().contains(expected));
        if expected == "work" {
            assert!(
                !bookmarks
                    .remove_orlo_bookmark(rows[0].id.clone(), Some(personal.into()), false, false)
                    .await
                    .unwrap()
            );
            assert!(
                bookmarks
                    .remove_orlo_bookmark(rows[0].id.clone(), Some(work.into()), false, false)
                    .await
                    .unwrap()
            );
        }
    }
    let local = history
        .orlo_page(None, String::new(), 20, None, true)
        .await
        .unwrap();
    assert_eq!(local.len(), 2);
    assert!(local.iter().any(|visit| visit.url.contains("legacy")));
    assert!(
        !history
            .page(None, String::new(), 20, None)
            .await
            .unwrap()
            .iter()
            .any(|visit| visit.url.contains("incognito"))
    );
}
