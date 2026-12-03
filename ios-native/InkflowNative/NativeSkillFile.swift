import Foundation

enum NativeSkillFileError: Error, Equatable {
    case unsupportedFile
    case notRegularFile
    case tooLarge
    case invalidUTF8
}

/// Read-only input boundary for an explicitly user-selected Skill file.
/// The caller owns picker consent and passes the returned text to the existing shared
/// Skill preview/codec; reading grants no registry, storage or model authority.
/// Synchronous and not actor-isolated, so a background Task can perform the blocking I/O.
enum NativeSkillFile {
    // Match SkillCodec.MAX_FILE_BYTES without requiring the shared framework for file I/O.
    static let maximumBytes = 64 * 1024

    /// Accept JSON, Markdown (.md/.markdown) or text (.txt), case-insensitively.
    /// Count the original bytes, including a leading UTF-8 BOM; remove exactly that BOM
    /// from the returned text. All other text, including whitespace, is left to the codec.
    static func read(_ source: URL) throws -> String {
        guard source.isFileURL, [nil, "", "localhost"].contains(source.host?.lowercased()),
              source.query == nil, source.fragment == nil,
              ["json", "md", "markdown", "txt"].contains(source.pathExtension.lowercased()) else {
            throw NativeSkillFileError.unsupportedFile
        }

        let scoped = source.startAccessingSecurityScopedResource()
        defer { if scoped { source.stopAccessingSecurityScopedResource() } }
        // A false scope result is normal for an accessible local file; let actual I/O
        // report denied access. Keep any acquired scope through coordination and decoding.
        let coordinator = NSFileCoordinator(filePresenter: nil)
        var coordinationError: NSError?
        var result: Result<String, Error>?
        coordinator.coordinate(readingItemAt: source, options: [], error: &coordinationError) { readableURL in
            result = Result { try readCoordinated(readableURL) }
        }
        if let coordinationError = coordinationError { throw coordinationError }
        guard let result = result else { throw CocoaError(.fileReadUnknown) }
        return try result.get()
    }

    private static func readCoordinated(_ source: URL) throws -> String {
        let attributes = try FileManager.default.attributesOfItem(atPath: source.path)
        // Reject directories, symbolic links and special files before opening a handle.
        guard attributes[.type] as? FileAttributeType == .typeRegular else {
            throw NativeSkillFileError.notRegularFile
        }
        if let size = attributes[.size] as? NSNumber, size.uint64Value > UInt64(maximumBytes) {
            throw NativeSkillFileError.tooLarge
        }

        let handle = try FileHandle(forReadingFrom: source)
        defer { try? handle.close() }
        var data = Data()
        // Metadata is only an early rejection. Short reads or growth must never bypass
        // the actual byte bound. Read at most one extra byte to detect overflow at EOF.
        while data.count <= maximumBytes {
            let chunk = try handle.read(upToCount: maximumBytes + 1 - data.count) ?? Data()
            if chunk.isEmpty { break }
            data.append(chunk)
        }
        guard data.count <= maximumBytes else { throw NativeSkillFileError.tooLarge }
        let content = data.starts(with: [0xEF, 0xBB, 0xBF]) ? data.dropFirst(3) : data
        guard String(bytes: content, encoding: .utf8) != nil else {
            throw NativeSkillFileError.invalidUTF8
        }
        // Foundation's validating decoder also consumes a leading BOM. Decode with
        // the standard library after validation to preserve any second BOM verbatim.
        return String(decoding: content, as: UTF8.self)
    }
}
