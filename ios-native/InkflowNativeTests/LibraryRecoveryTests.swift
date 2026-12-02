import XCTest
import PDFKit
import CoreGraphics
@testable import InkflowNative

@MainActor
final class LibraryRecoveryTests: XCTestCase {
    private var directory: URL!
    override func setUp() {
        super.setUp()
        directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try! FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    }
    override func tearDown() { try? FileManager.default.removeItem(at: directory); super.tearDown() }
    private var libraryURL: URL { directory.appendingPathComponent("library") }
    private func source(_ name: String, _ text: String) throws -> URL {
        let url = directory.appendingPathComponent(name)
        try text.write(to: url, atomically: true, encoding: .utf8)
        return url
    }
    private func rewriteIndex(_ change: (inout [[String: Any]]) -> Void) throws -> Data {
        let url = libraryURL.appendingPathComponent("library.json")
        var entries = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [[String: Any]])
        change(&entries)
        let data = try JSONSerialization.data(withJSONObject: entries)
        try data.write(to: url)
        return data
    }

    func testBatchImportContinuesAfterFailuresAndNeverInventsReadingHistory() throws {
        let first = try source("First 原文.txt", "Original 日本語 한국어")
        let empty = try source("Empty.txt", "")
        let second = try source("Second.txt", "Another book")
        let unsupported = try source("Unsupported.epub", "Not supported")
        let store = LibraryStore(directory: libraryURL)
        let result = store.importFiles([first, empty, second, unsupported, first])
        XCTAssertEqual(result.map(\.status), [.imported, .importFailed, .imported, .importFailed, .alreadyImported])
        XCTAssertEqual(result.first?.book?.id, result.last?.book?.id)
        XCTAssertEqual(result[1].fileName, "Empty.txt")
        XCTAssertEqual(result[1].failure?.message(.zhHans), InterfaceText.invalidText.text(.zhHans))
        XCTAssertEqual(result[3].failure?.message(.ko), InterfaceText.unsupported.text(.ko))
        try FileManager.default.removeItem(at: first)
        let restored = LibraryStore(directory: libraryURL)
        XCTAssertEqual(restored.books.count, 2)
        XCTAssertTrue(restored.home.recent.isEmpty)
        XCTAssertEqual(try restored.loadText(for: XCTUnwrap(result[0].book)), "Original 日本語 한국어")
    }

    func testNormalizedAndLegacyDuplicatesRetainIdentityPositionAndFont() throws {
        let first = try source("Original.txt", "Same 中文 👩‍💻")
        let utf16 = directory.appendingPathComponent("Renamed.txt")
        try "Same 中文 👩‍💻".data(using: .utf16)!.write(to: utf16)
        let bom = directory.appendingPathComponent("WithBOM.txt")
        try (Data([0xEF, 0xBB, 0xBF]) + Data("Same 中文 👩‍💻".utf8)).write(to: bom)
        let store = LibraryStore(directory: libraryURL)
        let book = try store.importFile(first)
        store.updatePosition(id: book.id, progress: 0.6, textOffset: 5)
        store.updateFontSize(id: book.id, value: 28)
        _ = try rewriteIndex { $0[0].removeValue(forKey: "contentDigest") }
        let restored = LibraryStore(directory: libraryURL)
        XCTAssertEqual(restored.importFiles([utf16, bom]).map(\.status), [.alreadyImported, .alreadyImported])
        let final = LibraryStore(directory: libraryURL)
        XCTAssertEqual(final.books.count, 1)
        XCTAssertEqual(final.books[0].id, book.id)
        XCTAssertEqual(final.books[0].title, "Original")
        XCTAssertEqual(final.books[0].textOffset, 5)
        XCTAssertEqual(final.books[0].progress, 0.6)
        XCTAssertEqual(final.books[0].readerFontSize, 28)
        XCTAssertNotNil(final.books[0].contentDigest)
    }

    func testExplicitReimportRepairsMissingCopyWithoutLosingPosition() throws {
        let url = try source("Repair.txt", "A saved book")
        let store = LibraryStore(directory: libraryURL)
        let book = try store.importFile(url)
        store.updatePosition(id: book.id, progress: 0.7, textOffset: 4)
        store.updateFontSize(id: book.id, value: 30)
        try FileManager.default.removeItem(at: store.fileURL(for: book))
        XCTAssertThrowsError(try store.loadText(for: book)) { XCTAssertTrue($0 is LibraryError) }
        let reloaded = LibraryStore(directory: libraryURL)
        let result = reloaded.importFiles([url])
        XCTAssertEqual(result[0].status, .restoredFile)
        XCTAssertEqual(result[0].book?.id, book.id)
        XCTAssertEqual(try reloaded.loadText(for: book), "A saved book")
        XCTAssertEqual(reloaded.books[0].textOffset, 4)
        XCTAssertEqual(reloaded.books[0].progress, 0.7)
        XCTAssertEqual(reloaded.books[0].readerFontSize, 30)
    }

    func testDuplicateIDsAndUnsafePathsPreserveIndexAndRejectMutations() throws {
        let url = try source("Safe.txt", "Keep this book")
        let store = LibraryStore(directory: libraryURL)
        let book = try store.importFile(url)
        let valid = try Data(contentsOf: libraryURL.appendingPathComponent("library.json"))
        for duplicateID in [true, false] {
            try valid.write(to: libraryURL.appendingPathComponent("library.json"))
            let original = try rewriteIndex { entries in
                if duplicateID { entries.append(entries[0]) }
                else { entries[0]["fileName"] = "../outside.txt" }
            }
            let broken = LibraryStore(directory: libraryURL)
            XCTAssertTrue(broken.books.isEmpty)
            XCTAssertEqual(broken.error?.message(.ja), InterfaceText.damagedIndex.text(.ja))
            XCTAssertEqual(broken.importFiles([url])[0].status, .importFailed)
            broken.flush()
            XCTAssertEqual(try Data(contentsOf: libraryURL.appendingPathComponent("library.json")), original)
            XCTAssertTrue(FileManager.default.fileExists(atPath: store.fileURL(for: book).path))
        }
    }

    func testFailedIndexWriteRollsBackCopiedFiles() throws {
        let url = try source("Rollback.txt", "Do not lose the source")
        let store = LibraryStore(directory: libraryURL)
        try FileManager.default.createDirectory(at: libraryURL.appendingPathComponent("library.json"), withIntermediateDirectories: true)
        XCTAssertThrowsError(try store.importFile(url))
        XCTAssertTrue(store.books.isEmpty)
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: libraryURL.path), ["library.json"])
        XCTAssertTrue(FileManager.default.fileExists(atPath: url.path))
    }

    func testPersistedBoundsAndRemovalUseOwnedIdentity() throws {
        let url = try source("Bounds.txt", "Never leave the sandbox")
        let store = LibraryStore(directory: libraryURL)
        let book = try store.importFile(url)
        _ = try rewriteIndex { entries in
            entries[0]["progress"] = 7.0; entries[0]["textOffset"] = -20
            entries[0]["pdfPage"] = -1; entries[0]["readerFontSize"] = 100.0
        }
        let restored = LibraryStore(directory: libraryURL)
        XCTAssertEqual(restored.books[0].progress, 1)
        XCTAssertEqual(restored.books[0].textOffset, 0)
        XCTAssertEqual(restored.books[0].pdfPage, 0)
        XCTAssertEqual(restored.books[0].readerFontSize, 36)
        restored.updatePosition(id: book.id, progress: .nan, textOffset: 10)
        restored.updateFontSize(id: book.id, value: .infinity)
        restored.flush()
        XCTAssertEqual(LibraryStore(directory: libraryURL).books[0].textOffset, 0)
        XCTAssertEqual(LibraryStore(directory: libraryURL).books[0].readerFontSize, 36)
        let forged = NativeBook(id: book.id, title: "Foreign", fileName: "../outside.txt", format: .pdf, importedAt: Date())
        restored.remove(forged)
        XCTAssertTrue(restored.books.isEmpty)
        XCTAssertFalse(FileManager.default.fileExists(atPath: restored.fileURL(for: book).path))
    }

    func testPDFImportLoadAndStoredPageUseRealDocument() throws {
        let url = directory.appendingPathComponent("Pages.pdf")
        var rect = CGRect(x: 0, y: 0, width: 120, height: 200)
        let context = try XCTUnwrap(CGContext(url as CFURL, mediaBox: &rect, nil))
        for _ in 0..<3 { context.beginPDFPage(nil); context.fill(rect); context.endPDFPage() }
        context.closePDF()
        let store = LibraryStore(directory: libraryURL)
        let book = try store.importFile(url)
        store.updatePosition(id: book.id, progress: 2.0 / 3, pdfPage: 1)
        store.flush()
        try FileManager.default.removeItem(at: url)
        let restored = LibraryStore(directory: libraryURL)
        let document = try restored.loadPDF(for: book)
        XCTAssertEqual(document.pageCount, 3)
        XCTAssertEqual(restored.books[0].pdfPage, 1)
        XCTAssertEqual(ReadingLocation.pageIndex(restored.books[0].pdfPage, count: document.pageCount), 1)
        XCTAssertThrowsError(try restored.loadText(for: book))
    }
}

final class ReadingLocationTests: XCTestCase {
    func testPageNumbersAcceptDecimalScriptsAndRejectInvalidOrOutOfRangeInput() {
        for input in ["12", " 12\n", "１２", "١٢", "۱۲"] { XCTAssertEqual(ReadingLocation.pageNumber(input, count: 20), 12) }
        for input in ["", "0", "21", "-1", "+1", "1.2", "1e1", "一", "⑫", String(repeating: "9", count: 100)] {
            XCTAssertNil(ReadingLocation.pageNumber(input, count: 20), input)
        }
        XCTAssertNil(ReadingLocation.pageNumber("1", count: 0))
        XCTAssertEqual(ReadingLocation.pageIndex(Int.min, count: 4), 0)
        XCTAssertEqual(ReadingLocation.pageIndex(Int.max, count: 4), 3)
        XCTAssertEqual(ReadingLocation.pageIndex(10, count: 0), 0)
        XCTAssertEqual(ReadingLocation.fontSize(nil), 20)
        XCTAssertEqual(ReadingLocation.fontSize(.nan), 20)
        XCTAssertEqual(ReadingLocation.fontSize(2), 14)
        XCTAssertEqual(ReadingLocation.fontSize(80), 36)
    }

    func testTXTResumeOffsetsClampWithoutSplittingComposedCharacters() {
        let source = "A👩‍💻e\u{301}\r\n🇨🇳Z" as NSString
        let expected = [0, 1, 6, 8, 10, 14, 15]
        for offset in 0...source.length {
            XCTAssertEqual(ReadingLocation.textOffset(offset, in: source), expected.last(where: { $0 <= offset }))
            if offset < source.length {
                XCTAssertEqual(ReadingLocation.nextTextOffset(after: offset, in: source), expected.first(where: { $0 > offset }))
            }
        }
        XCTAssertEqual(ReadingLocation.textOffset(Int.min, in: source), 0)
        XCTAssertEqual(ReadingLocation.textOffset(Int.max, in: source), 15)
        XCTAssertEqual(ReadingLocation.textOffset(100, in: ""), 0)
    }

    func testAppOwnedFailuresResolveInCurrentLanguage() {
        let failure = LibraryFailure(operation: .loadLibraryError, cause: LibraryError.damagedIndex)
        for language in InterfaceLanguage.allCases {
            XCTAssertEqual(failure.message(language), InterfaceText.damagedIndex.text(language))
        }
        XCTAssertNotEqual(failure.message(.en), failure.message(.ko))
    }
}

/// Exercises the same serial import queue used by the picker and onOpenURL.
@MainActor
final class ExternalTXTImportTests: XCTestCase {
    private var directory: URL!
    private var libraryURL: URL { directory.appendingPathComponent("library") }

    override func setUp() {
        super.setUp()
        directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try! FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: directory)
        super.tearDown()
    }

    private func source(_ name: String, _ text: String) throws -> URL {
        let url = directory.appendingPathComponent(name)
        try text.write(to: url, atomically: true, encoding: .utf8)
        return url
    }

    private func waitUntilIdle(_ queue: LibraryImportQueue) async {
        guard queue.isBusy else { return }
        let idle = expectation(description: "All received files consumed and scopes released")
        let observation = queue.$isBusy.sink { if !$0 { idle.fulfill() } }
        await fulfillment(of: [idle], timeout: 10)
        withExtendedLifetime(observation) {}
    }

    func testBusyPickerThenExternalDeliveryRetainsScopesUntilFIFOConsumption() async throws {
        let picker = try source("Picker.txt", "picker content")
        let external = try source("External.TXT", "external content")
        let later = try source("Later.txt", "later content")
        let store = LibraryStore(directory: libraryURL)
        var acquired: [URL] = [], released: [URL] = [], consumed: [URL] = []
        let queue = LibraryImportQueue(startAccess: { acquired.append($0); return true }, stopAccess: { released.append($0) })
        let firstStarted = expectation(description: "Picker import suspended")
        var resume: CheckedContinuation<Void, Never>?
        let importer: LibraryImportQueue.Importer = { sources in
            let url = sources[0]
            consumed.append(url)
            XCTAssertTrue(acquired.contains(url))
            XCTAssertFalse(released.contains(url))
            if url == picker {
                await withCheckedContinuation { resume = $0; firstStarted.fulfill() }
            }
            return await store.importFilesAsync(sources)
        }
        queue.enqueue([picker], using: importer)
        await fulfillment(of: [firstStarted], timeout: 5)
        queue.enqueueExternalTXT(external, using: importer)
        queue.enqueue([later], using: importer)
        XCTAssertEqual(acquired, [picker, external, later])
        XCTAssertTrue(released.isEmpty)
        XCTAssertTrue(queue.isBusy)
        XCTAssertTrue(queue.results.isEmpty)
        resume?.resume()
        await waitUntilIdle(queue)
        XCTAssertEqual(consumed, [picker, external, later])
        XCTAssertEqual(released, acquired)
        XCTAssertEqual(queue.results.map(\.fileName), ["Picker.txt", "External.TXT", "Later.txt"])
        XCTAssertEqual(queue.results.map(\.status), [.imported, .imported, .imported])
        XCTAssertEqual(store.books.count, 3)
        XCTAssertTrue(store.books.allSatisfy { $0.lastReadAt == nil && $0.progress == 0 })
        // The managed copy remains usable after the source's access and lifetime end.
        try FileManager.default.removeItem(at: external)
        XCTAssertEqual(try store.loadText(for: XCTUnwrap(queue.results[1].book)), "external content")
    }

    func testCancellationSkipsSamePickerBatchButKeepsIndependentExternalDelivery() async throws {
        let first = try source("Active.txt", "active")
        let skipped = try source("Skipped.txt", "same picker batch")
        let external = try source("Independent.txt", "separate external delivery")
        let store = LibraryStore(directory: libraryURL)
        var released: [URL] = [], consumed: [URL] = []
        let queue = LibraryImportQueue(startAccess: { _ in true }, stopAccess: { released.append($0) })
        let started = expectation(description: "Active batch reached suspension")
        var resume: CheckedContinuation<Void, Never>?
        let importer: LibraryImportQueue.Importer = { sources in
            consumed.append(contentsOf: sources)
            if sources.first == first {
                await withCheckedContinuation { resume = $0; started.fulfill() }
            }
            return await store.importFilesAsync(sources)
        }
        queue.enqueue([first, skipped], using: importer)
        await fulfillment(of: [started], timeout: 5)
        queue.enqueueExternalTXT(external, using: importer)
        queue.cancelCurrent()
        XCTAssertEqual(released, [skipped])
        resume?.resume()
        await waitUntilIdle(queue)
        XCTAssertEqual(consumed, [first, external])
        XCTAssertEqual(Set(released), Set([first, skipped, external]))
        XCTAssertEqual(released.count, 3)
        XCTAssertEqual(queue.results.map(\.fileName), ["Active.txt", "Independent.txt"])
        XCTAssertEqual(queue.results.map(\.status), [.importFailed, .imported])
        XCTAssertEqual(store.books.count, 1)
        XCTAssertEqual(try store.loadText(for: XCTUnwrap(store.books.first)), "separate external delivery")
    }

    func testCancellationBeforeConsumptionReleasesEntireFirstBatch() async throws {
        let first = try source("First.txt", "first")
        let second = try source("Second.txt", "second")
        let external = try source("External.txt", "external")
        let store = LibraryStore(directory: libraryURL)
        var released: [URL] = []
        let queue = LibraryImportQueue(startAccess: { _ in true }, stopAccess: { released.append($0) })
        queue.enqueue([first, second], using: store.importFilesAsync)
        queue.enqueueExternalTXT(external, using: store.importFilesAsync)
        queue.cancelCurrent()
        XCTAssertEqual(released, [first, second])
        await waitUntilIdle(queue)
        XCTAssertEqual(queue.results.map(\.fileName), ["External.txt"])
        XCTAssertEqual(released, [first, second, external])
        XCTAssertEqual(store.books.count, 1)
    }

    func testCancellationReleasesActiveScopeAndDoesNotDropPendingExternalFiles() async throws {
        let first = try source("Cancelled.txt", "cancel before consumption")
        let pending = try source("Received.txt", "must survive cancellation")
        let store = LibraryStore(directory: libraryURL)
        var released: [URL] = []
        let queue = LibraryImportQueue(startAccess: { _ in true }, stopAccess: { released.append($0) })
        let started = expectation(description: "Active import reached suspension")
        var resume: CheckedContinuation<Void, Never>?
        queue.enqueue([first]) { sources in
            await withCheckedContinuation { resume = $0; started.fulfill() }
            XCTAssertTrue(Task.isCancelled)
            return await store.importFilesAsync(sources)
        }
        await fulfillment(of: [started], timeout: 5)
        queue.enqueueExternalTXT(pending, using: store.importFilesAsync)
        queue.cancelCurrent()
        XCTAssertTrue(released.isEmpty)
        resume?.resume()
        await waitUntilIdle(queue)
        XCTAssertEqual(released, [first, pending])
        XCTAssertEqual(queue.results.map(\.status), [.importFailed, .imported])
        XCTAssertNil(queue.results[0].book)
        XCTAssertEqual(store.books.map(\.title), ["Received"])
        XCTAssertTrue(FileManager.default.fileExists(atPath: first.path))
    }

    func testExternalEntryRejectsNetworkActionAndOtherFormatsBeforeAccessOrImport() async throws {
        var accessed: [URL] = []
        let queue = LibraryImportQueue(startAccess: { accessed.append($0); return true }, stopAccess: { _ in XCTFail("Unexpected release") })
        let rejected = [
            "https://example.com/book.txt", "http://example.com/book.txt", "inkflow://open/book.txt",
            "file://remote.example/book.txt", "file:///tmp/book.txt?command=open",
            "file:///tmp/book.txt#read", "file:///tmp/book.pdf", "file:///tmp/book.epub"
        ]
        for raw in rejected {
            queue.enqueueExternalTXT(try XCTUnwrap(URL(string: raw))) { _ in
                XCTFail("Rejected delivery reached the importer")
                return []
            }
        }
        XCTAssertTrue(accessed.isEmpty)
        XCTAssertFalse(queue.isBusy)
        XCTAssertEqual(queue.results.count, rejected.count)
        XCTAssertTrue(queue.results.allSatisfy { $0.book == nil && $0.status == .importFailed })
        for entry in queue.results {
            for language in InterfaceLanguage.allCases {
                XCTAssertEqual(entry.failure?.message(language), InterfaceText.unsupported.text(language))
            }
        }
    }

    func testDuplicateDeliveryPreservesLiveReadingIdentityProgressAndPreferences() async throws {
        let original = try source("Reading.txt", "A saved reading position 日本語 한국어")
        let store = LibraryStore(directory: libraryURL)
        let book = try store.importFile(original)
        store.updatePosition(id: book.id, progress: 0.6, textOffset: 12)
        store.updateFontSize(id: book.id, value: 28)
        let reading = try XCTUnwrap(store.books.first)
        let originalData = try Data(contentsOf: store.fileURL(for: reading))
        let duplicate = directory.appendingPathComponent("Renamed.txt")
        try XCTUnwrap("A saved reading position 日本語 한국어".data(using: .utf16)).write(to: duplicate)
        let different = try source("Different.txt", "a different book")
        let queue = LibraryImportQueue()
        queue.enqueueExternalTXT(duplicate, using: store.importFilesAsync)
        queue.enqueueExternalTXT(different, using: store.importFilesAsync)
        queue.enqueueExternalTXT(duplicate, using: store.importFilesAsync)
        await waitUntilIdle(queue)
        XCTAssertEqual(queue.results.map(\.status), [.alreadyImported, .imported, .alreadyImported])
        XCTAssertEqual(queue.results[0].book, reading)
        XCTAssertEqual(queue.results[2].book, reading)
        XCTAssertEqual(store.books.first(where: { $0.id == reading.id }), reading)
        XCTAssertNil(store.books.first(where: { $0.id != reading.id })?.lastReadAt)
        XCTAssertEqual(try Data(contentsOf: store.fileURL(for: reading)), originalData)
        XCTAssertEqual(LibraryStore(directory: libraryURL).books.first(where: { $0.id == reading.id }), reading)
    }

    func testMissingAndInvalidSourcesReleaseAccessAndContinueWithoutChangingExistingBook() async throws {
        let original = try source("Keep.txt", "existing contents")
        let store = LibraryStore(directory: libraryURL)
        let book = try store.importFile(original)
        store.updatePosition(id: book.id, progress: 0.4, textOffset: 3)
        store.flush()
        let existing = store.books
        let missing = directory.appendingPathComponent("Missing.txt")
        let invalid = try source("Empty.txt", "")
        let good = try source("Valid.txt", "valid contents")
        var acquired: [URL] = [], released: [URL] = []
        let queue = LibraryImportQueue(startAccess: { acquired.append($0); return $0 != good }, stopAccess: { released.append($0) })
        for url in [missing, invalid, good] { queue.enqueueExternalTXT(url, using: store.importFilesAsync) }
        await waitUntilIdle(queue)
        XCTAssertEqual(acquired, [missing, invalid, good])
        XCTAssertEqual(released, [missing, invalid]) // A false start must never be balanced with stop.
        XCTAssertEqual(queue.results.map(\.status), [.importFailed, .importFailed, .imported])
        XCTAssertEqual(store.books.filter { $0.id == book.id }, existing)
        XCTAssertEqual(try store.loadText(for: book), "existing contents")
    }

    func testFailedIndexCommitRollsBackQueuedCopyAndLeavesLibraryAndSourceIntact() async throws {
        let original = try source("Existing.txt", "preserved contents")
        let store = LibraryStore(directory: libraryURL)
        let book = try store.importFile(original)
        let existing = store.books
        let index = libraryURL.appendingPathComponent("library.json")
        try FileManager.default.removeItem(at: index)
        try FileManager.default.createDirectory(at: index, withIntermediateDirectories: true)
        let before = try FileManager.default.contentsOfDirectory(atPath: libraryURL.path).sorted()
        let incoming = try source("Incoming.txt", "cannot commit this copy")
        var released: [URL] = []
        let queue = LibraryImportQueue(startAccess: { _ in true }, stopAccess: { released.append($0) })
        queue.enqueueExternalTXT(incoming, using: store.importFilesAsync)
        await waitUntilIdle(queue)
        XCTAssertEqual(queue.results.map(\.status), [.importFailed])
        XCTAssertEqual(released, [incoming])
        XCTAssertEqual(store.books, existing)
        XCTAssertEqual(try store.loadText(for: book), "preserved contents")
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: libraryURL.path).sorted(), before)
        XCTAssertTrue(FileManager.default.fileExists(atPath: incoming.path))
    }

    func testDamagedIndexIsUntouchedByExternalDeliveryAndQueueCanRestartAfterIdle() async throws {
        try FileManager.default.createDirectory(at: libraryURL, withIntermediateDirectories: true)
        let index = libraryURL.appendingPathComponent("library.json")
        let damaged = Data("damaged index".utf8)
        try damaged.write(to: index)
        let store = LibraryStore(directory: libraryURL)
        let first = try source("First.txt", "first content")
        let second = try source("Second.txt", "second content")
        var released: [URL] = []
        let queue = LibraryImportQueue(startAccess: { _ in true }, stopAccess: { released.append($0) })
        queue.enqueueExternalTXT(first, using: store.importFilesAsync)
        await waitUntilIdle(queue)
        queue.enqueueExternalTXT(second, using: store.importFilesAsync)
        await waitUntilIdle(queue)
        XCTAssertEqual(queue.results.map(\.status), [.importFailed, .importFailed])
        XCTAssertEqual(released, [first, second])
        XCTAssertTrue(store.books.isEmpty)
        XCTAssertEqual(try Data(contentsOf: index), damaged)
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: libraryURL.path), ["library.json"])
    }
}
