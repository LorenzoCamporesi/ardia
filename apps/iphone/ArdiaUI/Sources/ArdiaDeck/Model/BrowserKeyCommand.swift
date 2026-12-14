import ArdiaDesign
import SwiftUI

nonisolated public enum BrowserKeyCommand: Hashable, Sendable, Identifiable {
  case newTab
  case newIncognitoTab
  case openLocation
  case closeTab
  case reopenClosedTab
  case reload
  case find
  case back
  case forward
  case showTab(Int)
  case showAllTabs

  public static let tabNumbers = Array(1...9)

  public var id: String { title }

  public var title: String {
    switch self {
    case .newTab: ArdiaL10n.text("New Tab")
    case .newIncognitoTab: ArdiaL10n.text("New Incognito Tab")
    case .openLocation: ArdiaL10n.text("Open Location")
    case .closeTab: ArdiaL10n.text("Close Tab")
    case .reopenClosedTab: ArdiaL10n.text("Reopen Closed Tab")
    case .reload: ArdiaL10n.text("Reload Page")
    case .find: ArdiaL10n.text("Find on Page")
    case .back: ArdiaL10n.text("Back")
    case .forward: ArdiaL10n.text("Forward")
    case .showTab(let number): number >= 9 ? ArdiaL10n.text("Show Last Tab") : ArdiaL10n.interpolate("Show Tab {0}", values: [String(describing: number)])
    case .showAllTabs: ArdiaL10n.text("Show All Tabs")
    }
  }

  public var key: KeyEquivalent {
    switch self {
    case .newTab: "t"
    case .newIncognitoTab: "n"
    case .openLocation: "l"
    case .closeTab: "w"
    case .reopenClosedTab: "t"
    case .reload: "r"
    case .find: "f"
    case .back: "["
    case .forward: "]"
    case .showTab(let number): KeyEquivalent(Character(String(min(max(number, 1), 9))))
    case .showAllTabs: "\\"
    }
  }

  public var modifiers: EventModifiers {
    switch self {
    case .newIncognitoTab, .reopenClosedTab, .showAllTabs: [.command, .shift]
    default: .command
    }
  }
}
