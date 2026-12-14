#if os(iOS)
import ArdiaDesign
import ArdiaShell
import SwiftUI

struct BookmarksList: View {
  let parent: String?
  let title: String?

  @Environment(AppModel.self) private var app
  @Environment(LibraryStore.self) private var store
  @State private var nodes: [BookmarkNode]?
  @State private var query = ""
  @State private var syncOn = true

  var body: some View {
    Group {
      if let nodes {
        if nodes.isEmpty {
          if !query.isEmpty {
            ContentUnavailableView.search(text: query)
          } else if parent != nil {
            ContentUnavailableView(ArdiaL10n.text("Empty Folder"), systemImage: "folder")
          } else if syncOn {
            ContentUnavailableView(ArdiaL10n.text("No Bookmarks"), systemImage: "book", description: Text("Bookmarks you save on your Mac show up here.", bundle: ArdiaL10n.bundle))
              .preference(key: LibraryEmptyKey.self, value: true)
          } else {
            ContentUnavailableView {
              Label(ArdiaL10n.text("No Bookmarks"), systemImage: "book")
            } description: {
              Text("Sync with your Mac to see its bookmarks here.", bundle: ArdiaL10n.bundle)
            } actions: {
              Button(ArdiaL10n.text("Set Up Sync")) { app.send(.present(.settings(page: "sync"))) }
                .buttonStyle(.glassProminent)
                .controlSize(.large)
            }
            .preference(key: LibraryEmptyKey.self, value: true)
          }
        } else {
          List {
            if parent == nil && query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
              let bar = nodes.filter(\.inBookmarksBar)
              let other = nodes.filter { !$0.inBookmarksBar }
              if !bar.isEmpty { Section(ArdiaL10n.text("Bookmarks Bar")) { rows(bar) } }
              if !other.isEmpty { Section(ArdiaL10n.text("Other Bookmarks")) { rows(other) } }
            } else {
              Section { rows(nodes) }
            }
          }
          .modifier(LibraryListStyle())
        }
      } else {
        Color.clear
      }
    }
    .navigationTitle(title ?? LibrarySection.bookmarks.title)
    .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search Bookmarks")
    .task {
      if case .off = await store.source.spaces().sync { syncOn = false }
    }
    .task(id: query) {
      let source = store.source
      let result: [BookmarkNode]
      if query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
        result = (try? await source.bookmarks(parent: parent)) ?? []
      } else {
        do { try await Task.sleep(for: .milliseconds(120)) } catch { return }
        result = (try? await source.searchBookmarks(query: query)) ?? []
      }
      guard !Task.isCancelled else { return }
      nodes = result
    }
  }

  private func rows(_ nodes: [BookmarkNode]) -> some View {
    ForEach(nodes) { node in
      if node.isFolder {
        NavigationLink(value: node) {
          LabeledContent {
            Text(node.childCount, format: .number)
          } label: {
            Label(node.displayTitle, systemImage: "folder")
          }
        }
      } else {
        BookmarkRow(bookmark: node) { if let url = node.url { store.open(url, app: app) } }
      }
    }
  }
}

struct BookmarkRow: View {
  let bookmark: BookmarkNode
  let onOpen: () -> Void

  var body: some View {
    Button(action: onOpen) {
      LinkRow(title: bookmark.displayTitle, url: bookmark.url) {
        Text(bookmark.host)
      }
    }
    .tint(.primary)
    .linkMenu(title: bookmark.displayTitle, url: bookmark.url ?? "", host: bookmark.host, open: onOpen)
  }
}
#endif
