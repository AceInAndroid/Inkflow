import Foundation
import Combine

/// Current-device portable definitions only. No provider, task, permission, or reading state is saved.
@MainActor
final class NativeSkillStore: ObservableObject {
    @Published private(set) var bridge = SharedCoreBridge()
    /// Storage load/save health; import/export validation failures are thrown to the caller.
    @Published private(set) var error: Error?
    @Published private(set) var pendingPreview: NativeSkillImportPreview?

    let fileURL: URL
    var skills: [NativeSkill] { bridge.skills() }
    var isAvailable: Bool { bridge.isLinked }
    private static let maximumStoredBytes = 2 * 1024 * 1024

    init(fileURL: URL? = nil) {
        self.fileURL = fileURL ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("NativeReadingSkills", isDirectory: true)
            .appendingPathComponent("skills.json")
        do { try reload() } catch { /* reload publishes the failure and preserves the file. */ }
    }

    /// Preview and cancellation touch only memory, even if a stored file is damaged.
    @discardableResult
    func preview(_ text: String) throws -> NativeSkillImportPreview {
        // A failed replacement preview must not leave an older import confirmable.
        pendingPreview = nil
        let result = try bridge.previewReadingSkills(text)
        pendingPreview = result
        return result
    }

    func cancelPreview() { pendingPreview = nil }

    func confirm(_ preview: NativeSkillImportPreview) throws {
        guard pendingPreview?.id == preview.id else { throw NativeSkillError.stalePreview }
        do {
            // Another panel/store may have saved since preview. Always merge its latest definitions.
            // Invalid/future files fail here before any directory creation or file replacement.
            let fresh = try readBridge()
            let checked = try fresh.previewReadingSkills(preview.sourceText)
            let definitions = try fresh.mergeReadingSkills(checked)
            let configured = try SharedCoreBridge(storedDefinitions: definitions)
            let directory = fileURL.deletingLastPathComponent()
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            // This store deliberately stays local to the current device, outside device backups.
            var localDirectory = directory
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try localDirectory.setResourceValues(values)
            try Data(definitions.utf8).write(to: fileURL, options: .atomic)
            // Publish only after the atomic write succeeds, retaining the same registry for prepare.
            bridge = configured
            pendingPreview = nil
            error = nil
        } catch {
            self.error = error
            throw error
        }
    }

    func reload() throws {
        do {
            let loaded = try readBridge()
            bridge = loaded
            error = nil
        } catch {
            // Keep a previously working registry, but never turn a damaged file into an empty one.
            self.error = error
            throw error
        }
    }

    func exportSkill(skillID: String, markdown: Bool) throws -> String {
        try bridge.exportSkill(skillID: skillID, markdown: markdown)
    }

    private func readBridge() throws -> SharedCoreBridge {
        guard bridge.isLinked else { throw NativeSkillError.sharedCoreUnavailable }
        let handle: FileHandle
        do { handle = try FileHandle(forReadingFrom: fileURL) }
        catch let error as CocoaError where error.code == .fileReadNoSuchFile || error.code == .fileNoSuchFile {
            return SharedCoreBridge()
        }
        defer { try? handle.close() }
        // Bound allocation before UTF-8 conversion. The shared codec validates storage syntax/schema.
        let data = try handle.read(upToCount: Self.maximumStoredBytes + 1) ?? Data()
        guard data.count <= Self.maximumStoredBytes else { throw NativeSkillError.storedFileTooLarge }
        guard let text = String(data: data, encoding: .utf8) else { throw NativeSkillError.invalidStoredUTF8 }
        return try SharedCoreBridge(storedDefinitions: text)
    }
}
