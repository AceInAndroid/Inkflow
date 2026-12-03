import SwiftUI
import UniformTypeIdentifiers

/// Import, preview and selection are local. Only the parent's explicit Prepare captures a request.
struct NativeSkillLibraryView: View {
    @ObservedObject var store: NativeSkillStore
    @Environment(\.interfaceLanguage) private var language
    @Environment(\.dismiss) private var dismiss
    @State private var text = ""
    @FocusState private var editing: Bool
    @State private var importError = false
    @State private var saved = false
    @State private var exported = ""
    @State private var importingFile = false
    @State private var readingFile = false
    @State private var fileReadFailed = false
    @State private var fileTask: Task<Void, Never>?


    var body: some View {
        NavigationStack {
            Form {
                if store.isAvailable {
                    Section(InterfaceText.importSkill.text(language)) {
                        Text(InterfaceText.skillPasteHelp.text(language)).font(.callout)
                        Button(InterfaceText.skillChooseFile.text(language)) {
                            editing = false
                            importingFile = true
                        }.disabled(readingFile)
                            .accessibilityIdentifier("skill.chooseFile")
                        if readingFile {
                            ProgressView(InterfaceText.skillReadingFile.text(language))
                            Button(InterfaceText.cancel.text(language)) { cancelFileRead() }
                        }
                        if fileReadFailed {
                            Text(InterfaceText.skillFileError.text(language)).foregroundStyle(.red)
                                .accessibilityIdentifier("skill.fileError")
                        }
                        TextEditor(text: $text)
                            .focused($editing)
                            .disabled(readingFile)
                            .frame(minHeight: 150)
                            .autocorrectionDisabled()
                            .textInputAutocapitalization(.never)
                            .accessibilityLabel(InterfaceText.skillInstructions.text(language))
                            .accessibilityIdentifier("skill.importText")
                            .onChange(of: text) { _, _ in
                                store.cancelPreview()
                                importError = false
                                saved = false
                                fileReadFailed = false
                            }
                        Button(InterfaceText.skillPreview.text(language)) {
                            editing = false
                            do {
                                try store.preview(text)
                                importError = false
                                saved = false
                            } catch { importError = true }
                        }
                        .disabled(readingFile || text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        .accessibilityIdentifier("skill.preview")
                        if importError {
                            Text(InterfaceText.skillImportError.text(language)).foregroundStyle(.red)
                        }
                    }
                    if let preview = store.pendingPreview {
                        Section(InterfaceText.skillPreview.text(language)) {
                            Text(InterfaceText.skillPreviewNotice.text(language))
                            if !preview.conflictingIDs.isEmpty {
                                Text(InterfaceText.skillConflictCopy.text(language))
                            }
                            ForEach(preview.skills) { skill in
                                VStack(alignment: .leading, spacing: 8) {
                                    Text(skill.title).font(.headline)
                                    Text(skill.id).font(.caption).foregroundStyle(.secondary)
                                    if !skill.summary.isEmpty { Text(skill.summary) }
                                    Text(skill.instructions).textSelection(.enabled)
                                }.accessibilityElement(children: .contain)
                            }
                            Button(InterfaceText.skillConfirmImport.text(language)) {
                                do {
                                    try store.confirm(preview)
                                    importError = false
                                    saved = true
                                } catch { importError = true }
                            }.accessibilityIdentifier("skill.confirm")
                            Button(InterfaceText.cancel.text(language)) { store.cancelPreview() }
                        }
                    }
                    if saved { Section { Text(InterfaceText.skillSaved.text(language)).accessibilityIdentifier("skill.saved") } }
                    if store.error != nil {
                        Section { Text(InterfaceText.skillStorageError.text(language)).foregroundStyle(.red) }
                    }
                    Section(InterfaceText.customSkills.text(language)) {
                        ForEach(store.skills.filter { $0.id.hasPrefix("custom.") }) { skill in
                            VStack(alignment: .leading, spacing: 8) {
                                Text(skill.title).font(.headline)
                                Text(skill.summary)
                                VStack(alignment: .leading) {
                                    exportButton(skill, markdown: false)
                                    exportButton(skill, markdown: true)
                                }.buttonStyle(.bordered)
                            }
                        }
                    }
                    if !exported.isEmpty {
                        Section(InterfaceText.skillExported.text(language)) {
                            Text(exported).textSelection(.enabled)
                            ShareLink(item: exported)
                        }
                    }
                } else {
                    Section { Text(InterfaceText.skillUnavailable.text(language)) }
                }
            }
            .accessibilityIdentifier("skill.form")
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle(InterfaceText.customSkills.text(language))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItemGroup(placement: .keyboard) {
                    Spacer()
                    Button(InterfaceText.done.text(language)) { editing = false }
                        .accessibilityIdentifier("skill.dismissKeyboard")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(InterfaceText.done.text(language)) { store.cancelPreview(); dismiss() }
                        .accessibilityIdentifier("skill.done")
                }
            }
        }
        .fileImporter(isPresented: $importingFile,
                      allowedContentTypes: [.json, .plainText, UTType(filenameExtension: "md") ?? .plainText,
                                            UTType(filenameExtension: "markdown") ?? .plainText]) { result in
            switch result {
            case .success(let source): readFile(source)
            case .failure(let error):
                if (error as NSError).code != NSUserCancelledError { fileReadFailed = true }
            }
        }
        .onDisappear { cancelFileRead(); store.cancelPreview() }
    }

    private func cancelFileRead() {
        fileTask?.cancel()
        fileTask = nil
        readingFile = false
    }

    private func readFile(_ source: URL) {
        cancelFileRead()
        editing = false
        store.cancelPreview()
        fileReadFailed = false
        saved = false
        readingFile = true
        // File-provider coordination can block. Only publish the small validated input
        // back on the main actor; a cancelled/dismissed read cannot replace the draft.
        fileTask = Task { @MainActor in
            let worker = Task.detached(priority: .userInitiated) { try NativeSkillFile.read(source) }
            do {
                let input = try await worker.value
                try Task.checkCancellation()
                text = input
            } catch {
                if !Task.isCancelled { fileReadFailed = true }
            }
            if !Task.isCancelled {
                readingFile = false
                fileTask = nil
            }
        }
    }

    private func exportButton(_ skill: NativeSkill, markdown: Bool) -> some View {
        Button((markdown ? InterfaceText.skillExportMarkdown : .skillExportJson).text(language)) {
            do { exported = try store.exportSkill(skillID: skill.id, markdown: markdown) }
            catch { importError = true }
        }
    }
}

extension NativeSkill {
    /// Built-in IDs localize display only; user definitions and persisted identifiers stay verbatim.
    func displayTitle(_ language: InterfaceLanguage) -> String {
        let label: InterfaceText
        switch id {
        case "reading.general": label = .skillGeneral
        case "reading.socratic": label = .skillSocratic
        case "reading.argument": label = .skillArgument
        case "reading.characters": label = .skillCharacters
        case "reading.history": label = .skillHistory
        case "reading.language": label = .skillLanguage
        case "reading.recap": label = .skillRecap
        case "reading.concepts": label = .skillConcepts
        case "reading.critical": label = .skillCritical
        case "reading.reflect": label = .skillReflect
        default: return title
        }
        return label.text(language)
    }
}
