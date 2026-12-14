import ArdiaDesign
import Foundation

nonisolated public protocol SettingsChoice: RawRepresentable, CaseIterable, Hashable, Sendable, Identifiable where RawValue == String, AllCases == [Self] {
  var title: String { get }
}

nonisolated extension SettingsChoice {
  public var id: String { rawValue }
}

nonisolated public enum TabArchiveInterval: String, SettingsChoice {
  case oneHour, fourHours, twelveHours, day, threeDays, week, never

  public var title: String {
    switch self {
    case .oneHour: ArdiaL10n.text("After 1 Hour")
    case .fourHours: ArdiaL10n.text("After 4 Hours")
    case .twelveHours: ArdiaL10n.text("After 12 Hours")
    case .day: ArdiaL10n.text("After 1 Day")
    case .threeDays: ArdiaL10n.text("After 3 Days")
    case .week: ArdiaL10n.text("After 1 Week")
    case .never: ArdiaL10n.text("Never")
    }
  }
}

nonisolated public enum NightShadeMode: String, SettingsChoice {
  case disabled, automatic, always

  public var title: String {
    switch self {
    case .disabled: ArdiaL10n.text("Off")
    case .automatic: ArdiaL10n.text("Auto")
    case .always: ArdiaL10n.text("Always")
    }
  }
}

nonisolated public enum SwipeNavigation: String, SettingsChoice {
  case screenEdges, anywhere, disabled

  public var title: String {
    switch self {
    case .screenEdges: ArdiaL10n.text("Edges")
    case .anywhere: ArdiaL10n.text("Anywhere")
    case .disabled: ArdiaL10n.text("Off")
    }
  }
}

nonisolated public enum AppLinks: String, SettingsChoice {
  case ardia, app

  public var title: String {
    switch self {
    case .ardia: String(localized: "Ardia")
    case .app: ArdiaL10n.text("App")
    }
  }
}

nonisolated public enum BarTint: String, SettingsChoice {
  case bar, plus, none

  public var title: String {
    switch self {
    case .bar: ArdiaL10n.text("Whole Bar")
    case .plus: ArdiaL10n.text("New Tab Button")
    case .none: ArdiaL10n.text("None")
    }
  }
}

nonisolated public enum InterfaceStyle: String, SettingsChoice {
  case glass, classic

  public var title: String {
    switch self {
    case .glass: ArdiaL10n.text("Glass")
    case .classic: ArdiaL10n.text("Classic")
    }
  }
}

nonisolated public enum SchemeChoice: String, SettingsChoice {
  case matchMac, system, light, dark

  public var title: String {
    switch self {
    case .matchMac: ArdiaL10n.text("Match My Mac")
    case .system: ArdiaL10n.text("System")
    case .light: ArdiaL10n.text("Light")
    case .dark: ArdiaL10n.text("Dark")
    }
  }

  public static func offered(syncs: Bool) -> [SchemeChoice] {
    syncs ? allCases : allCases.filter { $0 != .matchMac }
  }

  public static func shown(_ stored: SchemeChoice, syncs: Bool) -> SchemeChoice {
    offered(syncs: syncs).contains(stored) ? stored : .system
  }
}

nonisolated public enum SkipLength: Int, CaseIterable, Hashable, Sendable, Identifiable {
  case ten = 10
  case fifteen = 15
  case thirty = 30

  public var id: Int { rawValue }

  public var title: String {
    ArdiaL10n.interpolate("{0} Seconds", values: [String(describing: rawValue)])
  }
}

nonisolated public enum TabViewStyle: String, CaseIterable, Hashable, Sendable, Identifiable {
  case stack, grid

  public var id: String { rawValue }

  public var title: String {
    switch self {
    case .stack: ArdiaL10n.text("Stack")
    case .grid: ArdiaL10n.text("Grid")
    }
  }
}
