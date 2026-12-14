#if os(iOS)
import ArdiaDesign
import SwiftUI

struct DefaultBrowserPage: View {
  let services: any SettingsServices
  @Environment(\.settingsActions) private var actions

  var body: some View {
    let isDefault = services.offers.isDefaultBrowser
    ScrollView {
      VStack(spacing: 24) {
        VStack(spacing: Spacing.tight) {
          Text(isDefault ? ArdiaL10n.text("Ardia Is Your Default Browser") : ArdiaL10n.text("Make Ardia Your Default Browser"))
            .font(.title2.bold())
            .multilineTextAlignment(.center)
          Text(isDefault ? ArdiaL10n.text("Links from other apps open in Ardia.") : ArdiaL10n.text("Links from other apps will open in Ardia."))
            .foregroundStyle(.secondary)
            .multilineTextAlignment(.center)
        }
        if !isDefault {
          VStack(spacing: 0) {
            step(ArdiaL10n.text("1. Open Ardia in Settings")) { SettingsIconTile(systemImage: "gearshape.fill", tint: SettingsTint.neutral) }
            Divider().padding(.leading, 56)
            step(ArdiaL10n.text("2. Tap Default Browser App")) {
              Image(systemName: "hand.point.up.left.fill").font(.body).foregroundStyle(.tint).frame(width: 29)
            }
            Divider().padding(.leading, 56)
            step(ArdiaL10n.text("3. Select Ardia")) { AppIconImage(side: 29) }
          }
          .background(Color(.secondarySystemGroupedBackground), in: .rect(cornerRadius: 16, style: .continuous))
          Button { actions.run(.openDefaultBrowserSettings) } label: {
            Text("Open Ardia in Settings", bundle: ArdiaL10n.bundle).font(.body.weight(.semibold)).frame(maxWidth: .infinity)
          }
          .buttonStyle(.borderedProminent)
          .controlSize(.large)
          .buttonBorderShape(.capsule)
        }
      }
      .padding(.horizontal, 20)
      .padding(.top, 24)
      .padding(.bottom, 32)
    }
    .settingsChrome(SettingsPage.defaultBrowser.title)
  }

  private func step(_ title: String, @ViewBuilder icon: () -> some View) -> some View {
    HStack(spacing: 15) {
      icon().frame(width: 29)
      Text(title)
      Spacer(minLength: 0)
    }
    .padding(.horizontal, 16)
    .padding(.vertical, 4)
    .frame(minHeight: 52)
    .accessibilityElement(children: .combine)
  }
}

struct PasswordsPage: View {
  let services: any SettingsServices
  @Environment(\.settingsActions) private var actions

  var body: some View {
    let state = services.passwords
    Form {
      if state.supported {
        Section {
          Toggle(isOn: Binding(get: { state.enabled }, set: { actions.run(.setPasswordsEnabled($0)) })) {
            DescriptionLabel(title: ArdiaL10n.text("Fill Passwords from Your Mac"), detail: SettingsCopy.passwordsReady(state))
          }
        } footer: {
          Text(SettingsCopy.passwordsFillFooter)
        }
        if state.enabled {
          Section {
            Toggle(ArdiaL10n.text("Offer to Save Passwords"), isOn: Binding(get: { state.offerToSave }, set: { actions.run(.setOfferToSave($0)) }))
            if state.neverSaved > 0 {
              Button(ArdiaL10n.text("Clear Never-Saved Sites")) { actions.run(.clearNeverSaved) }
            }
          } footer: {
            Text(SettingsCopy.offerToSaveFooter(neverSaved: state.neverSaved))
          }
        }
      }
    }
    .settingsChrome(SettingsPage.passwords.title)
  }
}

struct AboutPage: View {
  let services: any SettingsServices
  @Environment(\.settingsActions) private var actions

  var body: some View {
    Form {
      Section {
        VStack(spacing: Spacing.tight) {
          AppIconImage(side: 72).shadow(color: .black.opacity(0.12), radius: 10, y: 4)
          Text("Ardia").font(.title2.bold())
          Text(services.appVersion).font(.subheadline).foregroundStyle(.secondary).textSelection(.enabled)
        }
        .frame(maxWidth: .infinity)
        .listRowBackground(Color.clear)
      }
      Section {
        ExternalLinkRow(title: "ardia.dev") { actions.run(.openInNewTab("https://ardia.dev")) }
        ExternalLinkRow(title: ArdiaL10n.text("Release Notes")) { actions.run(.openInNewTab("https://ardia.dev/release-notes")) }
        ExternalLinkRow(title: ArdiaL10n.text("Source Code")) { actions.run(.openInNewTab("https://github.com/ardia-browser/ardia")) }
      } footer: {
        Text("No accounts. Your data stays on your devices and in your iCloud Drive.", bundle: ArdiaL10n.bundle)
      }
      Section {
        NavigationLink(SettingsPage.licenses.title, value: SettingsPage.licenses)
      }
    }
    .settingsChrome(SettingsPage.about.title)
  }
}

struct LicensesPage: View {
  private static let credits: [(String, String)] = [
    ("Chromium", "BSD 3-Clause"), ("uBlock Origin filters", "GPL-3.0"), ("EasyList", "GPL-3.0 / CC BY-SA 3.0"),
    ("SQLite", "Public Domain"), ("UniFFI", "MPL-2.0"),
  ]

  var body: some View {
    Form {
      ForEach(Self.credits, id: \.0) { credit in
        Section(credit.0) {
          LabeledContent(ArdiaL10n.text("License"), value: credit.1)
        }
      }
    }
    .settingsChrome(SettingsPage.licenses.title)
  }
}

struct WhatsSentPage: View {
  let syncs: Bool

  var body: some View {
    Form {
      Section(ArdiaL10n.text("With Everything")) {
        Text("A random ID made on this iPhone, the app version, and the iOS version.", bundle: ArdiaL10n.bundle)
      }
      Section(ArdiaL10n.text("Usage")) {
        Text(syncs ? ArdiaL10n.text("How many tabs you open, search, archive, pinned to your Mac, or sent to another device, counted per day.") : ArdiaL10n.text("How many tabs you open, search or archive, counted per day."))
        Text("Which settings you change, without what you change them to.", bundle: ArdiaL10n.bundle)
      }
      Section {
        Text("Crashes, without page addresses or titles.", bundle: ArdiaL10n.bundle)
      } header: {
        Text("Problems", bundle: ArdiaL10n.bundle)
      } footer: {
        Text("Sent to ardia.dev with a random ID, never to third parties. Turning sharing off deletes what hasn’t been sent. This setting doesn’t sync.", bundle: ArdiaL10n.bundle)
      }
    }
    .settingsChrome(SettingsPage.whatsSent.title)
  }
}
#endif
