import Foundation
import Combine

struct EpubSearchHit: Identifiable, Equatable, Sendable {
    let position: EpubPosition
    let length: Int
    let matchedText: String
    let chapterTitle: String
    let snippet: String
    var id: String {
        "\(position.projectionVersion):\(position.archiveHash):\(position.chapterHash):\(position.spineOrdinal):\(position.utf16Offset):\(length)"
    }
}

struct EpubSearchResponse: Equatable, Sendable {
    enum Stop: Equatable, Sendable { case complete, resultLimit, scanLimit }
    let hits: [EpubSearchHit]
    let stop: Stop
}

enum EpubSearchError: Error { case invalidQuery }

/// Literal, case-sensitive search of the already validated canonical projection only.
/// No I/O, archive parsing, model/provider or network dependency belongs to this boundary.
enum EpubSearch {
    struct Limits: Sendable {
        var results = 200
        var scannedUTF16 = 64 * 1024 * 1024
    }
    static func validQuery(_ query: String) -> Bool {
        let size = query.utf16.prefix(257).count
        return size > 0 && size <= 256 && !query.contains("\u{fffc}") &&
            query.unicodeScalars.contains { !CharacterSet.whitespacesAndNewlines.contains($0) }
    }

    static func search(_ publication: EpubPublication, query: String) async throws -> EpubSearchResponse {
        let task = Task.detached(priority: .userInitiated) { try scan(publication, query: query) }
        return try await withTaskCancellationHandler { try await task.value } onCancel: { task.cancel() }
    }

    static func scan(_ publication: EpubPublication, query: String, limits: Limits = Limits()) throws -> EpubSearchResponse {
        try Task.checkCancellation()
        guard validQuery(query) else { throw EpubSearchError.invalidQuery }
        guard (1...200).contains(limits.results), (1...(64 * 1024 * 1024)).contains(limits.scannedUTF16) else { throw EpubError.limit }
        let pattern = Array(query.utf16)
        // KMP keeps both common prefixes and adversarial no-match input linear in scanned units.
        var prefix = Array(repeating: 0, count: pattern.count)
        var matched = 0
        for index in pattern.indices.dropFirst() {
            while matched > 0 && pattern[index] != pattern[matched] { matched = prefix[matched - 1] }
            if pattern[index] == pattern[matched] { matched += 1 }
            prefix[index] = matched
        }
        var hits: [EpubSearchHit] = []
        var scanned = 0
        for chapter in publication.chapters {
            try Task.checkCancellation()
            guard scanned < limits.scannedUTF16 || chapter.text.isEmpty else { return EpubSearchResponse(hits: hits, stop: .scanLimit) }
            let source = chapter.text as NSString
            // Precompute once, rather than rescanning a huge combining cluster for every raw match.
            var boundaries = [UInt8](repeating: 0, count: source.length + 1)
            boundaries[0] = 1
            var boundary = 0, checkpoint = 0
            for character in chapter.text {
                if boundary >= checkpoint { try Task.checkCancellation(); checkpoint = boundary + 1024 }
                boundary += String(character).utf16.count
                boundaries[boundary] = 1
            }
            try Task.checkCancellation()
            let title = chapter.title as NSString
            let shortTitle = title.substring(to: ReadingLocation.textOffset(min(128, title.length), in: title))
            matched = 0
            var offset = 0
            for unit in chapter.text.utf16 {
                if scanned & 1023 == 0 { try Task.checkCancellation() }
                guard scanned < limits.scannedUTF16 else { return EpubSearchResponse(hits: hits, stop: .scanLimit) }
                scanned += 1
                while matched > 0 && unit != pattern[matched] { matched = prefix[matched - 1] }
                if unit == pattern[matched] { matched += 1 }
                offset += 1
                if matched == pattern.count {
                    let start = offset - pattern.count
                    // Partial ZWJ emoji, combining sequences and CRLF must not become invented anchors.
                    if boundaries[start] == 1 && boundaries[offset] == 1 {
                        let position = EpubPosition(projectionVersion: EpubPublication.projectionVersion,
                            archiveHash: publication.archiveHash, chapterHash: chapter.hash, spineOrdinal: chapter.spineOrdinal,
                            manifestID: chapter.manifestID, path: chapter.path, utf16Offset: start)
                        hits.append(EpubSearchHit(position: position, length: pattern.count, matchedText: query,
                            chapterTitle: shortTitle, snippet: snippet(source, boundaries: boundaries, start: start, end: offset)))
                        if hits.count == limits.results { return EpubSearchResponse(hits: hits, stop: .resultLimit) }
                    }
                    matched = prefix[matched - 1]
                }
            }
        }
        try Task.checkCancellation()
        return EpubSearchResponse(hits: hits, stop: .complete)
    }

    private static func snippet(_ source: NSString, boundaries: [UInt8], start: Int, end: Int) -> String {
        // Round inward within the fixed context window, including no partial or unbounded grapheme.
        var lower = max(0, start - 48), upper = min(source.length, end + 48)
        while lower < start && boundaries[lower] == 0 { lower += 1 }
        while upper > end && boundaries[upper] == 0 { upper -= 1 }
        return source.substring(with: NSRange(location: lower, length: upper - lower))
            .replacingOccurrences(of: "\u{fffc}", with: " ")
    }

    /// Recheck immutable source identity and exact match immediately before using the existing reader route.
    static func destination(_ hit: EpubSearchHit, in publication: EpubPublication) throws -> (index: Int, offset: Int) {
        guard hit.position.projectionVersion == EpubPublication.projectionVersion,
              hit.length > 0, hit.length <= 256, hit.matchedText.utf16.count == hit.length else { throw EpubError.changed }
        let target = try publication.restore(hit.position)
        let source = publication.chapters[target.index].text as NSString
        guard target.offset == hit.position.utf16Offset, hit.length <= source.length - target.offset,
              ReadingLocation.textOffset(target.offset + hit.length, in: source) == target.offset + hit.length,
              source.substring(with: NSRange(location: target.offset, length: hit.length)).utf16.elementsEqual(hit.matchedText.utf16)
        else { throw EpubError.changed }
        return target
    }
}

/// Search state never owns reading position. Editing, stopping and dismissing only invalidate this generation.
@MainActor
final class EpubSearchSession: ObservableObject {
    enum Phase: Equatable { case idle, searching, results(EpubSearchResponse), invalidQuery, failed }
    typealias Worker = @Sendable (EpubPublication, String) async throws -> EpubSearchResponse
    @Published var query = "" { didSet { cancel() } }
    @Published private(set) var phase: Phase = .idle
    private var generation = UUID()
    private var task: Task<Void, Never>?
    private let worker: Worker

    init(worker: @escaping Worker = { try await EpubSearch.search($0, query: $1) }) { self.worker = worker }
    deinit { task?.cancel() }

    func accepts(_ hit: EpubSearchHit) -> Bool {
        guard case .results(let response) = phase else { return false }
        return response.hits.contains(hit)
    }
    func cancel() {
        task?.cancel(); task = nil; generation = UUID(); phase = .idle
    }
    func submit(_ publication: EpubPublication) {
        cancel()
        guard EpubSearch.validQuery(query) else { phase = .invalidQuery; return }
        phase = .searching
        let token = generation, input = query, work = worker
        task = Task { [weak self] in
            do {
                let response = try await work(publication, input)
                guard !Task.isCancelled, let self, self.generation == token else { return }
                self.phase = .results(response); self.task = nil
            } catch is CancellationError {
                guard let self, self.generation == token else { return }
                self.phase = .idle; self.task = nil
            } catch {
                guard !Task.isCancelled, let self, self.generation == token else { return }
                self.phase = .failed; self.task = nil
            }
        }
    }
}
