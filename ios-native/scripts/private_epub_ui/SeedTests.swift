import XCTest
import SwiftUI
import CryptoKit
@testable import InkflowNative

/// Only compiled in the temporary, separately identified validation application.
@MainActor
final class PrivateEPUBSeedTests: XCTestCase {
    func testImportAndRenderedSource() async throws {
        continueAfterFailure = false
        let documents = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        let input = documents.appendingPathComponent("validation-input.epub")
        let data = try Data(contentsOf: input)
        XCTAssertTrue(data.count == 651242, "Authorized input size")
        XCTAssertTrue(epubDigest(data) == "db667ee3625a0a78667fefa0d5435d4bfec520b1182fae37ce166226166e7f76", "Authorized input digest")
        let library = LibraryStore()
        XCTAssertTrue(library.books.isEmpty, "Isolated library must start empty")
        let imports = await library.importFilesAsync([input])
        XCTAssertTrue(imports.count == 1 && imports[0].failure == nil, "Actual LibraryStore import")
        let book = try XCTUnwrap(imports.first?.book)
        let publication = try await library.loadEPUB(for: book)
        let candidates = publication.chapters.indices.filter { !publication.chapters[$0].illustrations.isEmpty }
        let chapterIndex = try XCTUnwrap(candidates.max { publication.chapters[$0].text.utf16.count < publication.chapters[$1].text.utf16.count })
        let chapter = publication.chapters[chapterIndex]
        let illustration = try XCTUnwrap(chapter.illustrations.first)
        let position = try XCTUnwrap(publication.position(chapter: chapterIndex, offset: illustration.offset))
        library.updateEPUBPosition(id: book.id, position: position, progress: 0.25)
        library.flush()
        let preferences = AppPreferences()
        preferences.selectedTab = .library
        preferences.languageChoice = .en
        preferences.theme = .light
        let window = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap(\.windows).first { $0.isKeyWindow })
        let originalRoot = window.rootViewController
        defer { window.rootViewController = originalRoot }
        let reader = NavigationStack { EpubReaderView(book: library.books[0]) }
            .environmentObject(library).environment(\.interfaceLanguage, InterfaceLanguage.en)
        window.rootViewController = UIHostingController(rootView: reader)
        window.makeKeyAndVisible()
        func findReader(_ view: UIView) -> PagedTextView? {
            if let view = view as? PagedTextView { return view }
            return view.subviews.lazy.compactMap { findReader($0) }.first
        }
        var rendered: PagedTextView?
        for _ in 0..<150 {
            window.layoutIfNeeded()
            if let view = findReader(window), !view.attributedText.string.isEmpty { rendered = view; break }
            try await Task.sleep(for: .milliseconds(100))
        }
        let view = try XCTUnwrap(rendered, "Production SwiftUI reader must render in an actual window")
        let inset = view.textContainerInset
        let size = CGSize(width: view.bounds.width - inset.left - inset.right, height: view.bounds.height - inset.top - inset.bottom)
        let attributed = EpubAttributedText.make(chapter.text, illustrations: chapter.illustrations, size: size, font: try XCTUnwrap(view.font))
        let layout = TextPageLayout.paginate(attributed, size: size)
        let range = layout.ranges[layout.pageIndex(containing: illustration.offset)]
        XCTAssertTrue(view.attributedText.string == (chapter.text as NSString).substring(with: range), "Rendered page equals the exact canonical UTF-16 slice")
        XCTAssertTrue(NSLocationInRange(illustration.offset, range), "Source illustration anchor belongs to visible page")
        var attachmentCount = 0
        var visibleImage: (UIImage, CGRect)?
        view.attributedText.enumerateAttribute(.attachment, in: NSRange(location: 0, length: view.attributedText.length)) { value, localRange, _ in
            guard let attachment = value as? NSTextAttachment else { return }
            attachmentCount += 1
            let source = chapter.illustrations.first { $0.offset == range.location + localRange.location }
            XCTAssertTrue(source != nil, "Visible attachment has canonical source identity")
            let image = attachment.image?.cgImage
            XCTAssertTrue(image != nil && image?.width == source?.raster.image.width && image?.height == source?.raster.image.height, "Decoded raster dimensions survive rendering")
            let actualBytes = image?.dataProvider?.data as Data?
            let sourceBytes = source?.raster.image.dataProvider?.data as Data?
            XCTAssertTrue(actualBytes != nil && actualBytes == sourceBytes, "Rendered attachment pixels equal the decoded source raster")
            XCTAssertTrue(attachment.bounds.width <= size.width && attachment.bounds.height < size.height, "Illustration fits the actual container")
            if let image = attachment.image,
               let start = view.position(from: view.beginningOfDocument, offset: localRange.location),
               let end = view.position(from: start, offset: localRange.length),
               let selection = view.textRange(from: start, to: end) {
                let rect = view.convert(view.firstRect(for: selection), to: window)
                visibleImage = (image, CGRect(origin: rect.origin, size: attachment.bounds.size))
            }
        }
        XCTAssertTrue(attachmentCount > 0, "Actual private illustration is present")
        let manager = try XCTUnwrap(view.textLayoutManager)
        let content = try XCTUnwrap(manager.textContentManager)
        manager.enumerateTextLayoutFragments(from: content.documentRange.location, options: [.ensuresLayout]) { fragment in
            for line in fragment.textLineFragments where line.characterRange.length > 0 {
                XCTAssertTrue(fragment.layoutFragmentFrame.minY + line.typographicBounds.maxY <= size.height + 0.5, "Visible TextKit lines fit vertically")
            }
            return true
        }
        let screenshot = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in window.drawHierarchy(in: window.bounds, afterScreenUpdates: true) }
        try XCTUnwrap(screenshot.pngData()).write(to: documents.appendingPathComponent("private-render.png"), options: .atomic)
        // Compare the actual window pixels with the decoded illustration, not just its attachment object.
        let (image, rect) = try XCTUnwrap(visibleImage, "Visible attachment rectangle")
        XCTAssertTrue(window.bounds.contains(rect) && rect.width > 20 && rect.height > 20, "Illustration is on screen")
        func samples(_ image: CGImage) throws -> [UInt8] {
            var pixels = [UInt8](repeating: 0, count: 64 * 64 * 4)
            try pixels.withUnsafeMutableBytes { bytes in
                let context = try XCTUnwrap(CGContext(data: bytes.baseAddress, width: 64, height: 64,
                    bitsPerComponent: 8, bytesPerRow: 64 * 4, space: CGColorSpaceCreateDeviceRGB(),
                    bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
                context.draw(image, in: CGRect(x: 0, y: 0, width: 64, height: 64))
            }
            return pixels
        }
        let expectedPixels = try samples(XCTUnwrap(image.cgImage))
        let channels = expectedPixels.indices.filter { $0 % 4 != 3 }
        let blankError = channels.reduce(0.0) { $0 + abs(255 - Double(expectedPixels[$1])) } / Double(channels.count)
        var imageError = Double.infinity
        // firstRect describes the text line box, including font descent. Search only that
        // line's vertical neighborhood using the attachment's exact drawn dimensions.
        let radius = Int(ceil(try XCTUnwrap(view.font).lineHeight * screenshot.scale))
        for delta in -radius...radius {
            let candidate = rect.offsetBy(dx: 0, dy: CGFloat(delta) / screenshot.scale)
            guard window.bounds.contains(candidate),
                  let crop = screenshot.cgImage?.cropping(to: CGRect(
                    x: candidate.minX * screenshot.scale, y: candidate.minY * screenshot.scale,
                    width: candidate.width * screenshot.scale, height: candidate.height * screenshot.scale)) else { continue }
            let actualPixels = try samples(crop)
            let error = channels.reduce(0.0) { $0 + abs(Double(actualPixels[$1]) - Double(expectedPixels[$1])) } / Double(channels.count)
            imageError = min(imageError, error)
        }
        try JSONSerialization.data(withJSONObject: ["error": imageError, "blank": blankError,
            "x": rect.minX, "y": rect.minY, "width": rect.width, "height": rect.height,
            "scale": screenshot.scale, "radius": radius])
            .write(to: documents.appendingPathComponent("private-image-metrics.json"), options: .atomic)
        XCTAssertTrue(imageError < 20 && imageError < blankError * 0.35,
            "Actual screenshot pixels must match the private source illustration rather than a blank page")
        // This oracle is private local evidence, never a repository fixture or a log.
        let oracle: [String: Any] = ["chapters": publication.chapters.map { ["text": $0.text, "hash": $0.hash, "path": $0.path] },
            "chapterCount": publication.chapters.count, "illustrationCount": publication.chapters.reduce(0) { $0 + $1.illustrations.count },
            "renderedAttachments": attachmentCount, "renderedRangeStart": range.location, "renderedRangeLength": range.length,
            "renderedWidth": view.bounds.width, "renderedHeight": view.bounds.height,
            "screenshotImageMeanAbsoluteError": imageError, "blankImageMeanAbsoluteError": blankError,
            "screenshotImageMatchesSource": imageError < 20 && imageError < blankError * 0.35]
        try JSONSerialization.data(withJSONObject: oracle).write(to: documents.appendingPathComponent("private-oracle.json"), options: .atomic)
        library.flush()
    }
}
