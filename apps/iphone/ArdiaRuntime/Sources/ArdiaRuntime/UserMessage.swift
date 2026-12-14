import ArdiaDesign
import ArdiaShell
import Foundation

nonisolated public enum UserMessage {
  public static func text(for error: CoreError) -> String {
    switch error {
    case .storage(.full): ArdiaL10n.text("Your iPhone is out of storage.")
    case .storage(.protectedDataUnavailable): ArdiaL10n.text("Unlock your iPhone to continue.")
    case .storage(.newerSchema): ArdiaL10n.text("This data is from a newer version of Ardia.")
    case .storage(.corrupt): ArdiaL10n.text("Ardia couldn’t read its saved data.")
    case .storage(.busy), .storage(.io), .closed, .internal: ArdiaL10n.text("Ardia couldn’t save this change.")
    case .sync(.wrongPhrase): ArdiaL10n.text("That recovery phrase doesn’t match your Mac.")
    case .sync(.folderUnreadable): ArdiaL10n.text("Ardia can’t read the sync folder.")
    case .sync(.chainMissing): ArdiaL10n.text("Your Mac hasn’t synced to this folder yet.")
    case .sync(.damaged): ArdiaL10n.text("Sync data on this iPhone is damaged.")
    case .sync(.newerFormat): ArdiaL10n.text("Update Ardia to keep syncing.")
    case .sync(.deadline): ArdiaL10n.text("Sync took too long. It will try again soon.")
    case .sync(.notConnected): ArdiaL10n.text("Sync isn’t available right now.")
    case .invalidInput, .tooLarge: ArdiaL10n.text("Ardia can’t use that.")
    case .cancelled: ArdiaL10n.text("Stopped.")
    }
  }
}
