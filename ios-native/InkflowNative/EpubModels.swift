import Foundation
import Combine
import CryptoKit

enum EpubError: Error, LocalizedError {
    case invalid, unsupported, limit, integrity, changed
    var key: InterfaceText {
        switch self {
        case .invalid: return .invalidEPUB
        case .unsupported: return .unsupportedEPUB
        case .limit: return .epubLimit
        case .integrity: return .epubIntegrity
        case .changed: return .epubChanged
        }
    }
    var errorDescription: String? { key.text(.en) }
}

struct EpubPosition: Codable, Equatable, Sendable {
    let projectionVersion: Int
    let archiveHash: String
    let chapterHash: String
    let spineOrdinal: Int
    let manifestID: String
    let path: String
    let utf16Offset: Int
}

struct EpubChapter: Sendable {
    let spineOrdinal: Int
    let manifestID: String
    let path: String
    let title: String
    let text: String
    let hash: String
    let fragments: [String: Int]
    var illustrations: [EpubIllustration] = []
}

struct EpubTOCEntry: Identifiable, Sendable {
    let id: Int
    let title: String
    let chapterIndex: Int
    let offset: Int
    let depth: Int
}

struct EpubPublication: Sendable {
    static let projectionVersion = 2
    let archiveHash: String
    let title: String
    let chapters: [EpubChapter]
    let toc: [EpubTOCEntry]

    func position(chapter index: Int, offset: Int) -> EpubPosition {
        let chapter = chapters[index]
        return EpubPosition(projectionVersion: Self.projectionVersion, archiveHash: archiveHash,
            chapterHash: chapter.hash, spineOrdinal: chapter.spineOrdinal, manifestID: chapter.manifestID,
            path: chapter.path, utf16Offset: ReadingLocation.textOffset(offset, in: chapter.text as NSString))
    }

    func restore(_ position: EpubPosition?) throws -> (index: Int, offset: Int) {
        guard let position else { return (0, 0) }
        guard [1, Self.projectionVersion].contains(position.projectionVersion), position.archiveHash == archiveHash,
              let index = chapters.firstIndex(where: { $0.spineOrdinal == position.spineOrdinal &&
                  $0.manifestID == position.manifestID && $0.path == position.path && $0.hash == position.chapterHash }),
              (position.projectionVersion != 1 || chapters[index].illustrations.isEmpty),
              position.utf16Offset >= 0, position.utf16Offset <= chapters[index].text.utf16.count else { throw EpubError.changed }
        return (index, ReadingLocation.textOffset(position.utf16Offset, in: chapters[index].text as NSString))
    }
}

struct EpubDisplayChapter: Identifiable {
    let id = UUID()
    let index: Int
    let text: String
    let initialOffset: Int
    let illustrations: [EpubIllustration]
}

/// A generation belongs to one displayed spine occurrence, even when two occurrences have identical text.
@MainActor
final class EpubReaderSession: ObservableObject {
    @Published private(set) var publication: EpubPublication?
    @Published private(set) var display: EpubDisplayChapter?
    private var loadID = UUID()

    func beginLoad() -> UUID {
        loadID = UUID(); publication = nil; display = nil
        return loadID
    }
    @discardableResult
    func completeLoad(_ value: EpubPublication, position: EpubPosition?, token: UUID) throws -> Bool {
        guard loadID == token else { return false }
        let restored = try value.restore(position)
        publication = value
        activate(index: restored.index, offset: restored.offset)
        return true
    }
    func isLoading(_ token: UUID) -> Bool { loadID == token }
    func invalidate() { _ = beginLoad() }
    func activate(index: Int, offset: Int = 0, atEnd: Bool = false) {
        guard let publication, publication.chapters.indices.contains(index) else { return }
        let text = publication.chapters[index].text
        display = EpubDisplayChapter(index: index, text: text,
            initialOffset: ReadingLocation.textOffset(atEnd ? text.utf16.count : offset, in: text as NSString),
            illustrations: publication.chapters[index].illustrations)
    }
    func accepts(_ token: UUID) -> Bool { display?.id == token }
    func position(token: UUID, anchor: Int) -> EpubPosition? {
        guard let display, display.id == token, let publication else { return nil }
        return publication.position(chapter: display.index, offset: anchor)
    }
}

func epubDigest(_ data: Data) -> String { SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined() }
