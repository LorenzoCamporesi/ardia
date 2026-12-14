import ArdiaDesign
import Foundation

nonisolated public enum PageRequestKind: Hashable, Sendable {
  case alert(message: String)
  case confirm(message: String)
  case prompt(message: String, defaultText: String)
  case openExternal(url: URL, app: ExternalApp)
  case httpAuthentication(realm: String?, isProxy: Bool, failedBefore: Bool, isSecure: Bool)
  case capture(camera: Bool, microphone: Bool)
  case location
  case download(fileName: String, canView: Bool)
}

nonisolated public enum PageRequestAnswer: Sendable {
  case accepted
  case declined
  case viewed
  case text(String)
  case credential(user: String, password: String)
}

nonisolated public enum PageRequestField: Hashable, Sendable {
  case text(defaultValue: String)
  case credentials
}

nonisolated public struct PageRequestCopy: Hashable, Sendable {
  public var title: String
  public var message: String?
  public var field: PageRequestField?
  public var cancel: String?
  public var confirm: String
  public var alternative: String?

  public static let longestMessage = 1000
  public static let longestTitleHost = 253

  public static func make(_ kind: PageRequestKind, host: String) -> PageRequestCopy {
    let host = clean(host, limit: longestTitleHost)
    let pageTitle = host.isEmpty ? ArdiaL10n.text("This Page Says") : host
    let cancel = ArdiaL10n.text("Cancel")
    let ok = ArdiaL10n.text("OK")
    switch kind {
    case .alert(let message):
      return PageRequestCopy(title: pageTitle, message: clean(message), field: nil, cancel: nil, confirm: ok)
    case .confirm(let message):
      return PageRequestCopy(title: pageTitle, message: clean(message), field: nil, cancel: cancel, confirm: ok)
    case .prompt(let message, let defaultText):
      return PageRequestCopy(
        title: pageTitle, message: clean(message), field: .text(defaultValue: clean(defaultText)), cancel: cancel, confirm: ok
      )
    case .openExternal(let url, let app):
      let detail = app == .phone ? clean(url.absoluteString.replacingOccurrences(of: "tel:", with: ""), limit: 64) : nil
      return PageRequestCopy(
        title: ArdiaL10n.interpolate("Open in “{0}”?", values: [String(describing: app.name)]), message: detail, field: nil, cancel: cancel, confirm: ArdiaL10n.text("Open")
      )
    case .httpAuthentication(let realm, let isProxy, let failedBefore, let isSecure):
      let title = isProxy ? ArdiaL10n.text("Proxy Sign In") : ArdiaL10n.interpolate("Sign In to “{0}”", values: [String(describing: host)])
      let message: String
      if failedBefore {
        message = ArdiaL10n.text("The user name or password you entered isn’t correct. Try again.")
      } else if !isSecure {
        message = ArdiaL10n.text("Your password will be sent unencrypted.")
      } else {
        message = ArdiaL10n.interpolate("Your login information will be sent securely to “{0}”.", values: [String(describing: clean(realm ?? host, limit: 120))])
      }
      return PageRequestCopy(title: title, message: message, field: .credentials, cancel: cancel, confirm: ArdiaL10n.text("Sign In"))
    case .capture(let camera, let microphone):
      let title: String = switch (camera, microphone) {
      case (true, true): ArdiaL10n.interpolate("“{0}” Would Like to Access the Camera and Microphone", values: [String(describing: host)])
      case (true, false): ArdiaL10n.interpolate("“{0}” Would Like to Access the Camera", values: [String(describing: host)])
      default: ArdiaL10n.interpolate("“{0}” Would Like to Access the Microphone", values: [String(describing: host)])
      }
      return PageRequestCopy(title: title, message: nil, field: nil, cancel: ArdiaL10n.text("Don’t Allow"), confirm: ArdiaL10n.text("Allow"))
    case .location:
      return PageRequestCopy(
        title: ArdiaL10n.interpolate("“{0}” Would Like to Use Your Current Location", values: [String(describing: host)]), message: nil, field: nil,
        cancel: ArdiaL10n.text("Don’t Allow"), confirm: ArdiaL10n.text("Allow")
      )
    case .download(let fileName, let canView):
      return PageRequestCopy(
        title: ArdiaL10n.interpolate("Download “{0}”?", values: [String(describing: fileName)]), message: nil, field: nil, cancel: cancel,
        confirm: ArdiaL10n.text("Download"), alternative: canView ? ArdiaL10n.text("View") : nil
      )
    }
  }

  public static func clean(_ text: String, limit: Int = longestMessage) -> String {
    var scalars = String.UnicodeScalarView()
    var kept = 0
    for scalar in text.unicodeScalars {
      guard kept < limit * 4 else { break }
      if scalar != "\n" {
        switch scalar.properties.generalCategory {
        case .control, .format, .privateUse, .unassigned, .surrogate: continue
        default: break
        }
      }
      scalars.append(scalar)
      kept += 1
    }
    let cleaned = String(scalars)
    return cleaned.count > limit ? String(cleaned.prefix(limit - 1)) + "…" : cleaned
  }
}

public final class PageRequest: Identifiable {
  public let id = UUID()
  public let kind: PageRequestKind
  public let host: String
  public let copy: PageRequestCopy
  private var reply: ((PageRequestAnswer) -> Void)?

  public init(kind: PageRequestKind, host: String, reply: @escaping (PageRequestAnswer) -> Void) {
    self.kind = kind
    self.host = host
    copy = PageRequestCopy.make(kind, host: host)
    self.reply = reply
  }

  public var isAnswered: Bool { reply == nil }

  public func answer(_ answer: PageRequestAnswer) {
    guard let reply else { return }
    self.reply = nil
    reply(answer)
  }

  public func cancel() {
    answer(.declined)
  }

  isolated deinit {
    cancel()
  }
}

nonisolated public struct PageRequestLimits: Sendable {
  public static let queued = 8
}
