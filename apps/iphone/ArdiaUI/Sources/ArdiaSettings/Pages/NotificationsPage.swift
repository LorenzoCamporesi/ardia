#if os(iOS)
import ArdiaDesign
import SwiftUI

struct NotificationsPage: View {
  let services: any SettingsServices
  @Environment(\.settingsActions) private var actions

  var body: some View {
    let state = services.notifications
    Form {
      if state.access == .denied {
        Section {
          LabeledContent(ArdiaL10n.text("Allow Notifications"), value: ArdiaL10n.text("Off"))
          Button(ArdiaL10n.text("Open Settings")) { actions.run(.openNotificationSettings) }
        }
      }
      Section {
        ForEach(state.kinds(services.offers)) { kind in
          Toggle(kind.title, isOn: Binding(get: { state.isOn(kind) }, set: { actions.run(.setNotifications(kind, $0)) }))
        }
      }
      .disabled(state.access == .denied)
    }
    .settingsChrome(SettingsPage.notifications.title)
  }
}

#Preview("Allowed") {
  NavigationStack { NotificationsPage(services: DemoSettingsServices.named("default")) }
}

#Preview("Off in Settings") {
  NavigationStack { NotificationsPage(services: DemoSettingsServices.named("notificationsOff")) }
}
#endif
