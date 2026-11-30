import XCTest
import UIKit
import SwiftUI
@testable import InkflowNative

@MainActor
final class TextPageLayoutTests: XCTestCase {
    private let portrait = CGSize(width: 280, height: 340)
    private let font = UIFont.systemFont(ofSize: 20)

    private func assertCoverage(_ text: String, layout: TextPageLayout, file: StaticString = #filePath, line: UInt = #line) {
        let source = text as NSString
        var cursor = 0
        var reconstructed = ""
        for range in layout.ranges {
            XCTAssertEqual(range.location, cursor, file: file, line: line)
            if source.length > 0 { XCTAssertGreaterThan(range.length, 0, file: file, line: line) }
            XCTAssertEqual(TextPageLayout.clusterBoundary(atOrBefore: range.location, in: source), range.location, file: file, line: line)
            XCTAssertEqual(TextPageLayout.clusterBoundary(atOrBefore: NSMaxRange(range), in: source), NSMaxRange(range), file: file, line: line)
            reconstructed += source.substring(with: range)
            cursor = NSMaxRange(range)
        }
        XCTAssertEqual(cursor, source.length, file: file, line: line)
        XCTAssertEqual(reconstructed, text, file: file, line: line)
    }

    private func raster(width: Int = 280, height: Int = 900, hash: String = "fixture") throws -> EpubRaster {
        let context = try XCTUnwrap(CGContext(data: nil, width: width, height: height, bitsPerComponent: 8,
            bytesPerRow: width * 4, space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        context.setFillColor(UIColor.systemBlue.cgColor); context.fill(CGRect(x: 0, y: 0, width: width, height: height))
        return EpubRaster(image: try XCTUnwrap(context.makeImage()), hash: hash, path: "fixture.png")
    }

    func testNativeIllustrationsRenderAndFitWithoutLosingUTF16AcrossReflow() throws {
        let text = String(repeating: "Before 中文 👩‍💻 é words. ", count: 20) + "\n\n\u{fffc} Caption\n\n" + String(repeating: "After words. ", count: 50)
        let offset = (text as NSString).range(of: "\u{fffc}").location
        let illustrations = [EpubIllustration(offset: offset, raster: try raster())]
        for size in [portrait, CGSize(width: 500, height: 210)] {
            for font in [font, UIFont.systemFont(ofSize: 32)] {
                let attributed = EpubAttributedText.make(text, illustrations: illustrations, size: size, font: font)
                XCTAssertEqual(attributed.string, text)
                let layout = TextPageLayout.paginate(attributed, size: size)
                assertCoverage(text, layout: layout)
                let imagePage = layout.pageIndex(containing: offset)
                var imageCount = 0
                for (index, range) in layout.ranges.enumerated() {
                    let view = UITextView(usingTextLayoutManager: true)
                    view.frame = CGRect(origin: .zero, size: size)
                    view.textContainerInset = .zero; view.textContainer.lineFragmentPadding = 0
                    view.attributedText = attributed.attributedSubstring(from: range)
                    view.layoutIfNeeded()
                    view.attributedText.enumerateAttribute(.attachment, in: NSRange(location: 0, length: range.length)) { value, _, _ in
                        if let attachment = value as? NSTextAttachment {
                            imageCount += 1; XCTAssertEqual(index, imagePage)
                            XCTAssertNotNil(attachment.image?.cgImage)
                            XCTAssertLessThanOrEqual(attachment.bounds.width, size.width)
                            XCTAssertLessThan(attachment.bounds.height, size.height)
                            XCTAssertEqual(attachment.bounds.width / attachment.bounds.height, 280.0 / 900.0, accuracy: 0.001)
                        }
                    }
                    let manager = try XCTUnwrap(view.textLayoutManager), content = try XCTUnwrap(manager.textContentManager)
                    manager.enumerateTextLayoutFragments(from: content.documentRange.location, options: [.ensuresLayout]) { fragment in
                        for line in fragment.textLineFragments where line.characterRange.length > 0 {
                            XCTAssertLessThanOrEqual(fragment.layoutFragmentFrame.minY + line.typographicBounds.maxY, size.height + 0.01)
                        }
                        return true
                    }
                }
                XCTAssertEqual(imageCount, 1)
                XCTAssertTrue(NSLocationInRange(offset, layout.ranges[imagePage]))
            }
        }
    }

    func testSwiftUIViewportDoesNotFollowRenderedAttachmentIntrinsicSize() async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let originalWindow = scene.windows.first { $0.isKeyWindow }
        let window = UIWindow(windowScene: scene)
        window.frame = scene.coordinateSpace.bounds
        defer { window.isHidden = true; originalWindow?.makeKeyAndVisible() }
        let text = String(repeating: "Synthetic paragraph 中文 👩‍💻 words.\n", count: 80)
            + "\n\u{fffc} Caption\n" + String(repeating: "Following paragraph.\n", count: 80)
        let offset = (text as NSString).range(of: "\u{fffc}").location
        var callbacks = 0
        var savedAnchor = -1
        let reader = TextKitReader(text: text, fontSize: 20, initialOffset: offset, pageTurn: 0,
            onPage: { _, _, _, anchor in callbacks += 1; savedAnchor = anchor }, onSelection: { _ in },
            illustrations: [EpubIllustration(offset: offset, raster: try raster())])
        window.rootViewController = UIHostingController(rootView: NavigationStack {
            reader.safeAreaInset(edge: .top) { Text("Synthetic reader").padding(8) }
                .safeAreaInset(edge: .bottom) { Text("Page controls").padding(16) }
        })
        window.makeKeyAndVisible()
        func findReader(_ view: UIView) -> PagedTextView? {
            if let view = view as? PagedTextView { return view }
            return view.subviews.lazy.compactMap { findReader($0) }.first
        }
        for _ in 0..<5 {
            window.layoutIfNeeded()
            try await Task.sleep(for: .milliseconds(100))
        }
        let view = try XCTUnwrap(findReader(window))
        XCTAssertEqual(view.bounds.width, window.bounds.width, accuracy: 1,
            "The page must fill the proposed viewport rather than shrink to its attachment")
        XCTAssertGreaterThan(view.bounds.height, 100)
        XCTAssertFalse(view.attributedText.string.isEmpty)
        XCTAssertTrue(view.attributedText.string.contains("\u{fffc}"))
        XCTAssertEqual(savedAnchor, offset)
        XCTAssertGreaterThan(callbacks, 0)
        XCTAssertLessThanOrEqual(callbacks, 3, "Identical layout passes must settle without repagination feedback")
    }

    func testImageResourceChangeInvalidatesSameTextAndCoalescesStaleCallbacks() async throws {
        let text = "\u{fffc} Caption 👩‍💻"
        var callbacks = 0
        let latest = expectation(description: "only updated resource publishes")
        var reader = TextKitReader(text: text, fontSize: 20, initialOffset: 0, pageTurn: 0,
            onPage: { _, _, _, anchor in callbacks += 1; XCTAssertEqual(anchor, 0); latest.fulfill() }, onSelection: { _ in },
            illustrations: [EpubIllustration(offset: 0, raster: try raster(width: 40, height: 80, hash: "one"))])
        let coordinator = reader.makeCoordinator(), view = PagedTextView(usingTextLayoutManager: true)
        view.frame = CGRect(origin: .zero, size: portrait); view.textContainerInset = .zero; view.textContainer.lineFragmentPadding = 0
        coordinator.update(view)
        reader.illustrations = [EpubIllustration(offset: 0, raster: try raster(width: 60, height: 90, hash: "two"))]
        coordinator.parent = reader; coordinator.update(view)
        await fulfillment(of: [latest], timeout: 2)
        XCTAssertEqual(callbacks, 1)
        let attachment = try XCTUnwrap(view.attributedText.attribute(.attachment, at: 0, effectiveRange: nil) as? NSTextAttachment)
        XCTAssertEqual(attachment.image?.cgImage?.width, 60)
        XCTAssertEqual(attachment.image?.cgImage?.height, 90)
        XCTAssertEqual(view.attributedText.string, text)
    }

    func testMixedUnicodeAndParagraphFixturesHaveLosslessClusterBoundaries() {
        let fixtures = [
            String(repeating: "中文段落，日本語、한국어。 English words wrap naturally.\n", count: 70),
            String(repeating: "👨‍👩‍👧‍👦 🇨🇳 👍🏽 e\u{301} क्‍ष 👩🏽‍💻\r\n\r\n", count: 100),
            String(repeating: "longUnbrokenWordWithoutSpaces", count: 400),
            "\n\n" + String(repeating: "Paragraph\r\n\r\n", count: 100) + "\n"
        ]
        for text in fixtures {
            let layout = TextPageLayout.paginate(text, size: portrait, font: font)
            XCTAssertGreaterThan(layout.ranges.count, 1)
            assertCoverage(text, layout: layout)
        }
    }

    func testEmptyAndUndersizedContainerStillTerminateWithoutSplittingEmoji() {
        assertCoverage("", layout: TextPageLayout.paginate("", size: portrait, font: font))
        let text = "👨‍👩‍👧‍👦e\u{301}\r\n🇨🇳"
        let layout = TextPageLayout.paginate(text, size: CGSize(width: 1, height: 1), font: font)
        assertCoverage(text, layout: layout)
        XCTAssertEqual(layout.ranges.count, text.count)
    }

    func testContainerAndFontChangesUseMeasuredLayout() {
        let text = String(repeating: "Words 中文 words — a measured line of text.\n", count: 100)
        let normal = TextPageLayout.paginate(text, size: portrait, font: font)
        let taller = TextPageLayout.paginate(text, size: CGSize(width: portrait.width, height: portrait.height * 2), font: font)
        let larger = TextPageLayout.paginate(text, size: portrait, font: .systemFont(ofSize: 32))
        XCTAssertLessThan(taller.ranges.count, normal.ranges.count)
        XCTAssertGreaterThan(larger.ranges.count, normal.ranges.count)
        for layout in [normal, taller, larger] { assertCoverage(text, layout: layout) }
    }

    func testRenderedPageLinesFitActualTextKit2Container() {
        let text = String(repeating: "中文 👩🏽‍💻 e\u{301} words and wrapping.\nSecond paragraph.\n\n", count: 40)
        let layout = TextPageLayout.paginate(text, size: portrait, font: font)
        for range in layout.ranges {
            // Independently render each measured substring through the same UIKit view used by the reader.
            let view = UITextView(usingTextLayoutManager: true)
            view.frame = CGRect(origin: .zero, size: portrait)
            view.textContainerInset = .zero
            view.textContainer.lineFragmentPadding = 0
            view.font = font
            view.text = (text as NSString).substring(with: range)
            view.layoutIfNeeded()
            let manager = view.textLayoutManager!
            let content = manager.textContentManager!
            manager.enumerateTextLayoutFragments(from: content.documentRange.location, options: [.ensuresLayout]) { fragment in
                for line in fragment.textLineFragments where line.characterRange.length > 0 {
                    XCTAssertLessThanOrEqual(fragment.layoutFragmentFrame.minY + line.typographicBounds.maxY, self.portrait.height + 0.01)
                }
                return true
            }
        }
    }

    func testAnchorLookupIncludesBoundaryAndEndOfBook() {
        let layout = TextPageLayout(ranges: [NSRange(location: 0, length: 7), NSRange(location: 7, length: 5)])
        XCTAssertEqual(layout.pageIndex(containing: 0), 0)
        XCTAssertEqual(layout.pageIndex(containing: 6), 0)
        XCTAssertEqual(layout.pageIndex(containing: 7), 1)
        XCTAssertEqual(layout.pageIndex(containing: 12), 1)
        XCTAssertEqual(layout.pageIndex(containing: Int.max), 1)
    }

    func testResizeFontAndNavigationPreserveResumeAnchorAndGlobalSelection() async {
        let text = String(repeating: "A paragraph 中文 👩🏽‍💻 with some words.\n", count: 100)
        let anchor = TextPageLayout.clusterBoundary(atOrBefore: 1873, in: text as NSString)
        var reportedRange = NSRange(location: 0, length: 0)
        var reportedAnchor = -1
        var selected = NSRange(location: 0, length: 0)
        var callback = expectation(description: "initial layout")
        var reader = TextKitReader(text: text, fontSize: 20, initialOffset: anchor, pageTurn: 0,
            onPage: { range, _, _, saved in reportedRange = range; reportedAnchor = saved; callback.fulfill() },
            onSelection: { selected = $0 })
        let coordinator = reader.makeCoordinator()
        let view = PagedTextView(usingTextLayoutManager: true)
        view.textContainerInset = .zero
        view.textContainer.lineFragmentPadding = 0
        view.frame = CGRect(origin: .zero, size: portrait)
        coordinator.update(view)
        await fulfillment(of: [callback], timeout: 2)
        XCTAssertEqual(reportedAnchor, anchor)
        XCTAssertTrue(NSLocationInRange(anchor, reportedRange))
        callback = expectation(description: "rotation and font layout")
        reader = TextKitReader(text: text, fontSize: 30, initialOffset: anchor, pageTurn: 0,
            onPage: reader.onPage, onSelection: reader.onSelection)
        coordinator.parent = reader
        view.frame.size = CGSize(width: 500, height: 220)
        coordinator.update(view)
        await fulfillment(of: [callback], timeout: 2)
        XCTAssertEqual(reportedAnchor, anchor, "Repagination must persist the original reading offset, not the new page start")
        XCTAssertTrue(NSLocationInRange(anchor, reportedRange))
        callback = expectation(description: "explicit next page")
        reader = TextKitReader(text: text, fontSize: 30, initialOffset: anchor, pageTurn: 1,
            onPage: reader.onPage, onSelection: reader.onSelection)
        coordinator.parent = reader
        let previousRange = reportedRange
        let priorEnd = NSMaxRange(reportedRange)
        coordinator.update(view)
        await fulfillment(of: [callback], timeout: 2)
        XCTAssertEqual(reportedRange.location, priorEnd)
        XCTAssertEqual(reportedAnchor, priorEnd)
        XCTAssertEqual(selected.length, 0, "Navigation clears a stale selection")
        view.selectedRange = NSRange(location: 0, length: 1)
        coordinator.textViewDidChangeSelection(view)
        // Delegate callbacks publish asynchronously to avoid mutating SwiftUI state during layout.
        await Task.yield()
        let selectionPublished = expectation(description: "selection published")
        DispatchQueue.main.async { selectionPublished.fulfill() }
        await fulfillment(of: [selectionPublished], timeout: 2)
        XCTAssertEqual(selected, NSRange(location: reportedRange.location, length: 1))
        callback = expectation(description: "explicit previous page")
        reader = TextKitReader(text: text, fontSize: 30, initialOffset: anchor, pageTurn: 0,
            onPage: reader.onPage, onSelection: reader.onSelection)
        coordinator.parent = reader
        coordinator.update(view)
        await fulfillment(of: [callback], timeout: 2)
        XCTAssertEqual(reportedRange, previousRange)
        XCTAssertEqual(reportedAnchor, previousRange.location)
        XCTAssertEqual(selected.length, 0)
    }

    func testExistingLibraryPersistsAnchorAcrossNewContainerAndReload() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let text = String(repeating: "书本 e\u{301} 👩🏽‍💻 words.\n", count: 100)
        let file = directory.appendingPathComponent("fixture.txt")
        try text.write(to: file, atomically: true, encoding: .utf8)
        let libraryURL = directory.appendingPathComponent("library")
        let store = LibraryStore(directory: libraryURL)
        let book = try store.importFile(file)
        let anchor = TextPageLayout.clusterBoundary(atOrBefore: 1201, in: text as NSString)
        let layout = TextPageLayout.paginate(text, size: portrait, font: font)
        let range = layout.ranges[layout.pageIndex(containing: anchor)]
        store.updatePosition(id: book.id, progress: Double(NSMaxRange(range)) / Double(text.utf16.count), textOffset: anchor)
        store.flush()
        let restored = LibraryStore(directory: libraryURL).books.first!
        XCTAssertEqual(restored.textOffset, anchor)
        let resized = TextPageLayout.paginate(text, size: CGSize(width: 500, height: 220), font: .systemFont(ofSize: 30))
        XCTAssertTrue(NSLocationInRange(restored.textOffset, resized.ranges[resized.pageIndex(containing: restored.textOffset)]))
    }
    func testExplicitJumpCoalescesQueuedLayoutAndRetainsAnchorOnReflow() async {
        let source = String(repeating: "Pages 中文 👩‍💻 and words.\n", count: 300)
        var reportedIndex = -1
        var reportedAnchor = -1
        var callback = expectation(description: "only latest queued page callback")
        var reader = TextKitReader(text: source, fontSize: 20, initialOffset: 0, pageTurn: 0,
            onPage: { _, index, _, anchor in reportedIndex = index; reportedAnchor = anchor; callback.fulfill() },
            onSelection: { _ in })
        let coordinator = reader.makeCoordinator()
        let view = PagedTextView(usingTextLayoutManager: true)
        view.textContainerInset = .zero
        view.textContainer.lineFragmentPadding = 0
        view.frame = CGRect(origin: .zero, size: portrait)
        coordinator.update(view)
        reader.requestedPage = ReaderPageRequest(number: 3)
        coordinator.parent = reader
        coordinator.update(view)
        await fulfillment(of: [callback], timeout: 2)
        XCTAssertEqual(reportedIndex, 2)
        let anchor = reportedAnchor
        callback = expectation(description: "reflow preserves explicit jump anchor")
        reader = TextKitReader(text: source, fontSize: 30, initialOffset: 0, pageTurn: 0,
            onPage: reader.onPage, onSelection: reader.onSelection, requestedPage: reader.requestedPage)
        coordinator.parent = reader
        view.frame.size = CGSize(width: 500, height: 220)
        coordinator.update(view)
        await fulfillment(of: [callback], timeout: 2)
        XCTAssertEqual(reportedAnchor, anchor)
        callback = expectation(description: "explicit jump back to first page")
        reader.requestedPage = ReaderPageRequest(number: 1)
        coordinator.parent = reader
        coordinator.update(view)
        await fulfillment(of: [callback], timeout: 2)
        XCTAssertEqual(reportedIndex, 0)
        XCTAssertEqual(reportedAnchor, 0)
    }

}
