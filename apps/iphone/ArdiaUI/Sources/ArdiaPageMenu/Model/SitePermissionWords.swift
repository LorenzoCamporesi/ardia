import ArdiaDesign
import ArdiaShell
import Foundation

nonisolated public enum SitePermissionWords {
  public static func title(_ kind: SitePermissionKind) -> String {
    switch kind {
    case .camera: ArdiaL10n.text("Camera")
    case .microphone: ArdiaL10n.text("Microphone")
    case .location: ArdiaL10n.text("Location")
    }
  }

  public static func systemImage(_ kind: SitePermissionKind) -> String {
    switch kind {
    case .camera: "camera"
    case .microphone: "mic"
    case .location: "location"
    }
  }
}
