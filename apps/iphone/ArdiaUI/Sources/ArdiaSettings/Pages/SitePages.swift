#if os(iOS)
import ArdiaDesign
import SwiftUI

struct SiteSettingsRootPage: View {
  let services: any SettingsServices
  @Environment(\.settingsActions) private var actions
  @State private var revoking: SitePermissionRow?

  var body: some View {
    Form {
      Section(ArdiaL10n.text("Content Blocking")) {
        Toggle(ArdiaL10n.text("Block Ads"), isOn: services.binding(.blockingAds))
        Toggle(ArdiaL10n.text("Block Trackers"), isOn: services.binding(.blockingTrackers))
        Toggle(ArdiaL10n.text("Block Cookie Banners"), isOn: services.binding(.blockingCookieBanners))
        NavigationLink(value: SettingsPage.filterLists) {
          LabeledContent(SettingsPage.filterLists.title, value: services.filterLists.filter(\.isOn).count.formatted())
        }
        NavigationLink(value: SettingsPage.trustedSites) {
          LabeledContent(SettingsPage.trustedSites.title, value: SettingsCopy.trustedValue(services.trustedHosts))
        }
      }
      Section(ArdiaL10n.text("Browsing")) {
        Picker(ArdiaL10n.text("Night Shade"), selection: services.choiceBinding(.nightShade, as: NightShadeMode.self)) {
          ForEach(NightShadeMode.allCases) { Text($0.title).tag($0) }
        }
        .pickerStyle(.menu)
        .tint(.secondary)
        Picker(ArdiaL10n.text("Swipe to Navigate"), selection: services.choiceBinding(.swipeNavigation, as: SwipeNavigation.self)) {
          ForEach(SwipeNavigation.allCases) { Text($0.title).tag($0) }
        }
        .pickerStyle(.menu)
        .tint(.secondary)
        Toggle(ArdiaL10n.text("Collapse Bottom Bar"), isOn: services.binding(.collapseBottomBar))
      }
      if !services.sitePermissions.isEmpty {
        Section(ArdiaL10n.text("Permissions")) {
          ForEach(services.sitePermissions) { row in
            Button { revoking = row } label: {
              HStack(spacing: Spacing.small) {
                Image(systemName: "globe")
                  .frame(width: 22, height: 22)
                  .foregroundStyle(.secondary)
                  .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                  Text(row.host).foregroundStyle(.primary)
                  Text(SettingsCopy.permissionSummary(row.kinds)).font(.footnote).foregroundStyle(.secondary)
                }
              }
            }
            .tint(.primary)
            .foregroundStyle(.primary)
            .swipeActions {
              Button(ArdiaL10n.text("Revoke"), role: .destructive) { actions.run(.revoke(host: row.host, kind: nil)) }
            }
          }
        }
      }
    }
    .settingsChrome(SettingsPage.siteSettings.title)
    .confirmationDialog(revoking?.host ?? "", isPresented: Binding(get: { revoking != nil }, set: { if !$0 { revoking = nil } }), titleVisibility: .visible, presenting: revoking) { row in
      ForEach(row.kinds, id: \.self) { kind in
        Button(ArdiaL10n.interpolate("Revoke {0}", values: [String(describing: SettingsCopy.permissionSummary([kind]))]), role: .destructive) { actions.run(.revoke(host: row.host, kind: kind)) }
      }
      if row.kinds.count > 1 {
        Button(ArdiaL10n.text("Revoke All"), role: .destructive) { actions.run(.revoke(host: row.host, kind: nil)) }
      }
    } message: { row in
      Text(ArdiaL10n.interpolate("Allowed: {0}", values: [String(describing: SettingsCopy.permissionSummary(row.kinds))]))
    }
  }
}

struct FilterListsPage: View {
  let services: any SettingsServices
  @Environment(\.settingsActions) private var actions
  @State private var adding = false
  @State private var restoring = false

  private var groups: [String] {
    var seen: [String] = []
    for list in services.filterLists where !seen.contains(list.group) { seen.append(list.group) }
    return seen
  }

  var body: some View {
    Form {
      SettingsHeroView(title: SettingsPage.filterLists.title, subtitle: StatusLine(SettingsCopy.filterSummary(services.filterLists)), systemImage: "shield.lefthalf.filled", tint: SettingsTint.teal) { EmptyView() }
      Section {
        BusyButton(title: ArdiaL10n.text("Update Now"), busyTitle: ArdiaL10n.text("Updating Lists…"), isBusy: services.isBusy.contains(.updatingLists)) { actions.run(.updateLists) }
      } footer: {
        Text("Lists you add update when you tap Update Now.", bundle: ArdiaL10n.bundle)
      }
      ForEach(groups, id: \.self) { group in
        Section(group) {
          ForEach(services.filterLists.filter { $0.group == group }) { list in
            NavigationLink(value: SettingsPage.filterList(list.id)) {
              Toggle(isOn: Binding(get: { list.isOn }, set: { actions.run(.setList(id: list.id, on: $0)) })) {
                DescriptionLabel(title: list.title, detail: facts(list))
              }
            }
          }
        }
      }
      Section {
        Button(ArdiaL10n.text("Add a List…")) { adding = true }
        NavigationLink(value: SettingsPage.myFilters) {
          LabeledContent(ArdiaL10n.text("My Filters"), value: SettingsCopy.myFiltersValue(services.myFilters))
        }
        Button(ArdiaL10n.text("Restore Defaults…"), role: .destructive) { restoring = true }
      }
    }
    .settingsChrome(SettingsPage.filterLists.title, hero: true)
    .refreshable { _ = await actions.runAndWait(.updateLists) }
    .confirmationDialog(ArdiaL10n.text("Restore Default Filter Lists?"), isPresented: $restoring, titleVisibility: .visible) {
      Button(ArdiaL10n.text("Restore Defaults"), role: .destructive) { actions.run(.restoreDefaultLists) }
    } message: {
      Text(SettingsCopy.restoreListsMessage(customCount: services.filterLists.filter(\.isCustom).count))
    }
    .sheet(isPresented: $adding) { AddListSheet(services: services) }
  }

  private func facts(_ list: FilterListRow) -> String {
    switch list.status {
    case .updating: ArdiaL10n.text("Updating…")
    case .failed(let reason): reason
    case .ready: list.rules == 1 ? ArdiaL10n.text("1 rule") : ArdiaL10n.interpolate("{0} rules", values: [String(describing: list.rules.formatted())])
    }
  }
}

struct AddListSheet: View {
  let services: any SettingsServices
  @Environment(\.dismiss) private var dismiss
  @Environment(\.settingsActions) private var actions
  @Environment(\.haptics) private var haptics
  @State private var address = ""
  @State private var failure: String?
  @State private var isAdding = false
  @FocusState private var focused: Bool

  private var problem: String? { SettingsCopy.addListProblem(address) }
  private var canAdd: Bool { !address.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && problem == nil && !isAdding }

  var body: some View {
    NavigationStack {
      Form {
        Section {
          TextField(ArdiaL10n.text("List Address"), text: $address, prompt: Text(verbatim: "https://example.com/filters.txt"))
            .keyboardType(.URL)
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .submitLabel(.done)
            .focused($focused)
            .disabled(isAdding)
            .onSubmit(add)
            .onChange(of: address) { failure = nil }
        } footer: {
          footer
        }
      }
      .navigationTitle(ArdiaL10n.text("Add a List"))
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button(ArdiaL10n.text("Cancel")) { dismiss() }
            .disabled(isAdding)
        }
        ToolbarItem(placement: .confirmationAction) {
          if isAdding {
            ProgressView()
              .accessibilityLabel(ArdiaL10n.text("Adding List"))
          } else {
            Button(ArdiaL10n.text("Add"), action: add)
              .disabled(!canAdd)
          }
        }
      }
    }
    .presentationDetents([.medium, .large])
    .interactiveDismissDisabled(isAdding)
    .onAppear { focused = true }
  }

  @ViewBuilder
  private var footer: some View {
    if let failure {
      Text(failure).foregroundStyle(.red)
    } else if let problem {
      Text(problem)
    } else {
      Text("Adblock Plus or uBlock Origin format.", bundle: ArdiaL10n.bundle)
    }
  }

  private func add() {
    guard canAdd else { return }
    isAdding = true
    let trimmed = address.trimmingCharacters(in: .whitespacesAndNewlines)
    Task {
      let added = await actions.runAndWait(.addList(url: trimmed))
      isAdding = false
      if added {
        _ = haptics?.play(.success)
        dismiss()
      } else {
        _ = haptics?.play(.error)
        failure = services.listRefusal ?? FilterListRefusal.couldNotSave.message
      }
    }
  }
}

struct FilterListPage: View {
  let services: any SettingsServices
  let id: String
  @Environment(\.settingsActions) private var actions
  @State private var removing = false

  var body: some View {
    Group {
      if let list = services.filterLists.first(where: { $0.id == id }) {
        Form {
          Section {
            Toggle(ArdiaL10n.text("Use This List"), isOn: Binding(get: { list.isOn }, set: { actions.run(.setList(id: list.id, on: $0)) }))
          } footer: {
            if list.isDefault { Text("On by default in uBlock Origin.", bundle: ArdiaL10n.bundle) }
          }
          if case .failed(let reason) = list.status {
            Section {
              Label(reason, systemImage: "exclamationmark.triangle.fill")
              Button(ArdiaL10n.text("Try Again")) { actions.run(.updateLists) }
            }
          }
          Section {
            LabeledContent(ArdiaL10n.text("Last Updated"), value: list.lastUpdated ?? ArdiaL10n.text("Never"))
            LabeledContent(ArdiaL10n.text("Rules"), value: list.rules.formatted())
            if list.skipped > 0 { LabeledContent(ArdiaL10n.text("Skipped"), value: list.skipped.formatted()) }
          } footer: {
            if list.skipped > 0 { Text("Some rules need features Safari can’t run.", bundle: ArdiaL10n.bundle) }
          }
          Section(ArdiaL10n.text("Source")) {
            Text(list.source).font(.footnote).foregroundStyle(.secondary).textSelection(.enabled)
          }
          if list.isCustom {
            Section {
              Button(ArdiaL10n.text("Remove List…"), role: .destructive) { removing = true }
            }
          }
        }
        .settingsChrome(list.title)
        .confirmationDialog(ArdiaL10n.text("Remove This List?"), isPresented: $removing, titleVisibility: .visible) {
          Button(ArdiaL10n.text("Remove List"), role: .destructive) { actions.run(.removeList(id: list.id)) }
        }
      } else {
        ContentUnavailableView(ArdiaL10n.text("List Removed"), systemImage: "list.bullet")
      }
    }
  }
}

struct TrustedSitesPage: View {
  let services: any SettingsServices
  @Environment(\.settingsActions) private var actions

  var body: some View {
    Group {
      if services.trustedHosts.isEmpty {
        ContentUnavailableView(ArdiaL10n.text("No Trusted Sites"), systemImage: "checkmark.shield", description: Text("Turn off content blockers for a site from its page menu.", bundle: ArdiaL10n.bundle))
          .background(Color(.systemGroupedBackground))
      } else {
        Form {
          Section {
            ForEach(services.trustedHosts, id: \.self) { Text($0) }
              .onDelete { offsets in
                for index in offsets { actions.run(.untrust(host: services.trustedHosts[index])) }
              }
          }
        }
        .toolbar { EditButton() }
      }
    }
    .settingsChrome(SettingsPage.trustedSites.title)
  }
}

struct MyFiltersPage: View {
  let services: any SettingsServices
  @Environment(\.settingsActions) private var actions
  @State private var draft: String?

  var body: some View {
    let changed = draft != nil && draft != services.myFilters
    Form {
      Section {
        TextEditor(text: Binding(get: { draft ?? services.myFilters }, set: { draft = $0 }))
          .font(.system(.body, design: .monospaced))
          .frame(minHeight: 240)
          .textInputAutocapitalization(.never)
          .autocorrectionDisabled()
          .overlay(alignment: .topLeading) {
            if (draft ?? services.myFilters).isEmpty {
              Text(verbatim: "||ads.example.com^\nexample.com##.newsletter-popup")
                .font(.system(.body, design: .monospaced))
                .foregroundStyle(.tertiary)
                .padding(.top, 8)
                .padding(.leading, 5)
                .allowsHitTesting(false)
            }
          }
      }
      Section {
        Link(ArdiaL10n.text("Filter Syntax"), destination: URL(string: "https://github.com/gorhill/uBlock/wiki/Static-filter-syntax")!)
      }
    }
    .settingsChrome(SettingsPage.myFilters.title)
    .navigationBarBackButtonHidden(changed)
    .toolbar {
      if changed {
        ToolbarItem(placement: .cancellationAction) { Button(ArdiaL10n.text("Revert")) { draft = nil } }
        ToolbarItem(placement: .confirmationAction) {
          Button(ArdiaL10n.text("Apply")) {
            actions.run(.setMyFilters(draft ?? ""))
            draft = nil
          }
          .buttonStyle(.glassProminent)
        }
      }
    }
  }
}

struct ClearDataPage: View {
  let services: any SettingsServices
  @Binding var path: [SettingsPage]
  @Environment(\.settingsActions) private var actions
  @Environment(\.haptics) private var haptics
  @State private var range = ClearRange.today
  @State private var choice = ClearChoice()
  @State private var confirming = false

  var body: some View {
    let effective = choice.effective(for: range)
    Form {
      Section {
        Picker(ArdiaL10n.text("Time Range"), selection: $range) {
          ForEach(ClearRange.allCases) { Text($0.title).tag($0) }
        }
        .pickerStyle(.menu)
        .tint(.secondary)
      }
      Section {
        Toggle(ArdiaL10n.text("History"), isOn: $choice.history)
        Toggle(ArdiaL10n.text("Cache"), isOn: $choice.cache)
        Toggle(ArdiaL10n.text("Cookies and Site Data"), isOn: $choice.cookies)
        if range == .allTime { Toggle(ArdiaL10n.text("Archived Tabs"), isOn: $choice.archive) }
      } header: {
        Text("Clear", bundle: ArdiaL10n.bundle)
      } footer: {
        Text(ClearDataCopy.footer(choice, range: range, syncs: services.sync.isEnabled))
          .contentTransition(.opacity)
          .animation(Motion.fade, value: choice)
      }
      Section {
        BusyButton(title: ArdiaL10n.text("Clear Data…"), busyTitle: nil, isBusy: services.isBusy.contains(.clearing), role: .destructive) { confirming = true }
          .disabled(effective.isEmpty)
      }
    }
    .settingsChrome(SettingsPage.clearData.title)
    .confirmationDialog(ClearDataCopy.title(choice, range: range), isPresented: $confirming, titleVisibility: .visible) {
      Button(ArdiaL10n.text("Clear Data"), role: .destructive) {
        Task {
          if await actions.runAndWait(.clearData(effective, range)) {
            _ = haptics?.play(.success)
            if !path.isEmpty { path.removeLast() }
          }
        }
      }
    } message: {
      Text(ClearDataCopy.message(effective))
    }
  }
}
#endif
