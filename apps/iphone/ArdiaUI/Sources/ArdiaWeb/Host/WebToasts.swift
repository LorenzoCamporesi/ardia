import ArdiaDesign
import ArdiaShell
import Foundation

extension Toast {
  static func noAppCanOpen() -> Toast {
    Toast(key: "no-app", title: ArdiaL10n.text("No App Can Open This Link"), systemImage: "hand.raised", outcome: .warning)
  }
}
