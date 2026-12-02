import XCTest
import UIKit

@MainActor
final class DocumentPickerTests: XCTestCase {
    func testImportTextFromLocalFilesAndRestorePosition() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        // Regular-width iPad navigation exposes a sidebar label, not a tab button.
        let library = app.staticTexts["Library"].firstMatch
        if library.exists {
            library.tap()
        } else {
            app.buttons["Library"].tap()
        }
        app.navigationBars.buttons["Import"].tap()

        let localName = UIDevice.current.userInterfaceIdiom == .pad ? "On My iPad" : "On My iPhone"
        let local = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", localName)).firstMatch
        // The iPad picker may already display its locations sidebar.
        if !local.waitForExistence(timeout: 5) {
            let browse = app.buttons["Browse"].firstMatch
            XCTAssertTrue(browse.waitForExistence(timeout: 10), app.debugDescription)
            browse.tap()
        }
        XCTAssertTrue(local.waitForExistence(timeout: 5), app.debugDescription)
        local.tap()
        let file = app.cells.containing(NSPredicate(format: "label BEGINSWITH %@", "InkflowPickerSample")).firstMatch
        XCTAssertTrue(file.waitForExistence(timeout: 10), app.debugDescription)
        attachScreenshot(of: app, name: "System Files local provider synthetic fixture")
        file.tap()
        let open = app.buttons["Open"].firstMatch
        if open.exists && open.isHittable { open.tap() }

        XCTAssertTrue(app.staticTexts["Imported"].waitForExistence(timeout: 10), app.debugDescription)
        XCTAssertTrue(app.staticTexts["InkflowPickerSample.txt"].exists)
        attachScreenshot(of: app, name: "Files selection imported into Library")
        app.buttons["Start reading"].tap()
        let page = app.textViews.matching(NSPredicate(format: "value == %@", "A synthetic page selected in Files.")).firstMatch
        XCTAssertTrue(page.waitForExistence(timeout: 10), app.debugDescription)
        XCTAssertTrue(page.isHittable)
        assertSinglePagePosition(in: app)
        attachScreenshot(of: app, name: "Imported synthetic TXT reader at page 1")

        // Closing flushes through the production reader/library boundary. Relaunch
        // then opens the persisted library book without another picker import.
        app.buttons["Close reader"].tap()
        XCTAssertTrue(app.staticTexts["InkflowPickerSample.txt"].waitForExistence(timeout: 5))
        app.terminate()
        app.launch()
        let libraryAfterRelaunch = app.staticTexts["Library"].firstMatch
        if libraryAfterRelaunch.exists {
            libraryAfterRelaunch.tap()
        } else {
            app.buttons["Library"].tap()
        }
        let book = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "InkflowPickerSample")).firstMatch
        XCTAssertTrue(book.waitForExistence(timeout: 10), app.debugDescription)
        book.tap()
        XCTAssertTrue(page.waitForExistence(timeout: 10), app.debugDescription)
        XCTAssertTrue(page.isHittable)
        assertSinglePagePosition(in: app)
        attachScreenshot(of: app, name: "Persisted synthetic TXT reader after relaunch")
        app.buttons["Close reader"].tap()
    }

    func testImportMultipageTextFromLocalFilesAndRestoreNonzeroPosition() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        openLibrary(in: app)
        selectLocalFixture("InkflowPickerMultiPage", in: app)

        XCTAssertTrue(app.staticTexts["Imported"].waitForExistence(timeout: 10), app.debugDescription)
        XCTAssertTrue(app.staticTexts["InkflowPickerMultiPage.txt"].exists)
        attachScreenshot(of: app, name: "Multipage Files selection imported into Library")
        app.buttons["Start reading"].tap()
        let reader = app.textViews.firstMatch
        XCTAssertTrue(reader.waitForExistence(timeout: 10), app.debugDescription)
        XCTAssertTrue(reader.isHittable)
        let initialText = try XCTUnwrap(reader.value as? String)
        XCTAssertTrue(initialText.hasPrefix("Inkflow synthetic paragraph 001."))
        let initialPosition = try readPagePosition(in: app)
        XCTAssertEqual(initialPosition.page, 1)
        XCTAssertGreaterThan(initialPosition.count, 3)
        XCTAssertFalse(app.buttons["Previous page"].isEnabled)
        XCTAssertTrue(app.buttons["Next page"].isEnabled)
        try attachPosition(initialPosition, text: initialText, stage: "initial", in: app)

        var previousText = initialText
        var advancedPosition = initialPosition
        // Exercise real user Next actions, never a seeded anchor or a page jump.
        for expectedPage in 2...3 {
            app.buttons["Next page"].tap()
            let changed = XCTNSPredicateExpectation(
                predicate: NSPredicate(format: "value != %@", previousText), object: reader)
            XCTAssertEqual(XCTWaiter.wait(for: [changed], timeout: 5), .completed)
            XCTAssertTrue(reader.isHittable)
            let visible = try XCTUnwrap(reader.value as? String)
            XCTAssertFalse(visible.isEmpty)
            XCTAssertNotEqual(visible, previousText)
            advancedPosition = try readPagePosition(in: app)
            XCTAssertEqual(advancedPosition.page, expectedPage)
            XCTAssertEqual(advancedPosition.count, initialPosition.count)
            previousText = visible
        }
        let advancedText = previousText
        XCTAssertNotEqual(advancedText, initialText)
        XCTAssertTrue(app.buttons["Previous page"].isEnabled)
        XCTAssertTrue(app.buttons["Next page"].isEnabled)
        try attachPosition(advancedPosition, text: advancedText, stage: "advanced", in: app)
        app.buttons["Close reader"].tap()
        XCTAssertTrue(app.staticTexts["InkflowPickerMultiPage.txt"].waitForExistence(timeout: 5))
        app.terminate()
        app.launch()
        openLibrary(in: app)
        let book = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "InkflowPickerMultiPage,")).firstMatch
        XCTAssertTrue(book.waitForExistence(timeout: 10), app.debugDescription)
        book.tap()
        let restoredReader = app.textViews.firstMatch
        XCTAssertTrue(restoredReader.waitForExistence(timeout: 10), app.debugDescription)
        XCTAssertTrue(restoredReader.isHittable)
        let restoredText = try XCTUnwrap(restoredReader.value as? String)
        XCTAssertEqual(restoredText, advancedText)
        let restoredPosition = try readPagePosition(in: app)
        XCTAssertEqual(restoredPosition, advancedPosition)
        XCTAssertTrue(app.buttons["Previous page"].isEnabled)
        XCTAssertTrue(app.buttons["Next page"].isEnabled)
        try attachPosition(restoredPosition, text: restoredText, stage: "restored", in: app)
        app.buttons["Close reader"].tap()
    }

    private func openLibrary(in app: XCUIApplication) {
        let sidebar = app.staticTexts["Library"].firstMatch
        if sidebar.exists { sidebar.tap() } else { app.buttons["Library"].tap() }
    }

    private func selectLocalFixture(_ name: String, in app: XCUIApplication) {
        app.navigationBars.buttons["Import"].tap()
        let localName = UIDevice.current.userInterfaceIdiom == .pad ? "On My iPad" : "On My iPhone"
        let local = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", localName)).firstMatch
        if !local.waitForExistence(timeout: 5) {
            let browse = app.buttons["Browse"].firstMatch
            XCTAssertTrue(browse.waitForExistence(timeout: 10), app.debugDescription)
            browse.tap()
        }
        XCTAssertTrue(local.waitForExistence(timeout: 5), app.debugDescription)
        local.tap()
        let file = app.cells.containing(NSPredicate(format: "label BEGINSWITH %@", name)).firstMatch
        XCTAssertTrue(file.waitForExistence(timeout: 10), app.debugDescription)
        attachScreenshot(of: app, name: "System Files local provider multipage fixture")
        file.tap()
        let open = app.buttons["Open"].firstMatch
        if open.exists && open.isHittable { open.tap() }
    }

    private struct PagePosition: Equatable {
        let page: Int
        let count: Int
        let bounds: String
    }

    private func readPagePosition(in app: XCUIApplication) throws -> PagePosition {
        XCTAssertTrue(app.staticTexts["Text page"].waitForExistence(timeout: 5), app.debugDescription)
        app.navigationBars.buttons["Go to page"].tap()
        let jump = app.alerts["Go to page"]
        XCTAssertTrue(jump.waitForExistence(timeout: 5), app.debugDescription)
        let pageText = try XCTUnwrap(jump.textFields.firstMatch.value as? String)
        let page = try XCTUnwrap(Int(pageText))
        let bounds = jump.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "1 – ")).firstMatch
        XCTAssertTrue(bounds.exists, app.debugDescription)
        let label = bounds.label
        let count = try XCTUnwrap(Int(label.replacingOccurrences(of: "1 – ", with: "")))
        jump.buttons["Cancel"].tap()
        return PagePosition(page: page, count: count, bounds: label)
    }

    private func attachPosition(_ position: PagePosition, text: String, stage: String, in app: XCUIApplication) throws {
        let evidence: [String: Any] = ["fixture": "InkflowPickerMultiPage.txt", "stage": stage,
            "page": position.page, "pageCount": position.count, "jumpBoundsLabel": position.bounds,
            "visibleText": text, "previousEnabled": app.buttons["Previous page"].isEnabled,
            "nextEnabled": app.buttons["Next page"].isEnabled]
        let json = try JSONSerialization.data(withJSONObject: evidence, options: [.sortedKeys, .prettyPrinted])
        let attachment = XCTAttachment(data: json, uniformTypeIdentifier: "public.json")
        attachment.name = "Synthetic multipage position \(stage)"
        attachment.lifetime = .keepAlways
        add(attachment)
        attachScreenshot(of: app, name: "Synthetic multipage reader \(stage)")
    }

    private func assertSinglePagePosition(in app: XCUIApplication) {
        let counter = app.staticTexts["Text page"]
        XCTAssertTrue(counter.waitForExistence(timeout: 5), app.debugDescription)
        XCTAssertFalse(app.buttons["Previous page"].isEnabled)
        XCTAssertFalse(app.buttons["Next page"].isEnabled)
        // The counter has a custom accessibility label. The production jump UI
        // exposes its current page and actual page-count bounds as separate values.
        app.navigationBars.buttons["Go to page"].tap()
        let jump = app.alerts["Go to page"]
        XCTAssertTrue(jump.waitForExistence(timeout: 5), app.debugDescription)
        XCTAssertEqual(jump.textFields.firstMatch.value as? String, "1")
        XCTAssertTrue(jump.staticTexts["1 – 1"].exists)
        jump.buttons["Cancel"].tap()
    }

    private func attachScreenshot(of app: XCUIApplication, name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
