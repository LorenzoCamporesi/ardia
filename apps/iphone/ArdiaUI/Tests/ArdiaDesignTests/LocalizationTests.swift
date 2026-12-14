@testable import ArdiaDesign
import Foundation
import Testing

nonisolated struct LocalizationTests {
  @Test(arguments: [
    ["it", "Nuova scheda", "Impostazioni"],
    ["fr", "Nouvel onglet", "Réglages"],
  ])
  func nativeResourcesContainTabAndSettingsTitles(expected: [String]) throws {
    let path = try #require(ArdiaL10n.bundle.path(forResource: expected[0], ofType: "lproj"))
    let locale = try #require(Bundle(path: path))
    #expect(locale.localizedString(forKey: "New Tab", value: nil, table: nil) == expected[1])
    #expect(locale.localizedString(forKey: "Settings", value: nil, table: nil) == expected[2])
  }

  @Test
  func interpolatedValuesAreInsertedWithoutReinterpretingUserText() {
    #expect(ArdiaL10n.render("{1} de {0}", values: ["{1} donnée", "page"]) == "page de {1} donnée")
    #expect(ArdiaL10n.render("Invalid {9} {0", values: []) == "Invalid {9} {0")
  }
}
