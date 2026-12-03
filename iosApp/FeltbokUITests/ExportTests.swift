import XCTest

/// The export screens on iOS, which lays its pages out itself (IosNavigation.kt) rather than
/// through the shared Screens(): a screen added to one is easily missed in the other. The text
/// export once did nothing at all on iOS for that reason.
final class ExportTests: XCTestCase {
    private let app = XCUIApplication()

    func testTheTextExportOpensAndGoesBackToTheExport() {
        addUIInterruptionMonitor(withDescription: "Location permission") { alert in
            for label in ["Allow While Using App", "Tillat mens appen er i bruk"] where alert.buttons[label].exists {
                alert.buttons[label].tap()
                return true
            }
            return false
        }
        app.launch()
        XCTAssertTrue(element("Papirkurv").waitForExistence(timeout: 60), "the list's footer")
        app.swipeUp() // clears the location prompt if it's up

        // A note to export. The + button is labelled while the list is empty.
        tap(element("Ny observasjon").exists ? "Ny observasjon" : "+")
        let search = app.textViews.firstMatch
        XCTAssertTrue(search.waitForExistence(timeout: 10), "the species search")
        search.tap() // it takes focus on its own, but not always before typing starts
        search.typeText("kjøttmeis")
        // The result row reads "kjøttmeis  Parus major".
        let result = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "kjøttmeis ")).firstMatch
        XCTAssertTrue(result.waitForExistence(timeout: 10), "the search result")
        result.tap()
        // Enabled once the GPS fix (set by ci-test.sh) gives the note a locality.
        let save = app.buttons["Lagre"]
        expectation(for: NSPredicate(format: "isEnabled == true"), evaluatedWith: save)
        waitForExpectations(timeout: 30)
        save.tap()

        // Not logged in on a fresh simulator, so the export offers the text export under Logg inn.
        tap("Eksporter")
        tap("Eksporter som tekst")
        XCTAssertTrue(element("Kopier observasjoner").waitForExistence(timeout: 10), "the text export")

        tap("‹ Tilbake")
        XCTAssertTrue(element("Logg inn").waitForExistence(timeout: 10), "back on the export screen")
    }

    private func tap(_ label: String) {
        let e = element(label)
        XCTAssertTrue(e.waitForExistence(timeout: 10), label)
        e.tap()
    }

    /// Compose's iOS accessibility tree exposes texts as static texts or buttons, so match any kind.
    private func element(_ label: String) -> XCUIElement {
        app.descendants(matching: .any)[label].firstMatch
    }
}
