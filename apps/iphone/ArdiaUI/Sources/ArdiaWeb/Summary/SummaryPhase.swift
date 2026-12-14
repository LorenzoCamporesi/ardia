import ArdiaDesign
import Foundation

nonisolated public enum SummaryPhase: Hashable, Sendable {
  case reading
  case writing(String)
  case done(PageSummaryResult)
  case unavailable(SummaryUnavailable)
}

nonisolated public struct PageSummaryResult: Hashable, Sendable {
  public enum Writer: String, Hashable, Sendable {
    case onDevice = "on_device"
    case excerpts
  }

  public var text: String
  public var writer: Writer
  public var note: String
  public var isComplete: Bool

  public init(text: String, writer: Writer, note: String, isComplete: Bool = true) {
    self.text = text
    self.writer = writer
    self.note = note
    self.isComplete = isComplete
  }

  public var outline: PageSummaryOutline {
    PageSummaryOutline(text, finished: true, format: writer == .excerpts ? .excerpts : .written)
  }

  public func sharedText(title: String) -> String {
    let outline = outline
    var parts: [String] = []
    if !title.isEmpty { parts.append(title) }
    if let lead = outline.lead { parts.append(lead) }
    let rows = outline.rows.map { row in row.label.map { "• \($0): \(row.info)" } ?? "• \(row.info)" }
    if !rows.isEmpty { parts.append(rows.joined(separator: "\n")) }
    return parts.joined(separator: "\n\n")
  }

  public var plainText: String { sharedText(title: "") }
}

nonisolated public enum SummaryUnavailable: Hashable, Sendable {
  case turnedOff
  case deviceNotEligible
  case intelligenceOff
  case modelNotReady
  case noText
  case failed

  public var title: String {
    switch self {
    case .turnedOff: ArdiaL10n.text("Summaries Are Off")
    case .deviceNotEligible: ArdiaL10n.text("Not Available on This iPhone")
    case .intelligenceOff: ArdiaL10n.text("Apple Intelligence Is Off")
    case .modelNotReady: ArdiaL10n.text("Getting Ready")
    case .noText: ArdiaL10n.text("Nothing to Summarize")
    case .failed: ArdiaL10n.text("Couldn’t Summarize")
    }
  }

  public var message: String {
    switch self {
    case .turnedOff: ArdiaL10n.text("Turn on Pinch to Summarize in Settings > Experimental.")
    case .deviceNotEligible: ArdiaL10n.text("Summaries need an iPhone that supports Apple Intelligence.")
    case .intelligenceOff: ArdiaL10n.text("Turn on Apple Intelligence in Settings to summarize pages.")
    case .modelNotReady: ArdiaL10n.text("Apple Intelligence is still downloading. Try again soon.")
    case .noText: ArdiaL10n.text("There isn’t enough text on this page to summarize.")
    case .failed: ArdiaL10n.text("Couldn’t summarize this page.")
    }
  }
}
