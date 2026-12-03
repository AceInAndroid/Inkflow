import Foundation
#if INKFLOW_SHARED_CORE
import InkflowCore
#endif

struct NativeSkill: Identifiable, Equatable {
    let id: String
    let title: String
    let summary: String
}

/// The import sheet can inspect the full method before any definitions are saved.
struct NativeSkillDefinition: Identifiable, Equatable {
    let id: String
    let title: String
    let summary: String
    let instructions: String
}

enum NativeSkillError: Error, Equatable {
    case sharedCoreUnavailable
    case invalidStoredUTF8
    case storedFileTooLarge
    case stalePreview
}

struct NativeSkillImportPreview: Identifiable {
    let id = UUID()
    let skills: [NativeSkillDefinition]
    let conflictingIDs: Set<String>
    // Retain the exact bounded input so confirmation can recheck the latest registry.
    let sourceText: String
    #if INKFLOW_SHARED_CORE
    fileprivate let sharedPreview: SkillImportPreview
    #endif
}

struct CapturedReadingContext {
    let title: String
    let chapter: String
    let source: String
    let chapterIndex: Int
    let chapterCount: Int
    let readOffset: Int
    let selection: NSRange
}

/// Source-only builds intentionally have no substitute skill list or prompt assembler.
struct SharedCoreBridge {
    #if INKFLOW_SHARED_CORE
    private let core: InkflowCoreApi
    #endif

    init() {
        #if INKFLOW_SHARED_CORE
        core = InkflowCoreApi()
        #endif
    }

    init(storedDefinitions: String) throws {
        #if INKFLOW_SHARED_CORE
        core = try InkflowCoreApi().withStoredReadingSkills(storedDefinitions: storedDefinitions)
        #else
        throw NativeSkillError.sharedCoreUnavailable
        #endif
    }

    var isLinked: Bool {
        #if INKFLOW_SHARED_CORE
        true
        #else
        false
        #endif
    }
    func skills() -> [NativeSkill] {
        #if INKFLOW_SHARED_CORE
        core.readingSkills().map { NativeSkill(id: $0.id, title: $0.title, summary: $0.summary) }
        #else
        []
        #endif
    }
    func previewReadingSkills(_ text: String) throws -> NativeSkillImportPreview {
        #if INKFLOW_SHARED_CORE
        // The shared codec checks the 64 KiB bound before parsing; no native decoder.
        let preview = try core.previewReadingSkills(text: text)
        return NativeSkillImportPreview(
            skills: preview.skills.map {
                NativeSkillDefinition(id: $0.id, title: $0.title, summary: $0.summary, instructions: $0.instructions)
            }, conflictingIDs: Set(preview.conflictingIds), sourceText: text, sharedPreview: preview)
        #else
        throw NativeSkillError.sharedCoreUnavailable
        #endif
    }

    func mergeReadingSkills(_ preview: NativeSkillImportPreview) throws -> String {
        #if INKFLOW_SHARED_CORE
        // Importing a method can only create a copy; it never replaces an existing method.
        return try core.mergeReadingSkills(preview: preview.sharedPreview, overwrite: false)
        #else
        throw NativeSkillError.sharedCoreUnavailable
        #endif
    }

    func exportSkill(skillID: String, markdown: Bool) throws -> String {
        #if INKFLOW_SHARED_CORE
        return try core.exportReadingSkill(skillId: skillID, markdown: markdown)
        #else
        throw NativeSkillError.sharedCoreUnavailable
        #endif
    }

    func prepare(_ context: CapturedReadingContext, prompt: String, skillID: String) -> String {
        #if INKFLOW_SHARED_CORE
        let result = core.prepareReadingRequest(
            requestId: UUID().uuidString, bookTitle: context.title, bookAuthor: "", chapterTitle: context.chapter,
            sourceText: context.source, chapterIndex: Int32(context.chapterIndex), chapterCount: Int32(context.chapterCount),
            readOffset: Int32(context.readOffset), selectedStart: Int32(context.selection.location),
            selectedEnd: Int32(context.selection.location + context.selection.length), prompt: prompt,
            skillId: skillID, workload: "reading.chat", preferChinese: false, userAuthorized: true)
        guard result.isValid else { return result.error }
        return "Shared core prepared \(result.workload)\nSkill: \(result.skillId)\nCaptured progress: \(Int(result.readingProgress * 100))%\n\n\(result.systemPrompt)\n\nUser request:\n\(result.prompt)\n\nNot sent. This starter has no configured provider transport. Future sends must use InkflowCoreApi.execute → AiRequestGateway."
        #else
        return "Shared core is not linked in this source-only build. See ios-native/README.md for the SharedCore scheme."
        #endif
    }
}
