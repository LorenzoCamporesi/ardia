import ArdiaDesign
import Foundation

nonisolated public struct StatusLine: Hashable, Sendable {
  public var text: String
  public var isWarning: Bool

  public init(_ text: String, isWarning: Bool = false) {
    self.text = text
    self.isWarning = isWarning
  }
}

nonisolated public enum SettingsCopy {
  public static let linksFooter = ArdiaL10n.text("Links to apps you have, like YouTube or Maps.")
  public static let clearOnExitDetail = ArdiaL10n.text("Clear Data on Exit closes every tab and clears history, archived tabs, cookies and cached files when you leave Ardia.")
  public static let syncOffSubtitle = ArdiaL10n.text("Every tab, anywhere.")
  public static let enterRecoveryPhrase = ArdiaL10n.text("Enter Recovery Phrase")

  public static func syncRow(_ sync: SyncSummary) -> StatusLine {
    switch sync.attention {
    case .folder: StatusLine(ArdiaL10n.text("Choose Your Sync Folder Again"), isWarning: true)
    case .phrase: StatusLine(enterRecoveryPhrase, isWarning: true)
    case .reset: StatusLine(ArdiaL10n.text("Out of Sync"), isWarning: true)
    case .stalled: StatusLine(sync.statusText, isWarning: true)
    case .none: sync.isEnabled ? StatusLine(sync.statusText, isWarning: sync.hasOversized) : StatusLine(syncOffSubtitle)
    }
  }

  public static func syncHero(_ sync: SyncSummary) -> StatusLine {
    sync.isEnabled || sync.attention != .none ? syncRow(sync) : StatusLine(ArdiaL10n.text("Your Mac’s tabs here, and this iPhone’s on your Mac."))
  }

  public static func passwordsReady(_ state: PasswordsState) -> String {
    if state.leftOnPhone { return ArdiaL10n.text("Passwords are still on this iPhone. Remove them in Sync settings.") }
    if state.saveFailed { return ArdiaL10n.text("Ardia couldn’t save this setting, so filling is still off. Try again.") }
    if state.needsPasscode { return ArdiaL10n.text("Set a passcode on this iPhone to fill passwords.") }
    if state.lockUnavailable { return ArdiaL10n.text("Face ID and your passcode can’t be checked right now. Try again later.") }
    return ""
  }

  public static let passwordsFillFooter = ArdiaL10n.text("Only in Ardia, including private tabs. Requires Face ID or your passcode.")

  public static func offerToSaveFooter(neverSaved: Int) -> String {
    let base = ArdiaL10n.text("Saved passwords sync to your Mac. No prompts in private tabs.")
    guard neverSaved > 0 else { return base }
    let sites = neverSaved == 1 ? ArdiaL10n.text("1 site is never offered.") : ArdiaL10n.interpolate("{0} sites are never offered.", values: [String(describing: neverSaved.formatted())])
    return base + " " + sites
  }

  public static func filterSummary(_ lists: [FilterListRow]) -> String {
    let on = lists.filter(\.isOn)
    let rules = on.reduce(0) { $0 + $1.rules }
    let listWords = on.count == 1 ? ArdiaL10n.text("1 list") : ArdiaL10n.interpolate("{0} lists", values: [String(describing: on.count.formatted())])
    let ruleWords = rules == 1 ? ArdiaL10n.text("1 rule") : ArdiaL10n.interpolate("{0} rules", values: [String(describing: rules.formatted())])
    return "\(listWords) · \(ruleWords)"
  }

  public static func trustedValue(_ hosts: [String]) -> String {
    hosts.isEmpty ? ArdiaL10n.text("None") : hosts.count.formatted()
  }

  public static func myFiltersValue(_ text: String) -> String {
    let count = text.split(whereSeparator: \.isNewline).filter { line in
      let trimmed = line.trimmingCharacters(in: .whitespaces)
      return !trimmed.isEmpty && !trimmed.hasPrefix("!")
    }.count
    return count == 0 ? ArdiaL10n.text("None") : count.formatted()
  }

  public static let macHint = ArdiaL10n.text("On your Mac: Settings › General › Sync › Connect Another Device.")

  public static func phraseCounter(_ status: PhraseStatus) -> String {
    status.wordCount > status.expectedWords ? ArdiaL10n.text("too many words") : ArdiaL10n.interpolate("{0}/{1} words", values: [String(describing: status.wordCount), String(describing: status.expectedWords)])
  }

  public static func phraseFooter(_ status: PhraseStatus) -> StatusLine {
    if status.isValid { return StatusLine(ArdiaL10n.interpolate("All {0} words check out.", values: [String(describing: status.expectedWords)])) }
    if !status.unknownWordIndexes.isEmpty || status.wordCount == status.expectedWords {
      return StatusLine(ArdiaL10n.text("This recovery phrase is not valid. Please check for typos."), isWarning: true)
    }
    if status.wordCount > status.expectedWords { return StatusLine(ArdiaL10n.interpolate("A recovery phrase has {0} words.", values: [String(describing: status.expectedWords)]), isWarning: true) }
    return StatusLine(macHint)
  }

  public static func clarityValue(_ stored: Double, locale: Locale = .autoupdatingCurrent) -> String {
    GlassClarity(stored).title(locale: locale)
  }

  public static func searchEngineName(_ id: String, engines: [SearchEngineRow]) -> String {
    engines.first { $0.id == id }?.name ?? id.capitalized
  }

  public static func permissionSummary(_ kinds: [String]) -> String {
    let names = kinds.map { kind in
      switch kind {
      case "camera": ArdiaL10n.text("Camera")
      case "microphone": ArdiaL10n.text("Microphone")
      case "location": ArdiaL10n.text("Location")
      default: kind.capitalized
      }
    }
    return ClearDataCopy.joined(names)
  }

  public static func restoreListsMessage(customCount: Int) -> String {
    guard customCount > 0 else { return ArdiaL10n.text("uBlock Origin’s default lists turn back on and the rest turn off.") }
    if customCount == 1 {
      return ArdiaL10n.text("uBlock Origin’s default lists turn back on, the rest turn off, and 1 list you added will be removed.")
    }
    return ArdiaL10n.interpolate("uBlock Origin’s default lists turn back on, the rest turn off, and {0} lists you added will be removed.", values: [String(describing: customCount.formatted())])
  }

  public static func addListProblem(_ text: String) -> String? {
    let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !trimmed.isEmpty else { return nil }
    if case .failure(let refusal) = CustomFilterList.address(trimmed) { return refusal.message }
    return nil
  }
}
