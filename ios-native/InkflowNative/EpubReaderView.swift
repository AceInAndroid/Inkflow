import SwiftUI

struct EpubReaderView: View {
    let book: NativeBook
    @EnvironmentObject private var library: LibraryStore
    @Environment(\.interfaceLanguage) private var language
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var session = EpubReaderSession()
    @StateObject private var speech = SpeechController()
    @State private var fontSize: Double
    @State private var failure: LibraryFailure?
    @State private var loadRequest = UUID()
    @State private var choosingChapter = false
    @State private var choosingPage = false
    @State private var pageInput = ""
    @State private var pageTurn = 0
    @State private var pageIndex = 0
    @State private var pageCount = 0
    @State private var visibleStart = 0
    @State private var visibleEnd = 0
    @State private var selection = NSRange(location: 0, length: 0)
    @State private var requestedPage: ReaderPageRequest?
    @State private var captured: CapturedReadingContext?

    init(book: NativeBook) {
        self.book = book
        _fontSize = State(initialValue: ReadingLocation.fontSize(book.readerFontSize))
    }
    private func chapterTitle(_ index: Int) -> String {
        guard let chapter = session.publication?.chapters[index], !chapter.title.isEmpty else {
            return "\(InterfaceText.chapters.text(language)) \(index + 1)"
        }
        return chapter.title
    }
    private var speakingText: String {
        guard let display = session.display else { return "" }
        let text = display.text as NSString
        if selection.length > 0, selection.location != NSNotFound, NSMaxRange(selection) <= text.length { return text.substring(with: selection).replacingOccurrences(of: "\u{fffc}", with: "") }
        return text.substring(from: min(visibleStart, text.length)).replacingOccurrences(of: "\u{fffc}", with: "")
    }
    var body: some View {
        Group {
            if let failure {
                ContentUnavailableView {
                    Label(InterfaceText.openError.text(language), systemImage: "exclamationmark.triangle")
                } description: { Text(failure.message(language)) }
                actions: { Button(InterfaceText.retry.text(language)) { loadRequest = UUID() } }
            } else if let display = session.display, let publication = session.publication {
                TextKitReader(text: display.text, fontSize: fontSize, initialOffset: display.initialOffset, pageTurn: pageTurn,
                    onPage: { range, index, count, anchor in
                        guard let position = session.position(token: display.id, anchor: anchor) else { return }
                        visibleStart = range.location; visibleEnd = NSMaxRange(range)
                        pageIndex = index; pageCount = count; speech.stop()
                        let progress = (Double(display.index) + Double(visibleEnd) / Double(max(1, display.text.utf16.count))) / Double(publication.chapters.count)
                        library.updateEPUBPosition(id: book.id, position: position, progress: progress)
                    }, onSelection: { if session.accepts(display.id) { selection = $0 } }, requestedPage: requestedPage, illustrations: display.illustrations)
                    .id(display.id)
            } else { ProgressView(InterfaceText.opening.text(language)) }
        }
        .navigationTitle(book.title).navigationBarTitleDisplayMode(.inline)
        .safeAreaInset(edge: .top) {
            Text(InterfaceText.simplifiedEPUB.text(language)).font(.caption).foregroundStyle(.secondary)
                .frame(maxWidth: .infinity).padding(8).background(.bar)
        }
        .safeAreaInset(edge: .bottom) {
            if let display = session.display, let publication = session.publication {
                VStack(spacing: 8) {
                    Text("\(chapterTitle(display.index)) · \(display.index + 1)/\(publication.chapters.count)")
                        .font(.caption).lineLimit(1)
                    HStack {
                        Button(InterfaceText.previous.text(language), systemImage: "chevron.left") {
                            if pageIndex > 0 { pageTurn -= 1 }
                            else { go(display.index - 1, atEnd: true) }
                        }.disabled(pageCount == 0 || (display.index == 0 && pageIndex == 0))
                        Spacer()
                        Text("\(pageCount == 0 ? 0 : pageIndex + 1) / \(pageCount)").font(.caption.monospacedDigit())
                        Spacer()
                        Button(InterfaceText.next.text(language), systemImage: "chevron.right") {
                            if pageIndex + 1 < pageCount { pageTurn += 1 }
                            else { go(display.index + 1) }
                        }.disabled(pageCount == 0 || (display.index + 1 == publication.chapters.count && pageIndex + 1 >= pageCount))
                    }
                    HStack {
                        Button(InterfaceText.smallerType.text(language), systemImage: "textformat.size.smaller") { fontSize = max(14, fontSize - 2) }.labelStyle(.iconOnly)
                        Button(InterfaceText.largerType.text(language), systemImage: "textformat.size.larger") { fontSize = min(36, fontSize + 2) }.labelStyle(.iconOnly)
                        Spacer()
                        Button((speech.isSpeaking ? InterfaceText.stop : .listen).text(language), systemImage: speech.isSpeaking ? "stop.fill" : "speaker.wave.2") {
                            speech.toggle(speakingText)
                        }.disabled(speakingText.isEmpty)
                        Button(InterfaceText.context.text(language), systemImage: "text.quote") {
                            captured = CapturedReadingContext(title: book.title, chapter: chapterTitle(display.index),
                                source: display.text, chapterIndex: display.index, chapterCount: publication.chapters.count,
                                readOffset: visibleEnd, selection: selection)
                        }.disabled(visibleEnd == 0)
                    }
                }.buttonStyle(.bordered).padding(.horizontal).padding(.vertical, 8).background(.bar)
            }
        }
        .toolbar {
            ToolbarItemGroup(placement: .primaryAction) {
                Button(InterfaceText.chapters.text(language), systemImage: "list.bullet") { choosingChapter = true }.disabled(session.publication == nil)
                Button(InterfaceText.jumpToPage.text(language), systemImage: "number.square") { pageInput = String(pageIndex + 1); choosingPage = true }.disabled(pageCount == 0)
            }
        }
        .sheet(isPresented: $choosingChapter) {
            NavigationStack {
                if let publication = session.publication {
                    List(publication.toc) { entry in
                        Button {
                            go(entry.chapterIndex, offset: entry.offset); choosingChapter = false
                        } label: {
                            Text(entry.title.isEmpty ? chapterTitle(entry.chapterIndex) : entry.title)
                                .padding(.leading, CGFloat(min(8, max(0, entry.depth))) * 12)
                        }
                    }.navigationTitle(InterfaceText.chapters.text(language))
                        .toolbar { Button(InterfaceText.done.text(language)) { choosingChapter = false } }
                }
            }
        }
        .sheet(isPresented: Binding(get: { captured != nil }, set: { if !$0 { captured = nil } })) {
            if let captured { ContextPreparationView(context: captured, initialPrompt: InterfaceText.defaultQuestion.text(language)) }
        }
        .alert(InterfaceText.jumpToPage.text(language), isPresented: $choosingPage) {
            TextField(InterfaceText.pageNumber.text(language), text: $pageInput).keyboardType(.numberPad)
            Button(InterfaceText.jumpToPage.text(language)) {
                guard let number = ReadingLocation.pageNumber(pageInput, count: pageCount) else { return }
                speech.stop(); selection = NSRange(location: 0, length: 0); requestedPage = ReaderPageRequest(number: number)
            }.disabled(ReadingLocation.pageNumber(pageInput, count: pageCount) == nil)
            Button(InterfaceText.cancel.text(language), role: .cancel) { }
        } message: { Text("1 – \(pageCount)") }
        .task(id: loadRequest) { await load() }
        .onChange(of: fontSize) { _, value in library.updateFontSize(id: book.id, value: value) }
        .onChange(of: scenePhase) { _, phase in if phase != .active { speech.stop(); library.flush() } }
        .onDisappear { speech.stop(); session.invalidate(); library.flush() }
    }
    private func load() async {
        let token = session.beginLoad(); failure = nil; resetControls()
        do {
            let saved = library.books.first(where: { $0.id == book.id }) ?? book
            let publication = try await library.loadEPUB(for: saved)
            try Task.checkCancellation()
            if try session.completeLoad(publication, position: saved.epubPosition, token: token) { library.markOpened(id: book.id) }
        } catch is CancellationError { }
        catch { if session.isLoading(token) { failure = LibraryFailure(operation: .openError, cause: error) } }
    }
    private func resetControls() {
        speech.stop(); selection = NSRange(location: 0, length: 0)
        visibleStart = 0; visibleEnd = 0; pageIndex = 0; pageCount = 0; pageTurn = 0; requestedPage = nil
    }
    private func go(_ index: Int, offset: Int = 0, atEnd: Bool = false) {
        guard let publication = session.publication, publication.chapters.indices.contains(index) else { return }
        resetControls(); session.activate(index: index, offset: offset, atEnd: atEnd)
        if let display = session.display, let position = session.position(token: display.id, anchor: display.initialOffset) {
            library.updateEPUBPosition(id: book.id, position: position,
                progress: (Double(index) + Double(position.utf16Offset) / Double(max(1, display.text.utf16.count))) / Double(publication.chapters.count))
        }
    }
}
