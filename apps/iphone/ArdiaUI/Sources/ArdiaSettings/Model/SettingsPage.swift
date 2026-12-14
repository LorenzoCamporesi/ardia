import ArdiaDesign
import Foundation

nonisolated public enum SettingsPage: Hashable, Sendable {
  case general
  case tabs
  case pictureInPicture
  case search
  case searchEngine
  case experimental
  case appearance
  case appIcon
  case siteSettings
  case filterLists
  case filterList(String)
  case trustedSites
  case myFilters
  case clearData
  case sync
  case syncConnect
  case syncWords
  case defaultBrowser
  case passwords
  case about
  case licenses
  case whatsSent
  case notifications

  public init?(name: String) {
    switch name {
    case "general": self = .general
    case "tabs": self = .tabs
    case "pictureInPicture": self = .pictureInPicture
    case "search": self = .search
    case "searchEngine": self = .searchEngine
    case "experimental": self = .experimental
    case "appearance": self = .appearance
    case "appIcon": self = .appIcon
    case "siteSettings": self = .siteSettings
    case "filterLists": self = .filterLists
    case "trustedSites": self = .trustedSites
    case "myFilters": self = .myFilters
    case "clearData": self = .clearData
    case "sync": self = .sync
    case "syncConnect": self = .syncConnect
    case "syncWords": self = .syncWords
    case "defaultBrowser": self = .defaultBrowser
    case "passwords": self = .passwords
    case "about": self = .about
    case "licenses": self = .licenses
    case "whatsSent": self = .whatsSent
    case "notifications": self = .notifications
    default: return nil
    }
  }

  public var title: String {
    switch self {
    case .general: ArdiaL10n.text("General")
    case .tabs: ArdiaL10n.text("Tabs")
    case .pictureInPicture: ArdiaL10n.text("Picture in Picture")
    case .search: ArdiaL10n.text("Search")
    case .searchEngine: ArdiaL10n.text("Search Engine")
    case .experimental: ArdiaL10n.text("Experimental")
    case .appearance: ArdiaL10n.text("Appearance")
    case .appIcon: ArdiaL10n.text("App Icon")
    case .siteSettings: ArdiaL10n.text("Site Settings")
    case .filterLists: ArdiaL10n.text("Filter Lists")
    case .filterList: ArdiaL10n.text("Filter List")
    case .trustedSites: ArdiaL10n.text("Trusted Sites")
    case .myFilters: ArdiaL10n.text("My Filters")
    case .clearData: ArdiaL10n.text("Clear Browsing Data")
    case .sync: ArdiaL10n.text("Sync")
    case .syncConnect: ArdiaL10n.text("Connect to Your Mac")
    case .syncWords: ArdiaL10n.text("Recovery Phrase")
    case .defaultBrowser: ArdiaL10n.text("Default Browser")
    case .passwords: ArdiaL10n.text("Passwords")
    case .about: ArdiaL10n.text("About Ardia")
    case .licenses: ArdiaL10n.text("Open Source Licenses")
    case .whatsSent: ArdiaL10n.text("What’s Sent")
    case .notifications: ArdiaL10n.text("Notifications")
    }
  }

  public func isOffered(_ offers: SettingsOffers) -> Bool {
    switch self {
    case .sync, .syncConnect, .syncWords: offers.sync
    case .passwords: offers.sync && offers.passwords
    case .pictureInPicture: offers.pictureInPicture
    case .experimental: offers.experimental || offers.pinchToSummarize
    case .appIcon: offers.appIcons
    case .defaultBrowser: offers.defaultBrowser || offers.isDefaultBrowser
    default: true
    }
  }
}

nonisolated public struct SettingsRootRow: Hashable, Sendable, Identifiable {
  public var page: SettingsPage
  public var systemImage: String
  public var tint: String

  public var id: SettingsPage { page }

  public static func groups(_ offers: SettingsOffers) -> [[SettingsRootRow]] {
    [
      [
        SettingsRootRow(page: .general, systemImage: "gearshape.fill", tint: "neutral"),
        SettingsRootRow(page: .passwords, systemImage: "key.fill", tint: "green"),
        SettingsRootRow(page: .tabs, systemImage: "square.on.square.fill", tint: "orange"),
      ],
      [
        SettingsRootRow(page: .appearance, systemImage: "circle.lefthalf.filled", tint: "indigo"),
        SettingsRootRow(page: .search, systemImage: "magnifyingglass", tint: "blue"),
        SettingsRootRow(page: .pictureInPicture, systemImage: "pip.fill", tint: "green"),
      ],
      [
        SettingsRootRow(page: .siteSettings, systemImage: "globe", tint: "teal"),
        SettingsRootRow(page: .experimental, systemImage: "sparkles", tint: "purple"),
      ],
    ]
    .map { group in group.filter { $0.page.isOffered(offers) } }
    .filter { !$0.isEmpty }
  }

  public static func rows(_ offers: SettingsOffers) -> [SettingsRootRow] {
    groups(offers).flatMap(\.self)
  }
}
