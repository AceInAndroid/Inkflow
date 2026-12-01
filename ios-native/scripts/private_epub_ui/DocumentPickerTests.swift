import XCTest

@MainActor
final class DocumentPickerTests: XCTestCase {
    func testImportTextFromOnMyIPhone() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        app.buttons["Library"].tap()
        app.navigationBars.buttons["Import"].tap()

        let browse = app.buttons["Browse"].firstMatch
        XCTAssertTrue(browse.waitForExistence(timeout: 10), app.debugDescription)
        browse.tap()
        let local = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", "On My iPhone")).firstMatch
        XCTAssertTrue(local.waitForExistence(timeout: 5), app.debugDescription)
        local.tap()
        let file = app.cells.containing(NSPredicate(format: "label BEGINSWITH %@", "InkflowPickerSample")).firstMatch
        XCTAssertTrue(file.waitForExistence(timeout: 10), app.debugDescription)
        file.tap()
        let open = app.buttons["Open"].firstMatch
        if open.exists && open.isHittable { open.tap() }

        XCTAssertTrue(app.staticTexts["Imported"].waitForExistence(timeout: 10), app.debugDescription)
        XCTAssertTrue(app.staticTexts["InkflowPickerSample.txt"].exists)
        app.buttons["Start reading"].tap()
        let page = app.textViews.matching(NSPredicate(format: "value == %@", "A synthetic page selected in Files.")).firstMatch
        XCTAssertTrue(page.waitForExistence(timeout: 10), app.debugDescription)
        XCTAssertTrue(page.isHittable)
    }
}
