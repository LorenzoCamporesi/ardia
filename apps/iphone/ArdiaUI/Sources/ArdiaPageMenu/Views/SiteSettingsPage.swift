#if os(iOS)
import ArdiaDesign
import ArdiaShell
import SwiftUI

struct SiteSettingsPage: View {
  let facts: PageMenuFacts
  let perform: (PageMenuAction) -> Void

  private var site: SiteFacts { facts.site }

  var body: some View {
    Form {
      Section {
        Toggle(isOn: Binding(get: { site.nightShade }, set: { perform(.setNightShade($0)) })) {
          Label(ArdiaL10n.text("Night Shade"), systemImage: site.nightShade ? "moon.fill" : "moon")
        }
        .tint(.green)
        zoomRow
        Toggle(isOn: Binding(get: { site.desktopSite }, set: { perform(.setDesktopSite($0)) })) {
          Label(ArdiaL10n.text("Desktop Site"), systemImage: "desktopcomputer")
        }
        .tint(.green)
      }
      if !facts.isPrivate, !site.permissions.isEmpty {
        Section(ArdiaL10n.text("Permissions")) {
          ForEach(site.permissions, id: \.self) { kind in
            Toggle(isOn: Binding(get: { true }, set: { if !$0 { perform(.revoke(kind)) } })) {
              Label(SitePermissionWords.title(kind), systemImage: SitePermissionWords.systemImage(kind))
            }
            .tint(.green)
          }
        }
      }

    }
    .labelStyle(SiteLabelStyle())
    .navigationTitle(site.host)
    .navigationBarTitleDisplayMode(.inline)
    .toolbar(.visible, for: .navigationBar)
  }

  private var zoomRow: some View {
    HStack(spacing: Spacing.small) {
      Label(ArdiaL10n.text("Page Zoom"), systemImage: "textformat.size")
      Spacer(minLength: 0)
      Button(PageMenuLayout.zoomLabel(site.zoomPercent)) { perform(.setZoom(percent: 100)) }
        .buttonStyle(.borderless)
        .monospacedDigit()
        .foregroundStyle(.secondary)
        .accessibilityLabel(Text("Reset Zoom", bundle: ArdiaL10n.bundle))
        .accessibilityValue(Text(PageMenuLayout.zoomLabel(site.zoomPercent)))
      Stepper(ArdiaL10n.text("Page Zoom")) {
        perform(.setZoom(percent: PageMenuLayout.nextZoom(site.zoomPercent, steps: site.zoomSteps, up: true)))
      } onDecrement: {
        perform(.setZoom(percent: PageMenuLayout.nextZoom(site.zoomPercent, steps: site.zoomSteps, up: false)))
      }
      .labelsHidden()
    }
    .disabled(!facts.isWebPage)
  }
}

private struct SiteLabelStyle: LabelStyle {
  func makeBody(configuration: Configuration) -> some View {
    Label {
      configuration.title
    } icon: {
      configuration.icon.foregroundStyle(Color.primary)
    }
  }
}
#endif
