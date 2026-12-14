import ArdiaDesign
import Foundation

nonisolated public enum ClearRange: String, CaseIterable, Hashable, Sendable, Identifiable {
  case lastHour, today, todayAndYesterday, allTime

  public var id: String { rawValue }

  public var title: String {
    switch self {
    case .lastHour: ArdiaL10n.text("Last Hour")
    case .today: ArdiaL10n.text("Today")
    case .todayAndYesterday: ArdiaL10n.text("Today and Yesterday")
    case .allTime: ArdiaL10n.text("All Time")
    }
  }

  var phrase: String {
    switch self {
    case .lastHour: ArdiaL10n.text("from the last hour")
    case .today: ArdiaL10n.text("from today")
    case .todayAndYesterday: ArdiaL10n.text("from today and yesterday")
    case .allTime: ArdiaL10n.text("from all time")
    }
  }

  public func since(now: Date, calendar: Calendar = .current) -> Date? {
    let midnight = calendar.startOfDay(for: now)
    switch self {
    case .lastHour: return now.addingTimeInterval(-3600)
    case .today: return midnight
    case .todayAndYesterday: return calendar.date(byAdding: .day, value: -1, to: midnight)
    case .allTime: return nil
    }
  }
}

nonisolated public struct ClearChoice: Hashable, Sendable {
  public var history: Bool
  public var cache: Bool
  public var cookies: Bool
  public var archive: Bool

  public init(history: Bool = true, cache: Bool = true, cookies: Bool = false, archive: Bool = false) {
    self.history = history
    self.cache = cache
    self.cookies = cookies
    self.archive = archive
  }

  public func effective(for range: ClearRange) -> ClearChoice {
    var choice = self
    choice.archive = archive && range == .allTime
    return choice
  }

  public var isEmpty: Bool { !history && !cache && !cookies && !archive }

  var names: [String] {
    var names: [String] = []
    if history { names.append(ArdiaL10n.text("History")) }
    if cache { names.append(ArdiaL10n.text("Cache")) }
    if cookies { names.append(ArdiaL10n.text("Cookies")) }
    if archive { names.append(ArdiaL10n.text("Archived Tabs")) }
    return names
  }
}

nonisolated public enum ClearDataCopy {
  public static let clearedToast = ArdiaL10n.text("Cleared Browsing Data")

  public static func joined(_ items: [String]) -> String {
    items.formatted(.list(type: .and).locale(Locale(identifier: "en_US")))
  }

  public static func title(_ choice: ClearChoice, range: ClearRange) -> String {
    let choice = choice.effective(for: range)
    return ArdiaL10n.interpolate("Clear {0} {1}?", values: [String(describing: joined(choice.names)), String(describing: range.phrase)])
  }

  public static func detail(_ choice: ClearChoice, range: ClearRange) -> String {
    "\(joined(choice.effective(for: range).names)) · \(range.title)"
  }

  public static func message(_ choice: ClearChoice) -> String {
    choice.cookies
      ? ArdiaL10n.text("You’ll be signed out of websites. Open tabs stay open.")
      : ArdiaL10n.text("Open tabs stay open, and you stay signed in to websites.")
  }

  public static func footer(_ choice: ClearChoice, range: ClearRange, syncs: Bool) -> String {
    let choice = choice.effective(for: range)
    if choice.isEmpty { return ArdiaL10n.text("Choose what to clear.") }
    var lines: [String] = []
    if choice.history {
      lines.append(syncs ? ArdiaL10n.text("History clears from this iPhone. Your Mac’s history stays on your Mac.") : ArdiaL10n.text("History clears from this iPhone."))
    }
    lines.append(choice.cookies ? ArdiaL10n.text("Clearing cookies signs you out of websites.") : ArdiaL10n.text("You’ll stay signed in to websites."))
    return lines.joined(separator: " ")
  }
}
