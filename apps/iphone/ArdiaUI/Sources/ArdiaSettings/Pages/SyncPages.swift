#if os(iOS)
import ArdiaDesign
import SwiftUI

struct SyncPage: View {
  let services: any SettingsServices
  @Environment(\.settingsActions) private var actions
  @Environment(\.haptics) private var haptics
  @State private var confirmingStop = false
  @State private var name: String?
  @State private var nameTask: Task<Void, Never>?

  private var sync: SyncSummary { services.sync }
  private var off: Bool { !sync.isEnabled && sync.attention == .none }

  var body: some View {
    Form {
      SettingsHeroView(title: SettingsPage.sync.title, subtitle: SettingsCopy.syncHero(sync), systemImage: "macbook.and.iphone", tint: SettingsTint.blue) {
        if off {
          NavigationLink(value: SettingsPage.syncConnect) {
            Text("Connect to Your Mac", bundle: ArdiaL10n.bundle)
              .font(.body.weight(.semibold))
              .frame(maxWidth: .infinity, minHeight: 34)
          }
          .buttonStyle(.borderedProminent)
          .controlSize(.large)
          .padding(.top, Spacing.tight)
        }
      }
      if sync.passwordsLeftOnPhone {
        Section {
          Button(ArdiaL10n.text("Remove Passwords"), role: .destructive) { actions.run(.removePasswordsFromPhone) }
        } header: {
          Text("Passwords Are Still on This iPhone", bundle: ArdiaL10n.bundle)
        } footer: {
          Text("Ardia couldn’t remove your Mac’s passwords from this iPhone. Try again to remove them.", bundle: ArdiaL10n.bundle)
        }
      }
      if off { whatYouGet }
      switch sync.attention {
      case .folder:
        Section {
          Button(ArdiaL10n.text("Choose Folder…")) { actions.run(.chooseFolder) }
        } footer: {
          Text("Choose the Ardia Sync folder again.", bundle: ArdiaL10n.bundle)
        }
      case .phrase:
        Section {
          NavigationLink(SettingsCopy.enterRecoveryPhrase, value: SettingsPage.syncConnect)
        }
      case .reset:
        Section {
          NavigationLink(ArdiaL10n.text("Connect Again"), value: SettingsPage.syncConnect)
        } footer: {
          Text("Your tabs stay on this iPhone.", bundle: ArdiaL10n.bundle)
        }
      case .none, .stalled:
        EmptyView()
      }
      if sync.isEnabled && sync.attention != .reset { connected }
    }
    .settingsChrome(SettingsPage.sync.title, hero: true)
    .refreshable { if sync.isEnabled { await syncNow() } }
    .onDisappear { saveName() }
  }

  private var whatYouGet: some View {
    Section {
      feature("macbook", ArdiaL10n.text("Your Mac’s Tabs"))
      feature("pin.fill", ArdiaL10n.text("Pinned Tabs and Spaces"))
      feature("paperplane.fill", ArdiaL10n.text("Send Tabs Both Ways"))
      feature("clock.arrow.circlepath", ArdiaL10n.text("History and Bookmarks"))
    } header: {
      Text("What You Get", bundle: ArdiaL10n.bundle)
    } footer: {
      Text("End-to-end encrypted, in your own iCloud Drive.", bundle: ArdiaL10n.bundle)
    }
  }

  private func feature(_ systemImage: String, _ title: String) -> some View {
    HStack(alignment: .firstTextBaseline, spacing: 12) {
      Image(systemName: systemImage)
        .font(.body.weight(.semibold))
        .foregroundStyle(.blue)
        .frame(width: 28)
        .accessibilityHidden(true)
      Text(title)
    }
    .padding(.vertical, 2)
    .accessibilityElement(children: .combine)
  }

  @ViewBuilder
  private var connected: some View {
    Section {
      BusyButton(title: ArdiaL10n.text("Sync Now"), busyTitle: ArdiaL10n.text("Syncing…"), isBusy: services.isBusy.contains(.syncing)) {
        Task { await syncNow() }
      }
    }
    if !sync.devices.isEmpty {
      Section(ArdiaL10n.text("Devices")) {
        ForEach(sync.devices) { device in
          LabeledContent {
            if let seen = device.lastSeen { Text(seen) }
          } label: {
            Label {
              Text(device.name)
            } icon: {
              Image(systemName: device.systemImage).foregroundStyle(.secondary)
            }
          }
        }
      }
    }
    Section {
      TextField(ArdiaL10n.text("Name"), text: Binding(get: { name ?? sync.deviceName }, set: { typed in
        name = typed
        nameTask?.cancel()
        nameTask = Task {
          try? await Task.sleep(for: .milliseconds(600))
          guard !Task.isCancelled else { return }
          saveName()
        }
      }))
      .textInputAutocapitalization(.words)
      .submitLabel(.done)
      .onSubmit(saveName)
    } header: {
      Text("This iPhone’s Name", bundle: ArdiaL10n.bundle)
    } footer: {
      Text("Shown on your Mac.", bundle: ArdiaL10n.bundle)
    }
    Section {
      LabeledContent(ArdiaL10n.text("Folder"), value: sync.folderName ?? ArdiaL10n.text("Ardia Sync"))
      Button(ArdiaL10n.text("Change Folder…")) { actions.run(.chooseFolder) }
    } header: {
      Text("Sync Folder", bundle: ArdiaL10n.bundle)
    } footer: {
      Text("Encrypted so only your devices can read it.", bundle: ArdiaL10n.bundle)
    }
    Section {
      BusyButton(title: ArdiaL10n.text("Stop Syncing…"), busyTitle: nil, isBusy: services.isBusy.contains(.stopping), role: .destructive) { confirmingStop = true }
        .confirmationDialog(ArdiaL10n.text("Stop Syncing This Device?"), isPresented: $confirmingStop, titleVisibility: .visible) {
          Button(ArdiaL10n.text("Stop Syncing"), role: .destructive) { actions.run(.stopSyncing) }
        } message: {
          Text("To sync again, you’ll need your Mac’s code or your recovery phrase.", bundle: ArdiaL10n.bundle)
        }
    } footer: {
      Text("This iPhone stops syncing. Its tabs stay here.", bundle: ArdiaL10n.bundle)
    }
  }

  private func syncNow() async {
    let ok = await actions.runAndWait(.syncNow)
    _ = haptics?.play(ok ? .success : .error)
  }

  private func saveName() {
    nameTask?.cancel()
    guard let typed = name?.trimmingCharacters(in: .whitespacesAndNewlines), !typed.isEmpty, typed != sync.deviceName else { return }
    name = nil
    actions.run(.setDeviceName(typed))
  }
}

struct SyncConnectPage: View {
  let services: any SettingsServices
  @Binding var path: [SettingsPage]
  @Environment(\.settingsActions) private var actions
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize
  @State private var scanning = SettingsDemo.argument("ArdiaSettingsScanner") != nil
  @State private var width: CGFloat = 0

  private var progress: ConnectProgress { services.connect }

  var body: some View {
    Form {
      SettingsHeroView(title: SettingsPage.syncConnect.title, subtitle: nil, systemImage: "macbook.and.iphone", tint: SettingsTint.blue) { EmptyView() }
      Section {
        SetupStep(number: 1, title: ArdiaL10n.text("Show the Code on Your Mac"), detail: SettingsCopy.macHint, progress: progress.phraseAdded ? .done : .current) {
          if progress.phraseAdded {
            HStack {
              Label(ArdiaL10n.text("Recovery Phrase Added"), systemImage: "checkmark.circle.fill")
                .foregroundStyle(.green)
                .font(.subheadline.weight(.medium))
              Spacer()
              Button(ArdiaL10n.text("Change")) { path.append(.syncWords) }
                .buttonStyle(.borderless)
            }
          } else {
            let stacked = width - 102 < 380 * Typography.fontScale(for: dynamicTypeSize)
            let layout = stacked ? AnyLayout(VStackLayout(spacing: Spacing.tight)) : AnyLayout(HStackLayout(spacing: Spacing.tight))
            layout {
              Button { scanning = true } label: {
                HStack(spacing: 6) {
                  Image(systemName: "qrcode.viewfinder")
                  Text("Scan Code", bundle: ArdiaL10n.bundle)
                }
                .frame(maxWidth: .infinity)
              }
              .buttonStyle(.borderedProminent)
              Button { path.append(.syncWords) } label: {
                HStack(spacing: 6) {
                  Image(systemName: "character.cursor.ibeam")
                  Text(SettingsCopy.enterRecoveryPhrase)
                }
                .frame(maxWidth: .infinity)
              }
              .buttonStyle(.bordered)
            }
          }
        }
        SetupStep(number: 2, title: ArdiaL10n.text("Choose the Ardia Sync Folder"), detail: progress.folderProblem ?? ArdiaL10n.text("In iCloud Drive, the folder your Mac made."), progress: progress.phraseAdded ? .current : .upcoming) {
          if progress.phraseAdded {
            BusyButton(title: ArdiaL10n.text("Choose Folder…"), busyTitle: ArdiaL10n.text("Connecting…"), isBusy: progress.isConnecting) { actions.run(.chooseFolder) }
              .buttonStyle(.borderedProminent)
          }
        }
      } footer: {
        Text("Your recovery phrase stays in this iPhone’s Keychain.", bundle: ArdiaL10n.bundle)
      }
    }
    .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
    .settingsChrome(SettingsPage.syncConnect.title, hero: true)
    .interactiveDismissDisabled(progress.isConnecting)
    .navigationBarBackButtonHidden(progress.isConnecting)
    .fullScreenCover(isPresented: $scanning) {
      ScannerCover(state: services.scanner, enterPhrase: {
        scanning = false
        path.append(.syncWords)
      }, onCode: { code in
        Task {
          if await actions.runAndWait(.scannedCode(code)) { scanning = false }
        }
      })
    }
  }
}

struct PhrasePage: View {
  let services: any SettingsServices
  @Binding var path: [SettingsPage]
  @Environment(\.settingsActions) private var actions
  @State private var text = ""

  var body: some View {
    let status = services.checkPhrase(text)
    let footer = SettingsCopy.phraseFooter(status)
    Form {
      Section {
        TextField(ArdiaL10n.text("Enter your 24-word recovery phrase"), text: $text, axis: .vertical)
          .lineLimit(5...10)
          .font(.system(.body, design: .monospaced))
          .keyboardType(.asciiCapable)
          .textInputAutocapitalization(.never)
          .autocorrectionDisabled()
          .privacySensitive()
      } header: {
        HStack {
          Text("Recovery Phrase", bundle: ArdiaL10n.bundle)
          Spacer()
          Text(SettingsCopy.phraseCounter(status))
            .monospacedDigit()
            .foregroundStyle(status.wordCount > status.expectedWords ? AnyShapeStyle(.red) : AnyShapeStyle(.secondary))
        }
      } footer: {
        Text(footer.text)
          .foregroundStyle(footer.isWarning ? AnyShapeStyle(.red) : status.isValid ? AnyShapeStyle(.green) : AnyShapeStyle(.secondary))
          .contentTransition(.opacity)
      }
      if text.isEmpty {
        Section {
          PasteButton(payloadType: String.self) { strings in
            if let first = strings.first { text = String(first.prefix(1024)) }
          }
        }
      }
    }
    .sensoryFeedback(.success, trigger: status.isValid) { _, valid in valid }
    .settingsChrome(SettingsPage.syncWords.title)
    .toolbar {
      ToolbarItem(placement: .confirmationAction) {
        Button(ArdiaL10n.text("Use Phrase")) {
          actions.run(.usePhrase(text))
          text = ""
          if !path.isEmpty { path.removeLast() }
        }
        .disabled(!status.isValid)
      }
    }
  }
}

struct ScannerCover: View {
  let reported: ScannerState
  let enterPhrase: () -> Void
  let onCode: (String) -> Void
  @Environment(\.dismiss) private var dismiss

  init(state: ScannerState, enterPhrase: @escaping () -> Void, onCode: @escaping (String) -> Void = { _ in }) {
    reported = state
    self.enterPhrase = enterPhrase
    self.onCode = onCode
  }

  private var state: ScannerState { PhraseScanner.state(reported: reported) }

  var body: some View {
    ZStack {
      Color.black.ignoresSafeArea()
      if state == .scanning || state == .rejected, PhraseScanner.isAvailable {
        PhraseScanner(onCode: onCode).ignoresSafeArea()
      }
      switch state {
      case .scanning, .rejected:
        VStack(spacing: Spacing.page) {
          VStack(spacing: Spacing.tight) {
            Text("Scan the Code on Your Mac", bundle: ArdiaL10n.bundle).font(.title3.weight(.semibold)).foregroundStyle(.white)
            Text(SettingsCopy.macHint).font(.subheadline).foregroundStyle(.white.opacity(0.75)).multilineTextAlignment(.center)
          }
          .padding(.horizontal, Spacing.large)
          Spacer()
          FinderCorners().frame(width: 250, height: 250)
          if state == .rejected {
            Text("Not an Ardia sync code.", bundle: ArdiaL10n.bundle)
              .font(.subheadline.weight(.medium))
              .foregroundStyle(.white)
              .padding(.horizontal, 14)
              .padding(.vertical, 8)
              .background(.red.opacity(0.85), in: .capsule)
          }
          Spacer()
          VStack(spacing: Spacing.small) {
            Button(SettingsCopy.enterRecoveryPhrase, action: enterPhrase)
              .buttonStyle(.glass)
              .controlSize(.large)
            Button(ArdiaL10n.text("Cancel")) { dismiss() }
              .foregroundStyle(.white)
              .frame(minHeight: HitTarget.minimum)
          }
        }
        .padding(.vertical, Spacing.large)
      case .denied:
        message(ArdiaL10n.text("Allow Camera Access"), detail: ArdiaL10n.text("Ardia needs the camera to scan the code on your Mac."), systemImage: "gearshape", action: ArdiaL10n.text("Open Settings")) {
          if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
        }
      case .unavailable:
        message(ArdiaL10n.text("Can’t Scan on This iPhone"), detail: ArdiaL10n.text("Enter the recovery phrase from your Mac instead."), systemImage: "camera", action: SettingsCopy.enterRecoveryPhrase, run: enterPhrase)
      }
    }
    .overlay(alignment: .topLeading) {
      if state == .denied || state == .unavailable {
        Button(ArdiaL10n.text("Cancel")) { dismiss() }
          .buttonStyle(.glass)
          .padding(Spacing.page)
      }
    }
    .preferredColorScheme(.dark)
  }

  private func message(_ title: String, detail: String, systemImage: String, action: String, run: @escaping () -> Void) -> some View {
    VStack(spacing: Spacing.page) {
      Image(systemName: systemImage).font(.system(size: 48)).foregroundStyle(.white.opacity(0.8))
      Text(title).font(.title3.weight(.semibold)).foregroundStyle(.white)
      Text(detail).font(.subheadline).foregroundStyle(.white.opacity(0.75)).multilineTextAlignment(.center)
      Button(action, action: run).buttonStyle(.glass).controlSize(.large)
    }
    .padding(Spacing.large)
  }
}

nonisolated struct FinderCorners: Shape {
  func path(in rect: CGRect) -> Path {
    let arm = rect.width * 0.18
    var path = Path()
    for (corner, dx, dy) in [(CGPoint(x: rect.minX, y: rect.minY), 1.0, 1.0), (CGPoint(x: rect.maxX, y: rect.minY), -1.0, 1.0), (CGPoint(x: rect.minX, y: rect.maxY), 1.0, -1.0), (CGPoint(x: rect.maxX, y: rect.maxY), -1.0, -1.0)] {
      path.move(to: CGPoint(x: corner.x, y: corner.y + dy * arm))
      path.addLine(to: corner)
      path.addLine(to: CGPoint(x: corner.x + dx * arm, y: corner.y))
    }
    return path.strokedPath(StrokeStyle(lineWidth: 3, lineCap: .round, lineJoin: .round))
  }
}
#endif
