import XCTest
import CryptoKit

/// Drives the unchanged app UI; canonical text stays in the private local oracle.
@MainActor
final class PrivateEPUBUITests: XCTestCase {
    func testRenderedNavigationAndProcessRelaunch() async throws {
        continueAfterFailure = false
        let environment = ProcessInfo.processInfo.environment
        let bundleID = try XCTUnwrap(environment["INKFLOW_VALIDATION_BUNDLE_ID"])
        let suppliedDocuments = URL(fileURLWithPath: try XCTUnwrap(environment["INKFLOW_VALIDATION_DOCUMENTS"]))
        // XCTest can reinstall the app and migrate its data container before launching this runner.
        // Resolve the current simulator container by its isolated identity, never a stale UUID.
        let containers = suppliedDocuments.deletingLastPathComponent().deletingLastPathComponent()
        func documents() throws -> URL {
            let candidates = try FileManager.default.contentsOfDirectory(at: containers, includingPropertiesForKeys: nil)
            let container = try XCTUnwrap(candidates.first { directory in
                guard let data = try? Data(contentsOf: directory.appendingPathComponent(".com.apple.mobile_container_manager.metadata.plist")),
                      let metadata = try? PropertyListSerialization.propertyList(from: data, format: nil) as? [String: Any] else { return false }
                return metadata["MCMMetadataIdentifier"] as? String == bundleID
            }, "Current isolated simulator data container")
            return container.appendingPathComponent("Documents")
        }
        let oracle = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: documents().appendingPathComponent("private-oracle.json"))) as? [String: Any])
        let chapters = try XCTUnwrap(oracle["chapters"] as? [[String: Any]])
        func position() throws -> [String: Any] {
            let indexURL = try documents().appendingPathComponent("NativeLibrary/library.json")
            let books = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: indexURL)) as? [[String: Any]])
            return try XCTUnwrap(books.first?["epubPosition"] as? [String: Any])
        }
        func digest(_ text: String) -> String { SHA256.hash(data: Data(text.utf8)).map { String(format: "%02x", $0) }.joined() }
        let app = XCUIApplication(bundleIdentifier: bundleID)
        app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        func openBook() throws -> XCUIElement {
            let book = app.scrollViews.buttons.firstMatch
            XCTAssertTrue(book.waitForExistence(timeout: 15), "Seeded Library shelf must be visible")
            book.tap()
            let page = app.textViews.firstMatch
            XCTAssertTrue(page.waitForExistence(timeout: 20), "Production reader must open")
            return page
        }
        func assertSource(_ page: XCUIElement, _ saved: [String: Any]) throws -> String {
            let ordinal = try XCTUnwrap(saved["spineOrdinal"] as? Int)
            XCTAssertTrue(chapters.indices.contains(ordinal), "Saved spine exists")
            let chapter = chapters[ordinal]
            XCTAssertTrue(saved["chapterHash"] as? String == chapter["hash"] as? String, "Saved chapter digest matches canonical source")
            XCTAssertTrue(saved["path"] as? String == chapter["path"] as? String, "Saved path matches canonical source")
            XCTAssertTrue(saved["projectionVersion"] as? Int == 2, "Canonical projection v2")
            XCTAssertTrue(saved["archiveHash"] as? String == "db667ee3625a0a78667fefa0d5435d4bfec520b1182fae37ce166226166e7f76", "Saved archive identity")
            let source = try XCTUnwrap(chapter["text"] as? String) as NSString
            let visible = try XCTUnwrap(page.value as? String)
            let offset = try XCTUnwrap(saved["utf16Offset"] as? Int)
            XCTAssertTrue(!visible.isEmpty && page.isHittable && page.frame.width > 200 && page.frame.height > 100, "Visible interactive reader geometry")
            // A page may contain repeated text; search all occurrences for the exact saved source anchor.
            var cursor = 0
            var containsAnchor = false
            while cursor <= source.length {
                let range = source.range(of: visible, range: NSRange(location: cursor, length: source.length - cursor))
                if range.location == NSNotFound { break }
                if NSLocationInRange(offset, range) { containsAnchor = true; break }
                cursor = range.location + max(1, range.length)
            }
            XCTAssertTrue(containsAnchor, "Actual accessibility text is an exact canonical slice containing the saved UTF-16 anchor")
            return visible
        }
        app.launch()
        var page = try openBook()
        // Wait for the reader's asynchronous first-page callback and debounced persistence.
        try await Task.sleep(for: .seconds(1))
        _ = try assertSource(page, position())
        try app.screenshot().pngRepresentation.write(to: documents().appendingPathComponent("private-ui-initial.png"), options: .atomic)
        let initial = try position()
        var navigated = initial
        for _ in 0..<12 {
            app.buttons["Next page"].tap()
            try await Task.sleep(for: .milliseconds(800))
            navigated = try position()
            if (navigated["utf16Offset"] as? Int ?? 0) > 0 && !NSDictionary(dictionary: navigated).isEqual(to: initial) { break }
        }
        XCTAssertTrue((navigated["utf16Offset"] as? Int ?? 0) > 0 && !NSDictionary(dictionary: navigated).isEqual(to: initial), "UI page navigation saves a new nonzero source anchor")
        let beforeText = try assertSource(page, navigated)
        try app.screenshot().pngRepresentation.write(to: documents().appendingPathComponent("private-ui-before-relaunch.png"), options: .atomic)
        // Background triggers the production flush boundary before the actual termination.
        XCUIDevice.shared.press(.home)
        XCTAssertTrue(app.wait(for: .runningBackground, timeout: 10), "Application entered background")
        app.terminate()
        XCTAssertTrue(app.wait(for: .notRunning, timeout: 10), "Actual application process terminated")
        let saved = try position()
        XCTAssertTrue(NSDictionary(dictionary: saved).isEqual(to: navigated), "Background flush preserves the navigated source anchor")
        app.launch()
        page = try openBook() // The app starts at its shelf; reopening is explicit.
        try await Task.sleep(for: .seconds(1))
        let restored = try position()
        let afterText = try assertSource(page, restored)
        XCTAssertTrue(NSDictionary(dictionary: restored).isEqual(to: saved), "Every saved position field survives process relaunch and explicit reopen")
        XCTAssertTrue(beforeText == afterText, "The same exact canonical page is rendered after relaunch")
        try app.screenshot().pngRepresentation.write(to: documents().appendingPathComponent("private-ui-after-relaunch.png"), options: .atomic)
        let summary: [String: Any] = ["uiNavigation": true, "processTerminated": true, "explicitReopen": true,
            "exactSavedPosition": true, "exactVisiblePage": true, "archiveHash": saved["archiveHash"]!,
            "spineOrdinal": saved["spineOrdinal"]!, "utf16Offset": saved["utf16Offset"]!,
            "chapterHash": saved["chapterHash"]!, "projectionVersion": saved["projectionVersion"]!,
            "visibleUTF16Count": beforeText.utf16.count, "visiblePageSHA256": digest(afterText)]
        try JSONSerialization.data(withJSONObject: summary, options: [.sortedKeys, .prettyPrinted])
            .write(to: documents().appendingPathComponent("validation-ui-summary.json"), options: .atomic)
        app.terminate()
    }
}
