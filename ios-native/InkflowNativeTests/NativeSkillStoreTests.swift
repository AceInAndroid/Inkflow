import XCTest
@testable import InkflowNative

// Real codec/registry behavior is exercised only when the actual shared core is available.
#if canImport(InkflowCore)
import InkflowCore

@MainActor
final class NativeSkillStoreTests: XCTestCase {
    private func temporaryFile() -> URL {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        addTeardownBlock { try? FileManager.default.removeItem(at: directory) }
        return directory.appendingPathComponent("NativeReadingSkills/skills.json")
    }

    private func skill(_ id: String = "custom.local", title: String = "Local method",
                       instructions: String = "Use only the captured source. MARKER_LOCAL_METHOD") throws -> String {
        let fields: [String: Any] = ["schemaVersion": 2, "id": id, "title": title,
            "summary": "A portable reading method.", "instructions": instructions,
            "category": "general", "recommendedAgent": "general", "quickPrompts": ["Explain this."],
            "outputFormat": "markdown"]
        return String(decoding: try JSONSerialization.data(withJSONObject: fields), as: UTF8.self)
    }

    private func write(_ data: Data, to file: URL) throws {
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try data.write(to: file, options: .atomic)
    }

    func testPreviewShowsFullDefinitionAndCancelDoesNotCreateStorage() throws {
        let file = temporaryFile()
        let store = NativeSkillStore(fileURL: file)
        XCTAssertTrue(store.isAvailable)
        XCTAssertNil(store.error)
        let initialSkills = store.skills
        let preview = try store.preview(skill())
        XCTAssertEqual(preview.skills.map(\.id), ["custom.local"])
        XCTAssertEqual(preview.skills.first?.title, "Local method")
        XCTAssertEqual(preview.skills.first?.summary, "A portable reading method.")
        XCTAssertEqual(preview.skills.first?.instructions, "Use only the captured source. MARKER_LOCAL_METHOD")
        XCTAssertTrue(preview.conflictingIDs.isEmpty)
        XCTAssertEqual(store.skills, initialSkills)
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.deletingLastPathComponent().path))
        store.cancelPreview()
        XCTAssertNil(store.pendingPreview)
        XCTAssertThrowsError(try store.confirm(preview)) { XCTAssertEqual($0 as? NativeSkillError, .stalePreview) }
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.deletingLastPathComponent().path))
    }

    func testConfirmPersistsOnlyPortableCustomDefinitionsThenReloadsExportsAndPrepares() throws {
        let file = temporaryFile()
        let store = NativeSkillStore(fileURL: file)
        try store.confirm(store.preview(skill()))
        XCTAssertNil(store.pendingPreview)
        XCTAssertNil(store.error)
        let bytes = try Data(contentsOf: file)
        let payload = try XCTUnwrap(JSONSerialization.jsonObject(with: bytes) as? [String: Any])
        XCTAssertEqual(Set(payload.keys), ["schemaVersion", "skills"])
        let stored = try XCTUnwrap(payload["skills"] as? [[String: Any]])
        XCTAssertEqual(stored.count, 1)
        XCTAssertEqual(stored.first?["id"] as? String, "custom.local")
        let allowed = Set(["schemaVersion", "id", "title", "summary", "instructions", "category",
                           "recommendedAgent", "quickPrompts", "outputFormat"])
        XCTAssertTrue(Set(try XCTUnwrap(stored.first).keys).isSubset(of: allowed))
        let reloaded = NativeSkillStore(fileURL: file)
        XCTAssertNil(reloaded.error)
        XCTAssertEqual(reloaded.skills, store.skills)
        let json = try reloaded.exportSkill(skillID: "custom.local", markdown: false)
        let markdown = try reloaded.exportSkill(skillID: "custom.local", markdown: true)
        XCTAssertEqual(try reloaded.preview(json).skills.first?.instructions,
                       try reloaded.preview(markdown).skills.first?.instructions)
        XCTAssertTrue(markdown.hasPrefix("---"))
        let context = CapturedReadingContext(title: "Book", chapter: "Chapter", source: "Read. SECRET",
            chapterIndex: 0, chapterCount: 1, readOffset: 6, selection: NSRange(location: 0, length: 5))
        let prepared = reloaded.bridge.prepare(context, prompt: "Explain", skillID: "custom.local")
        XCTAssertTrue(prepared.contains("MARKER_LOCAL_METHOD"))
        XCTAssertTrue(prepared.contains("Not sent."))
        XCTAssertFalse(prepared.contains("SECRET"))
        XCTAssertEqual(try Data(contentsOf: file), bytes)
    }

    func testMalformedFutureBlankAndInvalidUTF8FilesArePreserved() throws {
        let samples = [Data("{broken".utf8), Data("".utf8), Data([0xff, 0xfe]),
                       Data("{\"schemaVersion\":999,\"skills\":[]}".utf8)]
        for original in samples {
            let file = temporaryFile()
            try write(original, to: file)
            let store = NativeSkillStore(fileURL: file)
            XCTAssertNotNil(store.error)
            let preview = try store.preview(skill())
            XCTAssertNotNil(store.error, "A local preview must not dismiss the stored-file error")
            XCTAssertThrowsError(try store.confirm(preview))
            XCTAssertThrowsError(try store.reload())
            XCTAssertEqual(try Data(contentsOf: file), original)
            XCTAssertFalse(store.skills.contains { $0.id.hasPrefix("custom.") })
        }
    }

    func testOversizedStorageIsPreservedBeforeStringDecoding() throws {
        let file = temporaryFile()
        let original = Data(repeating: 0xff, count: 2 * 1024 * 1024 + 1)
        try write(original, to: file)
        let store = NativeSkillStore(fileURL: file)
        XCTAssertEqual(store.error as? NativeSkillError, .storedFileTooLarge)
        let preview = try store.preview(skill())
        XCTAssertThrowsError(try store.confirm(preview)) { XCTAssertEqual($0 as? NativeSkillError, .storedFileTooLarge) }
        XCTAssertEqual(try Data(contentsOf: file), original)
    }

    func testInvalidAndUTF8OversizedImportsNeverWriteOrReplaceTheRegistry() throws {
        let file = temporaryFile()
        let store = NativeSkillStore(fileURL: file)
        let initialSkills = store.skills
        let invalid = ["{malformed", "{\"schemaVersion\":999,\"skills\":[]}",
                       String(repeating: "a", count: 64 * 1024 + 1), String(repeating: "界", count: 22_000)]
        for input in invalid {
            XCTAssertThrowsError(try store.preview(input))
            XCTAssertNil(store.pendingPreview)
            XCTAssertNil(store.error, "Import validation is not a storage failure")
            XCTAssertEqual(store.skills, initialSkills)
            XCTAssertFalse(FileManager.default.fileExists(atPath: file.deletingLastPathComponent().path))
        }
    }

    func testExportValidationAndStaleConfirmationDoNotChangeStorageHealth() throws {
        let store = NativeSkillStore(fileURL: temporaryFile())
        XCTAssertThrowsError(try store.exportSkill(skillID: "custom.missing", markdown: false))
        XCTAssertNil(store.error)
        let preview = try store.preview(skill())
        store.cancelPreview()
        XCTAssertThrowsError(try store.confirm(preview))
        XCTAssertNil(store.error)
    }

    func testConflictsCopyCustomAndBuiltInIDsWithoutOverwrite() throws {
        let file = temporaryFile()
        let store = NativeSkillStore(fileURL: file)
        try store.confirm(store.preview(skill(title: "Original")))
        let conflict = try store.preview(skill(title: "Imported"))
        XCTAssertEqual(conflict.conflictingIDs, ["custom.local"])
        try store.confirm(conflict)
        XCTAssertEqual(store.skills.first { $0.id == "custom.local" }?.title, "Original")
        XCTAssertEqual(store.skills.first { $0.id == "custom.local.copy1" }?.title, "Imported")
        let builtIn = try XCTUnwrap(store.skills.first { $0.id == "reading.general" })
        let builtInConflict = try store.preview(skill("reading.general", title: "Imported built-in"))
        XCTAssertEqual(builtInConflict.conflictingIDs, ["reading.general"])
        try store.confirm(builtInConflict)
        XCTAssertEqual(store.skills.first { $0.id == "reading.general" }, builtIn)
        XCTAssertEqual(store.skills.first { $0.id == "custom.reading.general" }?.title, "Imported built-in")
    }

    func testSecondStoreConfirmationMergesFreshDiskRatherThanOverwritingIt() throws {
        let file = temporaryFile()
        let first = NativeSkillStore(fileURL: file)
        let second = NativeSkillStore(fileURL: file)
        let pending = try second.preview(skill(title: "Second"))
        XCTAssertTrue(pending.conflictingIDs.isEmpty)
        try first.confirm(first.preview(skill(title: "First")))
        // Occupy the first copy ID too, after the second store's preview was shown.
        try first.confirm(first.preview(skill("custom.local.copy1", title: "Occupied copy")))
        try second.confirm(pending)
        let reloaded = NativeSkillStore(fileURL: file)
        XCTAssertEqual(reloaded.skills.first { $0.id == "custom.local" }?.title, "First")
        XCTAssertEqual(reloaded.skills.first { $0.id == "custom.local.copy1" }?.title, "Occupied copy")
        XCTAssertEqual(reloaded.skills.first { $0.id == "custom.local.copy2" }?.title, "Second")
        try first.reload()
        XCTAssertEqual(first.skills, reloaded.skills)
    }

    func testDamageAfterPreviewPreventsConfirmationAndKeepsWorkingRegistry() throws {
        let file = temporaryFile()
        let store = NativeSkillStore(fileURL: file)
        try store.confirm(store.preview(skill()))
        let working = store.skills
        let pending = try store.preview(skill("custom.next"))
        let damaged = Data("{\"schemaVersion\":999,\"skills\":[]}".utf8)
        try write(damaged, to: file)
        XCTAssertThrowsError(try store.confirm(pending))
        XCTAssertEqual(store.skills, working)
        XCTAssertThrowsError(try store.reload())
        XCTAssertEqual(store.skills, working)
        XCTAssertEqual(try Data(contentsOf: file), damaged)
    }

    func testReplacedFailedForeignAndCommittedPreviewsCannotConfirm() throws {
        let file = temporaryFile()
        let store = NativeSkillStore(fileURL: file)
        let old = try store.preview(skill())
        let replacement = try store.preview(skill("custom.other"))
        XCTAssertThrowsError(try store.confirm(old)) { XCTAssertEqual($0 as? NativeSkillError, .stalePreview) }
        let otherStore = NativeSkillStore(fileURL: file)
        XCTAssertThrowsError(try otherStore.confirm(replacement)) { XCTAssertEqual($0 as? NativeSkillError, .stalePreview) }
        XCTAssertThrowsError(try store.preview("broken"))
        XCTAssertThrowsError(try store.confirm(replacement)) { XCTAssertEqual($0 as? NativeSkillError, .stalePreview) }
        let current = try store.preview(skill())
        try store.confirm(current)
        let committed = try Data(contentsOf: file)
        XCTAssertThrowsError(try store.confirm(current)) { XCTAssertEqual($0 as? NativeSkillError, .stalePreview) }
        XCTAssertEqual(try Data(contentsOf: file), committed)
    }

    func testWriteFailureKeepsRegistryAndPendingPreview() throws {
        let file = temporaryFile()
        let store = NativeSkillStore(fileURL: file)
        let pending = try store.preview(skill())
        let working = store.skills
        // A file occupying the intended parent deterministically prevents storage creation.
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent().deletingLastPathComponent(),
                                                withIntermediateDirectories: true)
        let blocker = Data("keep this file".utf8)
        try blocker.write(to: file.deletingLastPathComponent())
        XCTAssertThrowsError(try store.confirm(pending))
        XCTAssertEqual(store.skills, working)
        XCTAssertEqual(store.pendingPreview?.id, pending.id)
        XCTAssertNotNil(store.error)
        XCTAssertEqual(try Data(contentsOf: file.deletingLastPathComponent()), blocker)
    }
}
#else
@MainActor
final class NativeSkillStoreUnavailableTests: XCTestCase {
    func testSourceOnlyExplicitlyRejectsSkillOperationsAndPreservesStorage() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let file = directory.appendingPathComponent("skills.json")
        let original = Data("future opaque stored bytes".utf8)
        try original.write(to: file)
        let store = NativeSkillStore(fileURL: file)
        XCTAssertFalse(store.isAvailable)
        XCTAssertTrue(store.skills.isEmpty)
        XCTAssertEqual(store.error as? NativeSkillError, .sharedCoreUnavailable)
        XCTAssertThrowsError(try store.preview("{}")) { XCTAssertEqual($0 as? NativeSkillError, .sharedCoreUnavailable) }
        XCTAssertThrowsError(try store.reload()) { XCTAssertEqual($0 as? NativeSkillError, .sharedCoreUnavailable) }
        XCTAssertThrowsError(try store.exportSkill(skillID: "custom.local", markdown: false)) {
            XCTAssertEqual($0 as? NativeSkillError, .sharedCoreUnavailable)
        }
        XCTAssertThrowsError(try SharedCoreBridge(storedDefinitions: "{}")) {
            XCTAssertEqual($0 as? NativeSkillError, .sharedCoreUnavailable)
        }
        store.cancelPreview()
        XCTAssertNil(store.pendingPreview)
        XCTAssertEqual(try Data(contentsOf: file), original)
    }
}
#endif
