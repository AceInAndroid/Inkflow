import Foundation
import PDFKit
import SwiftUI
import CryptoKit

enum BookFormat: String, Codable { case txt, pdf, epub }

struct NativeBook: Identifiable, Codable, Equatable {
    let id: UUID
    var title: String
    let fileName: String
    let format: BookFormat
    let importedAt: Date
    var progress: Double = 0
    var textOffset: Int = 0
    var pdfPage: Int = 0
    var lastReadAt: Date? = nil
    var readerFontSize: Double? = nil
    var contentDigest: String? = nil
    var epubPosition: EpubPosition? = nil
}

enum LibraryError: LocalizedError {
    case unsupported, tooLarge, invalidText, invalidPDF, damagedIndex, missingBook
    var errorDescription: String? { message(.en) }
    func message(_ language: InterfaceLanguage) -> String {
        let key: InterfaceText
        switch self {
        case .unsupported: key = .unsupported
        case .tooLarge: key = .tooLarge
        case .invalidText: key = .invalidText
        case .invalidPDF: key = .invalidPDF
        case .damagedIndex: key = .damagedIndex
        case .missingBook: key = .missingBook
        }
        return key.text(language)
    }
}

/// Resolve app-owned errors at display time so changing UI language never leaves stale English.
struct LibraryFailure {
    let operation: InterfaceText
    let cause: Error
    func message(_ language: InterfaceLanguage) -> String {
        (cause as? LibraryError)?.message(language) ?? (cause as? EpubError)?.key.text(language) ?? cause.localizedDescription
    }
}

struct LibraryImportEntry: Identifiable {
    let id = UUID()
    let fileName: String
    let book: NativeBook?
    let status: InterfaceText
    let failure: LibraryFailure?
}

@MainActor
final class LibraryStore: ObservableObject {
    @Published private(set) var books: [NativeBook] = []
    @Published var error: LibraryFailure?
    let directory: URL
    private let maximumSize = 64 * 1024 * 1024
    private var saveTask: Task<Void, Never>?
    private var epubImportTail: Task<Void, Never>?
    private var writableIndex = true
    private var indexURL: URL { directory.appendingPathComponent("library.json") }

    init(directory: URL? = nil) {
        self.directory = directory ?? FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("NativeLibrary", isDirectory: true)
        do {
            try FileManager.default.createDirectory(at: self.directory, withIntermediateDirectories: true)
            if FileManager.default.fileExists(atPath: indexURL.path) {
                var decoded = try JSONDecoder().decode([NativeBook].self, from: Data(contentsOf: indexURL))
                guard Set(decoded.map(\.id)).count == decoded.count,
                      decoded.allSatisfy({ $0.fileName == "\($0.id.uuidString).\($0.format.rawValue)" }) else {
                    throw LibraryError.damagedIndex
                }
                for index in decoded.indices {
                    decoded[index].progress = min(1, max(0, decoded[index].progress))
                    decoded[index].textOffset = max(0, decoded[index].textOffset)
                    decoded[index].pdfPage = max(0, decoded[index].pdfPage)
                    if let size = decoded[index].readerFontSize { decoded[index].readerFontSize = ReadingLocation.fontSize(size) }
                }
                books = decoded
            }
        } catch {
            writableIndex = false
            self.error = LibraryFailure(operation: .loadLibraryError, cause: LibraryError.damagedIndex)
        }
    }

    // Derive paths from typed identity, never from caller-supplied fileName/path components.
    func fileURL(for book: NativeBook) -> URL { directory.appendingPathComponent("\(book.id.uuidString).\(book.format.rawValue)") }

    func loadText(for book: NativeBook) throws -> String {
        let owned = try ownedBook(book.id)
        guard owned.format == .txt else { throw LibraryError.unsupported }
        let data = try boundedData(fileURL(for: owned))
        guard let text = String(data: data, encoding: .utf8), !text.isEmpty, !text.contains("\0") else { throw LibraryError.invalidText }
        return text
    }

    func loadPDF(for book: NativeBook) throws -> PDFDocument {
        let owned = try ownedBook(book.id)
        guard owned.format == .pdf else { throw LibraryError.unsupported }
        let data = try boundedData(fileURL(for: owned))
        guard let document = PDFDocument(data: data), !document.isLocked, document.pageCount > 0 else { throw LibraryError.invalidPDF }
        return document
    }

    @discardableResult
    func importFile(_ source: URL) throws -> NativeBook {
        guard let book = try importEntry(source).book else { throw LibraryError.missingBook }
        return book
    }

    /// One failure never hides earlier successes or prevents processing later files.
    func importFiles(_ sources: [URL]) -> [LibraryImportEntry] {
        sources.map { source in
            do { return try importEntry(source) }
            catch {
                return LibraryImportEntry(fileName: source.lastPathComponent, book: nil, status: .importFailed,
                    failure: LibraryFailure(operation: .importFailed, cause: error))
            }
        }
    }

    private func importEntry(_ source: URL) throws -> LibraryImportEntry {
        guard writableIndex else { throw LibraryError.damagedIndex }
        let scoped = source.startAccessingSecurityScopedResource()
        defer { if scoped { source.stopAccessingSecurityScopedResource() } }
        guard let format = BookFormat(rawValue: source.pathExtension.lowercased()), format != .epub else { throw LibraryError.unsupported }
        let data = try boundedData(source)
        let imported: Data
        if format == .txt {
            let encoding: String.Encoding = data.starts(with: [0xFF, 0xFE]) || data.starts(with: [0xFE, 0xFF]) ? .utf16 : .utf8
            guard var text = String(data: data, encoding: encoding) else { throw LibraryError.invalidText }
            if data.starts(with: [0xEF, 0xBB, 0xBF]), text.first == "\u{FEFF}" { text.removeFirst() }
            guard !text.isEmpty, !text.contains("\0") else { throw LibraryError.invalidText }
            imported = Data(text.utf8)
        } else {
            guard let document = PDFDocument(data: data), !document.isLocked, document.pageCount > 0 else { throw LibraryError.invalidPDF }
            imported = data
        }
        guard imported.count <= maximumSize else { throw LibraryError.tooLarge }
        let digest = Self.digest(imported)
        for (index, existing) in books.enumerated() where existing.format == format {
            let target = fileURL(for: existing)
            if !FileManager.default.fileExists(atPath: target.path), existing.contentDigest == digest {
                // Explicit reimport can repair a missing managed copy without discarding its position.
                try imported.write(to: target, options: .atomic)
                return LibraryImportEntry(fileName: source.lastPathComponent, book: existing, status: .restoredFile, failure: nil)
            }
            if let known = existing.contentDigest, known != digest { continue }
            guard let stored = try? boundedData(target), Self.digest(stored) == digest else { continue }
            var duplicate = existing
            if duplicate.contentDigest == nil {
                duplicate.contentDigest = digest
                var updated = books; updated[index] = duplicate
                try persist(updated); books = updated
            }
            return LibraryImportEntry(fileName: source.lastPathComponent, book: duplicate, status: .alreadyImported, failure: nil)
        }
        let id = UUID()
        var book = NativeBook(id: id, title: source.deletingPathExtension().lastPathComponent,
            fileName: "\(id.uuidString).\(format.rawValue)", format: format, importedAt: Date())
        book.contentDigest = digest
        let target = fileURL(for: book)
        try imported.write(to: target, options: .atomic)
        do { try persist([book] + books) }
        catch { try? FileManager.default.removeItem(at: target); throw error }
        books.insert(book, at: 0)
        return LibraryImportEntry(fileName: source.lastPathComponent, book: book, status: .imported, failure: nil)
    }

    /// EPUB archive I/O and validation never execute on the main actor. Index commits remain serialized here.
    func importFilesAsync(_ sources: [URL]) async -> [LibraryImportEntry] {
        var results: [LibraryImportEntry] = []
        for source in sources {
            if Task.isCancelled { break }
            do {
                if source.pathExtension.lowercased() == "epub" { results.append(try await importEPUB(source)) }
                else { results.append(try importEntry(source)) }
            } catch {
                results.append(LibraryImportEntry(fileName: source.lastPathComponent, book: nil, status: .importFailed,
                    failure: LibraryFailure(operation: .importFailed, cause: error)))
            }
        }
        return results
    }

    private func importEPUB(_ source: URL) async throws -> LibraryImportEntry {
        let previous = epubImportTail
        let task = Task { @MainActor in
            await previous?.value
            try Task.checkCancellation()
            return try await self.performEPUBImport(source)
        }
        epubImportTail = Task { _ = try? await task.value }
        return try await withTaskCancellationHandler { try await task.value } onCancel: { task.cancel() }
    }

    private func performEPUBImport(_ source: URL) async throws -> LibraryImportEntry {
        guard writableIndex else { throw LibraryError.damagedIndex }
        let prepared = try await EpubWorker.prepare(source)
        var installed: URL?
        do {
            try Task.checkCancellation()
            guard writableIndex else { throw LibraryError.damagedIndex }
            if let duplicate = books.first(where: { $0.format == .epub && $0.contentDigest == prepared.hash }) {
                let target = fileURL(for: duplicate)
                let repaired = try await EpubWorker.install(prepared, to: target)
                if repaired { installed = target }
                try Task.checkCancellation()
                guard writableIndex, books.contains(where: { $0.id == duplicate.id }) else { throw LibraryError.missingBook }
                await EpubWorker.discard(prepared.url)
                return LibraryImportEntry(fileName: source.lastPathComponent, book: duplicate,
                    status: repaired ? .restoredFile : .alreadyImported, failure: nil)
            }
            let id = UUID()
            var book = NativeBook(id: id, title: prepared.title.isEmpty ? source.deletingPathExtension().lastPathComponent : prepared.title,
                fileName: "\(id.uuidString).epub", format: .epub, importedAt: Date())
            book.contentDigest = prepared.hash
            let target = fileURL(for: book)
            guard try await EpubWorker.install(prepared, to: target) else { throw EpubError.changed }
            installed = target
            try Task.checkCancellation()
            try persist([book] + books)
            books.insert(book, at: 0)
            return LibraryImportEntry(fileName: source.lastPathComponent, book: book, status: .imported, failure: nil)
        } catch {
            if let installed { await EpubWorker.discard(installed) }
            await EpubWorker.discard(prepared.url)
            throw error
        }
    }

    func loadEPUB(for book: NativeBook) async throws -> EpubPublication {
        let owned = try ownedBook(book.id)
        guard owned.format == .epub, let hash = owned.contentDigest else { throw EpubError.invalid }
        return try await EpubWorker.load(fileURL(for: owned), expectedHash: hash)
    }

    func updateEPUBPosition(id: UUID, position: EpubPosition, progress: Double) {
        guard let index = books.firstIndex(where: { $0.id == id }), books[index].format == .epub,
              books[index].contentDigest == position.archiveHash else { return }
        books[index].epubPosition = position
        updatePosition(id: id, progress: progress)
    }

    var home: LibraryHomeSnapshot { LibraryHomeSnapshot(books: books) }

    func markOpened(id: UUID, at date: Date = Date()) {
        guard let index = books.firstIndex(where: { $0.id == id }) else { return }
        books[index].lastReadAt = date
        flush()
    }

    func updateFontSize(id: UUID, value: Double) {
        guard value.isFinite, let index = books.firstIndex(where: { $0.id == id }) else { return }
        books[index].readerFontSize = ReadingLocation.fontSize(value)
        flush()
    }

    func updatePosition(id: UUID, progress: Double, textOffset: Int? = nil, pdfPage: Int? = nil) {
        guard progress.isFinite, let index = books.firstIndex(where: { $0.id == id }) else { return }
        books[index].progress = min(1, max(0, progress))
        books[index].lastReadAt = Date()
        if let textOffset { books[index].textOffset = max(0, textOffset) }
        if let pdfPage { books[index].pdfPage = max(0, pdfPage) }
        saveTask?.cancel()
        saveTask = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(500))
            guard !Task.isCancelled else { return }
            self?.flush()
        }
    }

    func remove(_ book: NativeBook) {
        guard let owned = books.first(where: { $0.id == book.id }) else { return }
        do {
            let remaining = books.filter { $0.id != owned.id }
            try persist(remaining)
            books = remaining
            try? FileManager.default.removeItem(at: fileURL(for: owned))
        } catch { self.error = LibraryFailure(operation: .delete, cause: error) }
    }

    func flush() {
        saveTask?.cancel()
        do { try persist(books) }
        catch { self.error = LibraryFailure(operation: .saveLibraryError, cause: error) }
    }

    private func persist(_ entries: [NativeBook]) throws {
        guard writableIndex else { throw LibraryError.damagedIndex }
        try JSONEncoder().encode(entries).write(to: indexURL, options: .atomic)
    }

    private func ownedBook(_ id: UUID) throws -> NativeBook {
        guard let book = books.first(where: { $0.id == id }) else { throw LibraryError.missingBook }
        return book
    }

    private func boundedData(_ url: URL) throws -> Data {
        guard FileManager.default.fileExists(atPath: url.path) else { throw LibraryError.missingBook }
        guard (try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0) <= maximumSize else { throw LibraryError.tooLarge }
        let data = try Data(contentsOf: url, options: .mappedIfSafe)
        guard data.count <= maximumSize else { throw LibraryError.tooLarge }
        return data
    }

    private static func digest(_ data: Data) -> String { SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined() }
}

/// Shares the picker and system-open import boundary, without owning reader presentation.
/// Pending URLs acquire access on receipt, before any asynchronous work can delay consumption.
@MainActor
final class LibraryImportQueue: ObservableObject {
    typealias Importer = @MainActor ([URL]) async -> [LibraryImportEntry]

    @Published var results: [LibraryImportEntry] = []
    @Published private(set) var isBusy = false
    private struct Request {
        let batch: UUID
        let source: URL
        let release: () -> Void
        let importer: Importer
    }
    private var pending: [Request] = []
    private var drainTask: Task<Void, Never>?
    private var currentTask: Task<[LibraryImportEntry], Never>?
    private var currentBatch: UUID?
    private let startAccess: (URL) -> Bool
    private let stopAccess: (URL) -> Void

    init(startAccess: @escaping (URL) -> Bool = { $0.startAccessingSecurityScopedResource() },
         stopAccess: @escaping (URL) -> Void = { $0.stopAccessingSecurityScopedResource() }) {
        self.startAccess = startAccess
        self.stopAccess = stopAccess
    }

    /// System delivery is only a local TXT copy request, never a navigation/action URL.
    func enqueueExternalTXT(_ source: URL, using importer: @escaping Importer) {
        guard source.isFileURL, [nil, "", "localhost"].contains(source.host?.lowercased()),
              source.query == nil, source.fragment == nil, source.pathExtension.lowercased() == "txt" else {
            results.append(LibraryImportEntry(fileName: source.lastPathComponent, book: nil, status: .importFailed,
                failure: LibraryFailure(operation: .importFailed, cause: LibraryError.unsupported)))
            return
        }
        enqueue([source], using: importer)
    }

    func enqueue(_ sources: [URL], using importer: @escaping Importer) {
        let batch = UUID()
        for source in sources {
            let scoped = startAccess(source)
            pending.append(Request(batch: batch, source: source, release: { [stopAccess] in
                if scoped { stopAccess(source) }
            }, importer: importer))
        }
        guard drainTask == nil, !pending.isEmpty else { return }
        isBusy = true
        // Keep the queue alive until every received source has been consumed and released.
        drainTask = Task {
            while !pending.isEmpty {
                let request = pending.removeFirst()
                currentBatch = request.batch
                let task = Task { await request.importer([request.source]) }
                currentTask = task
                let entries = await task.value
                request.release()
                if entries.isEmpty {
                    // importFilesAsync can return no row if cancelled before it starts.
                    results.append(LibraryImportEntry(fileName: request.source.lastPathComponent, book: nil,
                        status: .importFailed, failure: LibraryFailure(operation: .importFailed, cause: CancellationError())))
                } else {
                    results.append(contentsOf: entries)
                }
                currentTask = nil
                currentBatch = nil
            }
            isBusy = false
            drainTask = nil
        }
    }

    /// Preserve the picker's batch cancellation while retaining independent later deliveries.
    func cancelCurrent() {
        guard let batch = currentBatch ?? pending.first?.batch else { return }
        currentTask?.cancel()
        let discarded = pending.filter { $0.batch == batch }
        pending.removeAll { $0.batch == batch }
        discarded.forEach { $0.release() }
    }
}

/// All Home styles consume this index-only projection; no document reads or invented durations.
struct LibraryHomeSnapshot {
    let books: [NativeBook]
    var recent: [NativeBook] {
        books.filter { $0.lastReadAt != nil || $0.progress > 0 || $0.textOffset > 0 || $0.pdfPage > 0 }
            .sorted {
                let left = $0.lastReadAt ?? .distantPast, right = $1.lastReadAt ?? .distantPast
                if left != right { return left > right }
                if $0.importedAt != $1.importedAt { return $0.importedAt > $1.importedAt }
                return $0.id.uuidString < $1.id.uuidString
            }
    }
    var featured: NativeBook? { recent.first ?? books.first }
    var openedCount: Int { recent.count }
    var completedCount: Int { books.filter { $0.progress >= 1 }.count }
}
