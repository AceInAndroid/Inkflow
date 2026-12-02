import XCTest
import UIKit

/// Exercises Files' real document handoff. No direct URL injection, seeded library or private book.
@MainActor
final class ExternalDocumentTests: XCTestCase {
    func testFilesExternalTXTColdOpenReadingProtectionDuplicateAndRelaunch() throws {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        XCTAssertTrue(app.buttons["Library"].exists || app.staticTexts["Library"].exists)
        app.terminate()

        try sendFromFiles("InkflowExternalPages", to: app)
        XCTAssertTrue(app.staticTexts["Imported"].waitForExistence(timeout: 10), app.debugDescription)
        XCTAssertTrue(app.staticTexts["InkflowExternalPages.txt"].exists)
        XCTAssertFalse(app.buttons["Close reader"].exists, "Receiving a document must not implicitly open it")
        attach(app, "External TXT cold handoff results")
        app.buttons["Start reading"].firstMatch.tap()
        let reader = app.textViews.firstMatch
        XCTAssertTrue(reader.waitForExistence(timeout: 10), app.debugDescription)
        let initial = try XCTUnwrap(reader.value as? String)
        XCTAssertFalse(initial.isEmpty)
        var advanced = initial
        for _ in 0..<2 {
            XCTAssertTrue(app.buttons["Next page"].isEnabled)
            app.buttons["Next page"].tap()
            let changed = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value != %@", advanced), object: reader)
            XCTAssertEqual(XCTWaiter.wait(for: [changed], timeout: 5), .completed)
            advanced = try XCTUnwrap(reader.value as? String)
        }
        XCTAssertNotEqual(initial, advanced)
        let position = try currentPage(in: app)
        XCTAssertEqual(position, 3)
        attach(app, "External TXT real page three")

        // The second handoff arrives while a real reader is backgrounded. Its response
        // must preserve that reader, then remain available after the reader is closed.
        try sendFromFiles("InkflowExternalSecond", to: app)
        XCTAssertTrue(app.buttons["Close reader"].waitForExistence(timeout: 10), app.debugDescription)
        XCTAssertTrue(app.buttons["Close reader"].isHittable, "The original reader must be in the foreground, not in another scene: " + app.debugDescription)
        XCTAssertEqual(app.textViews.firstMatch.value as? String, advanced)
        XCTAssertEqual(try currentPage(in: app), position)
        attach(app, "Second external TXT preserves active reading")
        app.buttons["Close reader"].tap()
        XCTAssertTrue(app.staticTexts["InkflowExternalSecond.txt"].waitForExistence(timeout: 10), app.debugDescription)
        app.buttons["Dismiss results"].tap()

        try sendFromFiles("InkflowExternalPages", to: app)
        XCTAssertTrue(app.staticTexts["Already in Library"].waitForExistence(timeout: 10), app.debugDescription)
        XCTAssertFalse(app.buttons["Close reader"].exists)
        app.buttons["Start reading"].firstMatch.tap()
        XCTAssertTrue(app.textViews.firstMatch.waitForExistence(timeout: 10))
        XCTAssertEqual(app.textViews.firstMatch.value as? String, advanced)
        XCTAssertEqual(try currentPage(in: app), position)
        app.buttons["Close reader"].tap()
        app.buttons["Dismiss results"].tap()
        XCTAssertEqual(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "InkflowExternalPages,")).count, 1)
        app.terminate()
        app.launch()
        openLibrary(in: app)
        let book = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "InkflowExternalPages,")).firstMatch
        XCTAssertTrue(book.waitForExistence(timeout: 10), app.debugDescription)
        book.tap()
        XCTAssertTrue(app.textViews.firstMatch.waitForExistence(timeout: 10))
        XCTAssertEqual(app.textViews.firstMatch.value as? String, advanced)
        XCTAssertEqual(try currentPage(in: app), position)
        let evidence: [String: Any] = ["fixture": "InkflowExternalPages.txt", "page": position,
            "initialText": initial, "advancedAndRestoredText": advanced,
            "realFilesHandoffs": 3, "readerPreservedOnSecondHandoff": true]
        let data = try JSONSerialization.data(withJSONObject: evidence, options: [.sortedKeys, .prettyPrinted])
        let attachment = XCTAttachment(data: data, uniformTypeIdentifier: "public.json")
        attachment.name = "External TXT reading restoration evidence"
        attachment.lifetime = .keepAlways
        add(attachment)
        attach(app, "External TXT process relaunch exact visible page")
        app.buttons["Close reader"].tap()
    }

    private func sendFromFiles(_ name: String, to app: XCUIApplication) throws {
        let files = XCUIApplication(bundleIdentifier: "com.apple.DocumentsApp")
        files.launch()
        // Files restores its Quick Look preview after returning from an app copy.
        // Dismiss that preview before selecting another document in the browser.
        let closePreview = files.buttons["QLOverlayDoneButtonAccessibilityIdentifier"].firstMatch
        if closePreview.waitForExistence(timeout: 2), closePreview.isHittable { closePreview.tap() }
        let localName = UIDevice.current.userInterfaceIdiom == .pad ? "On My iPad" : "On My iPhone"
        let local = files.descendants(matching: .any).matching(NSPredicate(format: "label == %@", localName)).firstMatch
        if !local.waitForExistence(timeout: 3) {
            let browse = files.buttons["Browse"].firstMatch
            if browse.waitForExistence(timeout: 3) { browse.tap() }
        }
        if local.waitForExistence(timeout: 3), local.isHittable { local.tap() }
        let file = files.cells.containing(NSPredicate(format: "label BEGINSWITH %@", name)).firstMatch
        XCTAssertTrue(file.waitForExistence(timeout: 10), files.debugDescription)
        XCTAssertTrue(file.isHittable, files.debugDescription)
        // Open the actual local file. The system may choose a registered viewer or
        // Quick Look; Quick Look's Share action avoids a persistent context-menu animation.
        file.tap()
        if app.wait(for: .runningForeground, timeout: 2) {
            attach(app, "Files direct registered TXT handoff \(name)")
            return
        }
        let share = files.buttons["Share"].firstMatch
        XCTAssertTrue(share.waitForExistence(timeout: 5), files.debugDescription)
        share.tap()
        attach(files, "Files share sheet \(name)")
        let target = files.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", "Inkflow TXT C8CBEA1D")).firstMatch
        let destinations = files.collectionViews["activityCollectionView"].scrollViews
            .containing(.cell, identifier: "shareCell").firstMatch
        for _ in 0..<12 {
            if target.exists && target.isHittable { break }
            XCTAssertTrue(destinations.waitForExistence(timeout: 3), files.debugDescription)
            destinations.swipeLeft()
        }
        XCTAssertTrue(target.exists && target.isHittable, files.debugDescription)
        attach(files, "Files registered TXT destination \(name)")
        // Tap the observed activity icon itself; Share cells include a label/gap
        // whose geometric midpoint is not consistently an activation target.
        let activityIcon = target.images["activityImageView"].firstMatch
        XCTAssertTrue(activityIcon.exists && activityIcon.isHittable, files.debugDescription)
        activityIcon.tap()
        XCTAssertTrue(app.wait(for: .runningForeground, timeout: 10), files.debugDescription)
    }

    private func openLibrary(in app: XCUIApplication) {
        let sidebar = app.staticTexts["Library"].firstMatch
        if sidebar.exists { sidebar.tap() } else { app.buttons["Library"].tap() }
    }

    private func currentPage(in app: XCUIApplication) throws -> Int {
        app.navigationBars.buttons["Go to page"].tap()
        let dialog = app.alerts["Go to page"]
        XCTAssertTrue(dialog.waitForExistence(timeout: 5), app.debugDescription)
        let page = try XCTUnwrap(Int(try XCTUnwrap(dialog.textFields.firstMatch.value as? String)))
        dialog.buttons["Cancel"].tap()
        return page
    }

    private func attach(_ app: XCUIApplication, _ name: String) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
