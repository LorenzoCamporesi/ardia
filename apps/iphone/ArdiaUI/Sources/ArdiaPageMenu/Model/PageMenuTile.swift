import ArdiaDesign
import Foundation

nonisolated public enum PageMenuTile: String, Hashable, Sendable, CaseIterable, Identifiable {
  case reader
  case find
  case copyLink
  case share

  public var id: String { rawValue }

  public var title: String {
    switch self {
    case .reader: ArdiaL10n.text("Reader")
    case .find: ArdiaL10n.text("Find on Page")
    case .copyLink: ArdiaL10n.text("Copy Link")
    case .share: ArdiaL10n.text("Share")
    }
  }

  public var systemImage: String {
    switch self {
    case .reader: "doc.plaintext"
    case .find: "text.magnifyingglass"
    case .copyLink: "link"
    case .share: "square.and.arrow.up"
    }
  }
}

extension PageMenuTile {
  private static let preference = "pageMenuActionUses"

  static func preferredOrder() -> [Self] {
    let uses = UserDefaults.standard.dictionary(forKey: preference) as? [String: Int] ?? [:]
    func score(_ tile: Self) -> Int {
      let count = uses[tile.rawValue, default: 0]
      return count >= 3 ? count : 0
    }
    return allCases.sorted { score($0) > score($1) }
  }

  func recordUse() {
    let defaults = UserDefaults.standard
    var uses = defaults.dictionary(forKey: Self.preference) as? [String: Int] ?? [:]
    uses[rawValue, default: 0] += 1
    if uses[rawValue, default: 0] > 999 { uses = uses.mapValues { $0 / 2 } }
    defaults.set(uses, forKey: Self.preference)
  }
}
