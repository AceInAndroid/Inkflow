import XCTest
import ZIPFoundation
#if canImport(UIKit)
import UIKit
#endif
@testable import InkflowNative

private actor SearchCompletionGate {
    private var pending: [String: CheckedContinuation<EpubSearchResponse, Error>] = [:]
    func run(_ query: String) async throws -> EpubSearchResponse {
        try await withCheckedThrowingContinuation { pending[query] = $0 }
    }
    func contains(_ query: String) -> Bool { pending[query] != nil }
    func finish(_ query: String, response: EpubSearchResponse) { pending.removeValue(forKey: query)?.resume(returning: response) }
}

final class EpubSearchTests: XCTestCase {
    private func publication(_ texts: [String], repeated: Bool = false) -> EpubPublication {
        EpubPublication(archiveHash: epubDigest(Data(texts.joined(separator: "\0").utf8)), title: "Original local book",
            chapters: texts.enumerated().map { index, text in
                EpubChapter(spineOrdinal: index, manifestID: repeated ? "chapter" : "chapter\(index)",
                    path: repeated ? "OPS/chapter.xhtml" : "OPS/\(index).xhtml", title: "原文 \(index + 1)",
                    text: text, hash: epubDigest(Data(text.utf8)), fragments: [:])
            }, toc: [])
    }
    private func fixture(in directory: URL) throws -> URL {
        let file = directory.appendingPathComponent("search-original.epub")
        let archive = try Archive(url: file, accessMode: .create)
        let resources = [
            "mimetype": "application/epub+zip",
            "META-INF/container.xml": "<container xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"OPS/book.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>",
            "OPS/book.opf": "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\"><metadata><title xmlns=\"http://purl.org/dc/elements/1.1/\">Local search fixture</title></metadata><manifest><item id=\"one\" href=\"one.xhtml\" media-type=\"application/xhtml+xml\"/></manifest><spine><itemref idref=\"one\"/><itemref idref=\"one\"/></spine></package>",
            "OPS/one.xhtml": "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>Chapter 原文</title></head><body><p>Beginning 👩‍💻 é needle 末</p><p hidden=\"hidden\">HIDDEN_SEARCH_CANARY</p></body></html>"
        ]
        for path in resources.keys.sorted(by: { $0 != $1 && ($0 == "mimetype" || ($1 != "mimetype" && $0 < $1)) }) {
            let bytes = Data(resources[path]!.utf8)
            try archive.addEntry(with: path, type: .file, uncompressedSize: Int64(bytes.count)) { offset, size in
                bytes.subdata(in: Int(offset)..<Int(offset) + size)
            }
        }
        return file
    }

    func testLiteralWholeBookMatchesRespectCaseOverlapAndChapterBoundaries() throws {
        let book = publication(["banana [a.*] Needle", "needle 日本語 한국어 中文", "abc", "def"])
        XCTAssertEqual(try EpubSearch.scan(book, query: "ana").hits.map(\.position.utf16Offset), [1, 3])
        XCTAssertEqual(try EpubSearch.scan(book, query: "[a.*]").hits.count, 1)
        XCTAssertEqual(try EpubSearch.scan(book, query: "needle").hits.first?.position.spineOrdinal, 1)
        XCTAssertEqual(try EpubSearch.scan(book, query: "Needle").hits.first?.position.spineOrdinal, 0)
        XCTAssertTrue(try EpubSearch.scan(book, query: "cdef").hits.isEmpty)
        for query in ["日本語", "한국어", "中文"] {
            let hit = try XCTUnwrap(EpubSearch.scan(book, query: query).hits.first)
            XCTAssertEqual(try EpubSearch.destination(hit, in: book).index, 1)
            XCTAssertTrue(hit.snippet.contains(query))
        }
    }

    func testRepeatedSpineHasDistinctStableOccurrenceIdentityAndExactAnchors() throws {
        let book = publication(["Start 👩‍💻 needle 末", "Start 👩‍💻 needle 末"], repeated: true)
        let response = try EpubSearch.scan(book, query: "needle")
        XCTAssertEqual(response.hits.count, 2)
        XCTAssertEqual(Set(response.hits.map(\.id)).count, 2)
        XCTAssertEqual(response, try EpubSearch.scan(book, query: "needle"))
        for (index, hit) in response.hits.enumerated() {
            XCTAssertEqual(hit.position.archiveHash, book.archiveHash)
            XCTAssertEqual(hit.position.chapterHash, book.chapters[index].hash)
            XCTAssertEqual(hit.position.projectionVersion, EpubPublication.projectionVersion)
            let target = try EpubSearch.destination(hit, in: book)
            XCTAssertEqual(target.index, index)
            XCTAssertEqual(target.offset, (book.chapters[index].text as NSString).range(of: "needle").location)
            XCTAssertEqual(hit.position, book.position(chapter: index, offset: target.offset))
        }
    }

    func testUnicodeGraphemesAndChapterEndCannotCreatePartialCharacterAnchors() throws {
        let text = "A 👩‍💻 é X\r\nY 末"
        let book = publication([text])
        for query in ["👩‍💻", "é", "X\r\nY", "末"] {
            let hit = try XCTUnwrap(EpubSearch.scan(book, query: query).hits.first)
            let range = (text as NSString).range(of: query, options: .literal)
            XCTAssertEqual(hit.position.utf16Offset, range.location)
            XCTAssertEqual(hit.length, range.length)
            XCTAssertEqual(try EpubSearch.destination(hit, in: book).offset, range.location)
        }
        for query in ["💻", "👩", "e", "\u{301}", "é"] {
            XCTAssertTrue(try EpubSearch.scan(book, query: query).hits.isEmpty, "Exact full graphemes only")
        }
        let last = try XCTUnwrap(EpubSearch.scan(book, query: "末").hits.first)
        XCTAssertEqual(last.position.utf16Offset + last.length, text.utf16.count)
    }

    func testResultScanQueryAndSnippetBudgetsRemainBounded() throws {
        let book = publication([String(repeating: "match ", count: 1000)])
        let capped = try EpubSearch.scan(book, query: "match")
        XCTAssertEqual(capped.hits.count, 200); XCTAssertEqual(capped.stop, .resultLimit)
        var limits = EpubSearch.Limits(); limits.scannedUTF16 = 4
        let partial = try EpubSearch.scan(book, query: "absent", limits: limits)
        XCTAssertEqual(partial.stop, .scanLimit); XCTAssertTrue(partial.hits.isEmpty)
        limits.results = 0
        XCTAssertThrowsError(try EpubSearch.scan(book, query: "match", limits: limits))
        for query in ["", " \n\t", "\u{fffc}", String(repeating: "x", count: 257), String(repeating: "😀", count: 129)] {
            XCTAssertFalse(EpubSearch.validQuery(query))
            XCTAssertThrowsError(try EpubSearch.scan(book, query: query))
        }
        XCTAssertTrue(EpubSearch.validQuery(String(repeating: "😀", count: 128)))
        let cluster = "e" + String(repeating: "\u{301}", count: 5000)
        let unusual = publication([cluster + "needle" + cluster])
        XCTAssertTrue(try EpubSearch.scan(unusual, query: "\u{301}").hits.isEmpty)
        let hit = try XCTUnwrap(EpubSearch.scan(unusual, query: "needle").hits.first)
        XCTAssertLessThanOrEqual(hit.snippet.utf16.count, 352)
        XCTAssertTrue(hit.snippet.contains("needle"))
    }

    func testStaleProjectionArchiveHashAndForgedRangeAreRefused() throws {
        let book = publication(["needle"])
        let original = try XCTUnwrap(EpubSearch.scan(book, query: "needle").hits.first)
        func hit(version: Int = EpubPublication.projectionVersion, archive: String? = nil, chapter: String? = nil,
                 offset: Int = 0, length: Int = 6, match: String = "needle") -> EpubSearchHit {
            let p = original.position
            return EpubSearchHit(position: EpubPosition(projectionVersion: version, archiveHash: archive ?? p.archiveHash,
                chapterHash: chapter ?? p.chapterHash, spineOrdinal: p.spineOrdinal, manifestID: p.manifestID,
                path: p.path, utf16Offset: offset), length: length, matchedText: match, chapterTitle: "", snippet: "")
        }
        for bad in [hit(version: 1), hit(version: 99), hit(archive: "changed"), hit(chapter: "changed"),
                    hit(offset: Int.max), hit(length: Int.max), hit(match: "forged"), hit(offset: 6)] {
            XCTAssertThrowsError(try EpubSearch.destination(bad, in: book))
        }
        XCTAssertThrowsError(try EpubSearch.destination(original, in: publication(["other book"])))
    }

    @MainActor func testBackgroundCancellationDoesNotMoveReaderOrPersistedPosition() async throws {
        let book = publication([String(repeating: "aaaaaaaa", count: 250_000)])
        let reader = EpubReaderSession()
        let load = reader.beginLoad()
        let saved = book.position(chapter: 0, offset: 37)
        try reader.completeLoad(book, position: saved, token: load)
        let display = try XCTUnwrap(reader.display)
        let task = Task { try await EpubSearch.search(book, query: "aaaaaaaaaaaaaaaaab") }
        await Task.yield()
        task.cancel()
        do { _ = try await task.value; XCTFail("Cancelled detached search must throw") }
        catch { XCTAssertTrue(error is CancellationError) }
        XCTAssertEqual(reader.display?.id, display.id)
        XCTAssertEqual(reader.position(token: display.id, anchor: display.initialOffset), saved)
    }

    @MainActor func testEditedCancelledAndOutOfOrderSearchGenerationsCannotPublishStaleResults() async throws {
        let book = publication(["first second"]), gate = SearchCompletionGate()
        let model = EpubSearchSession(worker: { _, query in try await gate.run(query) })
        func waitFor(_ query: String) async throws {
            for _ in 0..<1000 {
                if await gate.contains(query) { return }
                try await Task.sleep(for: .milliseconds(1))
            }
            XCTFail("Worker did not start")
        }
        model.query = "first"; model.submit(book); try await waitFor("first")
        model.query = "second"; model.submit(book); try await waitFor("second")
        let second = try EpubSearch.scan(book, query: "second")
        await gate.finish("second", response: second)
        for _ in 0..<1000 {
            if model.phase == .results(second) { break }
            try await Task.sleep(for: .milliseconds(1))
        }
        XCTAssertEqual(model.phase, .results(second))
        XCTAssertTrue(model.accepts(try XCTUnwrap(second.hits.first)))
        let oldHit = try XCTUnwrap(EpubSearch.scan(book, query: "first").hits.first)
        XCTAssertFalse(model.accepts(oldHit))
        try await gate.finish("first", response: EpubSearch.scan(book, query: "first"))
        for _ in 0..<10 { await Task.yield() }
        XCTAssertEqual(model.phase, .results(second))
        model.query = "first"; model.submit(book); try await waitFor("first")
        model.cancel()
        try await gate.finish("first", response: EpubSearch.scan(book, query: "first"))
        for _ in 0..<10 { await Task.yield() }
        XCTAssertEqual(model.phase, .idle)
        XCTAssertFalse(model.accepts(oldHit))
        XCTAssertFalse(model.accepts(try XCTUnwrap(second.hits.first)))
    }

    @MainActor func testRealImportSearchCancelSelectionAndProcessReopenPreserveCanonicalLocation() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent("inkflow-search-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = LibraryStore(directory: root.appendingPathComponent("library"))
        let entries = await store.importFilesAsync([try fixture(in: root)])
        let imported = try XCTUnwrap(entries.first?.book)
        let book = try await store.loadEPUB(for: imported)
        let initial = book.position(chapter: 0, offset: 3)
        store.updateEPUBPosition(id: imported.id, position: initial, progress: 0.1); store.flush()
        let index = store.directory.appendingPathComponent("library.json")
        let before = try Data(contentsOf: index)
        let reader = EpubReaderSession(), model = EpubSearchSession()
        try reader.completeLoad(book, position: initial, token: reader.beginLoad())
        let originalDisplay = try XCTUnwrap(reader.display)
        model.query = "needle"; model.submit(book)
        for _ in 0..<1000 {
            if model.phase != .searching { break }
            try await Task.sleep(for: .milliseconds(1))
        }
        guard case .results(let response) = model.phase else { XCTFail("Local search should complete"); return }
        XCTAssertEqual(response.hits.count, 2)
        model.cancel() // Same operation used by stop/back/dismiss; no reading mutation.
        XCTAssertEqual(try Data(contentsOf: index), before, "Search never writes the index")
        store.flush()
        // Flush may reorder JSON keys on iOS; compare persisted fields rather than encoding order.
        XCTAssertEqual(try JSONDecoder().decode([NativeBook].self, from: Data(contentsOf: index)),
                       try JSONDecoder().decode([NativeBook].self, from: before))
        XCTAssertEqual(reader.display?.id, originalDisplay.id)
        XCTAssertTrue(try EpubSearch.scan(book, query: "HIDDEN_SEARCH_CANARY").hits.isEmpty)
        let hit = try XCTUnwrap(response.hits.last)
        let target = try EpubSearch.destination(hit, in: book)
        reader.activate(index: target.index, offset: target.offset)
        let display = try XCTUnwrap(reader.display)
        let selected = try XCTUnwrap(reader.position(token: display.id, anchor: display.initialOffset))
        XCTAssertEqual(selected, hit.position)
        store.updateEPUBPosition(id: imported.id, position: selected, progress: 0.75); store.flush()
        let reloaded = LibraryStore(directory: store.directory)
        let persisted = try XCTUnwrap(reloaded.books.first)
        let reopened = try await reloaded.loadEPUB(for: persisted)
        let nextProcess = EpubReaderSession()
        try nextProcess.completeLoad(reopened, position: persisted.epubPosition, token: nextProcess.beginLoad())
        XCTAssertEqual(nextProcess.display?.index, 1)
        XCTAssertEqual(nextProcess.display?.initialOffset, hit.position.utf16Offset)
        XCTAssertEqual(persisted.epubPosition, hit.position)
    }

    #if canImport(UIKit)
    @MainActor func testSearchDestinationUsesNativeTextKitAnchorThroughReflow() async throws {
        let book = publication([String(repeating: "Original text 中文 👩‍💻. ", count: 100) + "chapter-end"])
        let hit = try XCTUnwrap(EpubSearch.scan(book, query: "chapter-end").hits.first)
        let target = try EpubSearch.destination(hit, in: book)
        let reader = EpubReaderSession()
        try reader.completeLoad(book, position: nil, token: reader.beginLoad())
        reader.activate(index: target.index, offset: target.offset)
        let display = try XCTUnwrap(reader.display)
        let view = PagedTextView(usingTextLayoutManager: true)
        view.isScrollEnabled = false
        view.textContainer.lineFragmentPadding = 0
        view.textContainerInset = UIEdgeInsets(top: 16, left: 16, bottom: 16, right: 16)
        view.frame = CGRect(x: 0, y: 0, width: 280, height: 340)
        for size in [20.0, 30.0] {
            let callback = expectation(description: "Canonical search anchor laid out")
            var delivered: EpubPosition?
            let native = TextKitReader(text: display.text, fontSize: size, initialOffset: display.initialOffset, pageTurn: 0,
                onPage: { _, _, _, anchor in
                    delivered = reader.position(token: display.id, anchor: anchor)
                    callback.fulfill()
                }, onSelection: { _ in })
            let coordinator = native.makeCoordinator()
            coordinator.update(view)
            await fulfillment(of: [callback], timeout: 3)
            XCTAssertEqual(delivered, hit.position)
            withExtendedLifetime(coordinator) { }
        }
    }
    #endif
}
