import ArdiaDesign
import ArdiaShell
import Foundation

nonisolated public enum PageMenuRow: Hashable, Sendable {
  case summarize
  case sendTo(SendDevice)
  case sendToDevices([SendDevice])
  case contentBlockers(isOn: Bool, blocked: Int)
  case fillPassword
  case translate(language: String?)
  case print
  case addToHomeScreen
  case siteSettings
  case openInApp
  case openInDefaultBrowser

  public var title: String {
    switch self {
    case .summarize: ArdiaL10n.text("Summarize Page")
    case .sendTo(let device): ArdiaL10n.interpolate("Send to {0}", values: [String(describing: device.name)])
    case .sendToDevices: ArdiaL10n.text("Send to Device")
    case .contentBlockers: ArdiaL10n.text("Content Blockers")
    case .fillPassword: ArdiaL10n.text("Fill Password")
    case .translate(let language): language.map { ArdiaL10n.interpolate("Translate to {0}", values: [String(describing: $0)]) } ?? ArdiaL10n.text("Translate")
    case .print: ArdiaL10n.text("Print")
    case .addToHomeScreen: ArdiaL10n.text("Add to Home Screen")
    case .siteSettings: ArdiaL10n.text("Site Settings")
    case .openInApp: ArdiaL10n.text("Open in App")
    case .openInDefaultBrowser: ArdiaL10n.text("Open in Default Browser")
    }
  }

  public var systemImage: String {
    switch self {
    case .summarize: "sparkles"
    case .sendTo, .sendToDevices: "paperplane"
    case .contentBlockers(let isOn, _): isOn ? "hand.raised" : "hand.raised.slash"
    case .fillPassword: "lock.fill"
    case .translate: "translate"
    case .print: "printer"
    case .addToHomeScreen: "apps.iphone.badge.plus"
    case .siteSettings: "gearshape"
    case .openInApp: "arrow.up.forward.app"
    case .openInDefaultBrowser: "arrow.up.forward.app.fill"
    }
  }
}
