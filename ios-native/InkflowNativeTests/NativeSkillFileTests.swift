import Foundation
import XCTest
@testable import InkflowNative

final class NativeSkillFileTests: XCTestCase {
    private let bom = Data([0xEF, 0xBB, 0xBF])

    private func temporaryDirectory() throws -> URL {
        let directory = FileManager.default.temporaryDirectory
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        addTeardownBlock { try? FileManager.default.removeItem(at: directory) }
        return directory
    }

    private func temporaryFile(_ bytes: Data, name: String = "selected.txt") throws -> URL {
        let file = try temporaryDirectory().appendingPathComponent(name)
        try bytes.write(to: file)
        return file
    }

    private func assertRejected(_ bytes: Data, as expected: NativeSkillFileError,
                                name: String = "selected.txt", file: StaticString = #filePath,
                                line: UInt = #line) throws {
        let source = try temporaryFile(bytes, name: name)
        let before = try FileManager.default.attributesOfItem(atPath: source.path)
        XCTAssertThrowsError(try NativeSkillFile.read(source), file: file, line: line) {
            XCTAssertEqual($0 as? NativeSkillFileError, expected, file: file, line: line)
        }
        XCTAssertEqual(try Data(contentsOf: source), bytes, file: file, line: line)
        let after = try FileManager.default.attributesOfItem(atPath: source.path)
        XCTAssertEqual(before[.modificationDate] as? Date, after[.modificationDate] as? Date,
                       file: file, line: line)
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: source.deletingLastPathComponent().path),
                       [name], file: file, line: line)
    }

    func testSupportedExtensionsReturnOpaqueTextAndPreserveSource() throws {
        // Syntax, schema, whitespace and control-character validation belong to the
        // shared codec. This boundary must not try to parse or normalize them.
        let samples = [
            ("method.json", "{broken JSON"),
            ("method.JSON", "{\"schemaVersion\":999,\"opaque\":true}"),
            ("method.md", "---\r\ntitle: Local\r\n---\r\nRead 界🙂.\r\n"),
            ("method.MARKDOWN", "# Unstructured Markdown\n"),
            ("method.txt", "  Plain text\t\u{0000}\n"),
            ("method.TXT", "")
        ]
        for (name, text) in samples {
            let bytes = Data(text.utf8)
            let source = try temporaryFile(bytes, name: name)
            let before = try FileManager.default.attributesOfItem(atPath: source.path)
            XCTAssertEqual(try NativeSkillFile.read(source), text)
            XCTAssertEqual(try Data(contentsOf: source), bytes)
            let after = try FileManager.default.attributesOfItem(atPath: source.path)
            XCTAssertEqual(before[.modificationDate] as? Date, after[.modificationDate] as? Date)
            XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: source.deletingLastPathComponent().path),
                           [name])
        }
    }

    func testExact64KiBASCIIIsAccepted() throws {
        XCTAssertEqual(NativeSkillFile.maximumBytes, 65_536)
        let text = String(repeating: "a", count: 65_536)
        let bytes = Data(text.utf8)
        let source = try temporaryFile(bytes)
        XCTAssertEqual(try NativeSkillFile.read(source), text)
        XCTAssertEqual(try Data(contentsOf: source), bytes)
    }

    func testExact64KiBMultibyteTextIsAccepted() throws {
        let text = String(repeating: "界", count: 21_844) + "🙂"
        let bytes = Data(text.utf8)
        XCTAssertEqual(bytes.count, 65_536)
        XCTAssertLessThan(text.count, 65_536)
        let source = try temporaryFile(bytes)
        XCTAssertEqual(try NativeSkillFile.read(source), text)
        XCTAssertEqual(try Data(contentsOf: source), bytes)
    }

    func testBoundPlusOneIsRejectedForASCIIAndMultibyteText() throws {
        try assertRejected(Data(String(repeating: "a", count: 65_537).utf8), as: .tooLarge)
        let bytes = Data((String(repeating: "界", count: 21_844) + "🙂a").utf8)
        XCTAssertEqual(bytes.count, 65_537)
        try assertRejected(bytes, as: .tooLarge)
        // Size rejection precedes decoding even if the final byte is malformed.
        try assertRejected(Data(repeating: 0x61, count: 65_536) + Data([0xFF]), as: .tooLarge)
    }

    func testLeadingUTF8BOMIsRemovedButInteriorBOMIsPreserved() throws {
        for name in ["method.json", "method.md", "method.txt"] {
            let text = "  Read\u{FEFF} 界🙂.\r\n"
            let original = bom + Data(text.utf8)
            let source = try temporaryFile(original, name: name)
            XCTAssertEqual(try NativeSkillFile.read(source), text)
            XCTAssertEqual(try Data(contentsOf: source), original)
        }
        let onlyBOM = try temporaryFile(bom)
        XCTAssertEqual(try NativeSkillFile.read(onlyBOM), "")
        XCTAssertEqual(try Data(contentsOf: onlyBOM), bom)
        // Strip exactly one leading BOM, leaving any second one for the shared codec.
        let twoBOMs = try temporaryFile(bom + bom + Data("text".utf8))
        XCTAssertEqual(try NativeSkillFile.read(twoBOMs), "\u{FEFF}text")
        let interior = "a\u{FEFF}b"
        XCTAssertEqual(try NativeSkillFile.read(temporaryFile(Data(interior.utf8))), interior)
    }

    func testBOMCountsTowardOriginalByteLimit() throws {
        let text = String(repeating: "界", count: 21_843) + "🙂"
        let original = bom + Data(text.utf8)
        XCTAssertEqual(original.count, 65_536)
        let source = try temporaryFile(original)
        XCTAssertEqual(try NativeSkillFile.read(source), text)
        XCTAssertEqual(try Data(contentsOf: source), original)
        try assertRejected(original + Data("a".utf8), as: .tooLarge)
    }

    func testMalformedUTF8IsRejectedWithoutLossyReplacementOrSourceChanges() throws {
        let malformed = [
            Data([0xFF]),
            Data([0x80]),                  // Unpaired continuation byte.
            Data([0xC0, 0xAF]),            // Overlong encoding.
            Data([0xED, 0xA0, 0x80]),      // Surrogate scalar.
            Data([0xF4, 0x90, 0x80, 0x80]), // Outside Unicode range.
            Data([0xE2, 0x82]),            // Incomplete scalar at EOF.
            Data([0xFF, 0xFE, 0x41, 0x00]), // UTF-16 is not accepted.
            Data([0xEF, 0xBB]),            // Incomplete BOM.
            bom + Data([0xC3, 0x28])
        ]
        for bytes in malformed { try assertRejected(bytes, as: .invalidUTF8) }
        // A multibyte scalar truncated precisely at the limit must still fail decoding.
        let truncated = Data(repeating: 0x61, count: 65_535) + Data([0xC3])
        try assertRejected(truncated, as: .invalidUTF8)
    }

    func testDirectoryWithSupportedExtensionIsRejectedAndPreserved() throws {
        let directory = try temporaryDirectory().appendingPathComponent("method.json", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let child = directory.appendingPathComponent("keep.txt")
        let bytes = Data("Keep this source".utf8)
        try bytes.write(to: child)
        XCTAssertThrowsError(try NativeSkillFile.read(directory)) {
            XCTAssertEqual($0 as? NativeSkillFileError, .notRegularFile)
        }
        XCTAssertEqual(try Data(contentsOf: child), bytes)
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: directory.path), ["keep.txt"])
    }

    func testSymbolicLinkIsRejectedWithoutReadingOrChangingItsTarget() throws {
        let directory = try temporaryDirectory()
        let target = directory.appendingPathComponent("target.txt")
        let bytes = Data("Original target".utf8)
        try bytes.write(to: target)
        let link = directory.appendingPathComponent("selected.txt")
        try FileManager.default.createSymbolicLink(at: link, withDestinationURL: target)
        XCTAssertThrowsError(try NativeSkillFile.read(link)) {
            XCTAssertEqual($0 as? NativeSkillFileError, .notRegularFile)
        }
        XCTAssertEqual(try FileManager.default.destinationOfSymbolicLink(atPath: link.path), target.path)
        XCTAssertEqual(try Data(contentsOf: target), bytes)
    }

    func testUnsupportedExtensionsAreRejectedAndPreserved() throws {
        for name in ["method", "method.pdf", "method.zip", "method.json.exe", "method.text"] {
            try assertRejected(Data("opaque text".utf8), as: .unsupportedFile, name: name)
        }
    }

    func testNonlocalOrDecoratedURLsAreRejected() throws {
        let remote = try XCTUnwrap(URL(string: "https://example.invalid/method.json"))
        let remoteFile = try XCTUnwrap(URL(string: "file://example.invalid/method.json"))
        for url in [remote, remoteFile] {
            XCTAssertThrowsError(try NativeSkillFile.read(url)) {
                XCTAssertEqual($0 as? NativeSkillFileError, .unsupportedFile)
            }
        }
        let bytes = Data("Original text".utf8)
        let source = try temporaryFile(bytes)
        for suffix in ["?query", "#fragment"] {
            let decorated = try XCTUnwrap(URL(string: source.absoluteString + suffix))
            XCTAssertThrowsError(try NativeSkillFile.read(decorated)) {
                XCTAssertEqual($0 as? NativeSkillFileError, .unsupportedFile)
            }
        }
        XCTAssertEqual(try Data(contentsOf: source), bytes)
    }

    func testFailuresPermitLaterReadsAndDoNotCreateCompanionFiles() throws {
        let directory = try temporaryDirectory()
        let source = directory.appendingPathComponent("selected.txt")
        // Coordination or opening can fail before an accessor produces a value.
        XCTAssertThrowsError(try NativeSkillFile.read(source))
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: directory.path), [])
        for bytes in [Data([0xFF]), Data(repeating: 0x61, count: 65_537)] {
            try bytes.write(to: source, options: .atomic)
            XCTAssertThrowsError(try NativeSkillFile.read(source))
            XCTAssertEqual(try Data(contentsOf: source), bytes)
            let replacement = Data("Recovered 界🙂".utf8)
            try replacement.write(to: source, options: .atomic)
            XCTAssertEqual(try NativeSkillFile.read(source), "Recovered 界🙂")
            XCTAssertEqual(try Data(contentsOf: source), replacement)
        }
        try FileManager.default.removeItem(at: source)
        XCTAssertThrowsError(try NativeSkillFile.read(source))
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: directory.path), [])
        // These real local URLs do not grant a security scope. Scope balancing and
        // file-provider failures still need sandboxed Files acceptance; no fake hooks.
    }

    func testReadCanRunInBackgroundTask() async throws {
        let text = "Background 界🙂\n"
        let bytes = Data(text.utf8)
        let source = try temporaryFile(bytes)
        let read = try await Task.detached(priority: .userInitiated) {
            try NativeSkillFile.read(source)
        }.value
        XCTAssertEqual(read, text)
        XCTAssertEqual(try Data(contentsOf: source), bytes)
    }
}
