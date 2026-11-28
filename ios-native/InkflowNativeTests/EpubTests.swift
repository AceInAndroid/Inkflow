import XCTest
import ZIPFoundation
import ImageIO
import CoreGraphics
#if canImport(UIKit)
import UIKit
#endif
@testable import InkflowNative

/// All texts are tiny original test fixtures. No real publication content is included.
final class EpubTests: XCTestCase {
    private var directory: URL!
    override func setUpWithError() throws {
        directory = FileManager.default.temporaryDirectory.appendingPathComponent("inkflow-epub-tests-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    }
    override func tearDownWithError() throws { try FileManager.default.removeItem(at: directory) }
    private func html(_ body: String, head: String = "") -> String {
        "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>原文 Chapter</title>\(head)</head><body>\(body)</body></html>"
    }
    private func fixture(body: String = "<p id=\"start\">Visible 👩‍💻 é 中文 한국어.</p>", second: String? = nil,
                         repeatSpine: Bool = false, metadata: String = "", head: String = "",
                         extras: [String: String] = [:], ncx: Bool = false,
                         mediaType: String = "application/xhtml+xml", missing: Bool = false,
                         binary: [String: Data] = [:], spineCopies: Int = 0) throws -> URL {
        let url = directory.appendingPathComponent("\(UUID().uuidString).epub")
        let archive = try Archive(url: url, accessMode: .create)
        let chapter2 = second == nil ? "" : "<item id=\"two\" href=\"two.xhtml\" media-type=\"application/xhtml+xml\"/>"
        let spine2 = second == nil ? "" : "<itemref idref=\"two\"/>"
        let duplicate = String(repeating: "<itemref idref=\"one\"/>", count: spineCopies + (repeatSpine ? 1 : 0))
        let navigation = ncx ? "<item id=\"nav\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>" : "<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>"
        let css = extras.keys.filter { $0.hasSuffix(".css") }.sorted().enumerated().map {
            "<item id=\"css\($0.offset)\" href=\"\($0.element.replacingOccurrences(of: "OPS/", with: ""))\" media-type=\"text/css\"/>"
        }.joined()
        let images = binary.keys.sorted().enumerated().map {
            "<item id=\"image\($0.offset)\" href=\"\($0.element.replacingOccurrences(of: "OPS/", with: ""))\" media-type=\"\($0.element.hasSuffix(".svg") ? "image/svg+xml" : "image/png")\"/>"
        }.joined()
        var resources: [String: String] = [
            "mimetype": "application/epub+zip",
            "META-INF/container.xml": "<container xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"OPS/book.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>",
            "OPS/book.opf": "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"\(ncx ? "2.0" : "3.0")\"><metadata><title xmlns=\"http://purl.org/dc/elements/1.1/\">原書 Title</title>\(metadata)</metadata><manifest><item id=\"one\" href=\"one.xhtml\" media-type=\"\(mediaType)\"/>\(chapter2)\(navigation)\(css)\(images)</manifest><spine toc=\"nav\"><itemref idref=\"\(missing ? "absent" : "one")\"/>\(spine2)\(duplicate)</spine></package>",
            "OPS/one.xhtml": html(body, head: head),
            "OPS/nav.xhtml": "<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><body><nav epub:type=\"toc\"><ol><li><a href=\"one.xhtml#start\">First 原文</a></li></ol></nav></body></html>",
            "OPS/toc.ncx": "<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\"><navMap><navPoint><navLabel><text>First 原文</text></navLabel><content src=\"one.xhtml#start\"/></navPoint></navMap></ncx>"
        ]
        if let second { resources["OPS/two.xhtml"] = html(second) }
        resources.merge(extras) { _, new in new }
        var payloads = resources.mapValues { Data($0.utf8) }
        payloads.merge(binary) { _, new in new }
        for key in payloads.keys.sorted(by: { $0 != $1 && ($0 == "mimetype" || ($1 != "mimetype" && $0 < $1)) }) {
            let data = payloads[key]!
            try archive.addEntry(with: key, type: .file, uncompressedSize: Int64(data.count), compressionMethod: .none) { position, size in
                data.subdata(in: Int(position)..<Int(position) + size)
            }
        }
        return url
    }
    private func parse(_ url: URL, limits: EpubLimits = EpubLimits()) throws -> EpubPublication {
        try EpubArchive(url: url, limits: limits).publication(hash: EpubWorker.hashFile(url))
    }
    private func assertEpubError(_ expected: EpubError, _ body: () throws -> Void, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertThrowsError(try body(), file: file, line: line) { error in
            XCTAssertEqual((error as? EpubError)?.key, expected.key, file: file, line: line)
        }
    }

    func testHTMLRootVisibilityAndUnsafeStylesFailClosedBeforeBodyProjection() throws {
        for attributes in ["hidden=\"hidden\"", "aria-hidden=\"true\"", "style=\"display:none\"",
                           "style=\"visibility:hidden\"", "style=\"opacity:0\"", "style=\"padding-left:-1px\""] {
            let xml = html("<p>Must not become visible context</p>").replacingOccurrences(of: "<html ", with: "<html \(attributes) ")
            assertEpubError(.unsupported) { _ = try self.parse(self.fixture(extras: ["OPS/one.xhtml": xml])) }
        }
        let safe = html("<p id=\"start\">Visible</p>").replacingOccurrences(of: "<html ", with: "<html style=\"margin:-2pt auto; text-indent:-.5em; padding:1em\" ")
        XCTAssertEqual(try parse(fixture(extras: ["OPS/one.xhtml": safe])).chapters[0].text, "Visible")
    }

    func testSpacingRequiresFiniteVerifiableLengthsAndNonnegativePaddingEverywhere() throws {
        for declaration in ["padding-left:-99999px", "padding:1em -2px", "padding:-0.1em", "padding:calc(1em - 2em)",
                            "margin-left:var(--offset)", "margin:NaNpx", "margin:infinity", "padding:auto", "margin:4junk",
                            "margin:2", "padding:1em 2em 3em 4em 5em", "margin:1e999px",
                            "margin:-2", "margin:+2", "margin:--2px", "margin:+-2px", "margin:-NaNpx",
                            "text-indent:-Infinity", "text-indent:-1e999px", "text-indent:auto", "text-indent:-1em 2em",
                            "margin:0 -1em auto 2pt 3px", "margin:-" + String(repeating: "9", count: 64) + "px"] {
            assertEpubError(.unsupported) { _ = try EpubCSS.declarations(declaration, inline: true) }
            assertEpubError(.unsupported) { try EpubCSS.stylesheet("p{\(declaration)}") }
            assertEpubError(.unsupported) { try EpubCSS.stylesheet("@page{\(declaration)}") }
        }
        for css in ["margin:0 auto 2em", "padding:0.25em 0 5pt 10%", "margin-left:2em",
                    "margin:-.5em +2pt auto -10%", "margin-top:-1rem", "margin-bottom:+2pc",
                    "margin-left:-3cm", "margin-right:+4mm", "margin:-1in -2px", "margin:-0 +0",
                    "text-indent:-99999px", "text-indent:+.5em", "text-indent:-0"] {
            XCTAssertFalse(try EpubCSS.declarations(css, inline: true))
            XCTAssertNoThrow(try EpubCSS.stylesheet("p{\(css)} @page{\(css)}"))
        }
    }

    func testSignedSpacingPreservesCanonicalTextFragmentsAndRastersAcrossStyleSources() throws {
        let body = "<p id=\"start\">Original 👩‍💻 é 中文.</p><img id=\"art\" src=\"art.png\" alt=\"Illustration\"/><p id=\"end\">End.</p><p style=\"display:none\">Hidden canary</p>"
        let image = try png()
        let baseline = try parse(fixture(body: body, binary: ["OPS/art.png": image])).chapters[0]
        let spacing = "margin:-99999px +2pt auto -10%; text-indent:-.5em"
        for route in ["inline", "embedded", "linked"] {
            let styledBody = route == "inline" ? body.replacingOccurrences(of: "<p id=\"start\"", with: "<p style=\"\(spacing)\" id=\"start\"") : body
            let head = route == "embedded" ? "<style>p,img{\(spacing)} @page{margin:-2pt +3pt}</style>" :
                (route == "linked" ? "<link rel=\"stylesheet\" href=\"spacing.css\"/>" : "")
            let extras = route == "linked" ? ["OPS/spacing.css": "p,img{\(spacing)} @page :left{margin:-2pt +3pt}"] : [:]
            let value = try parse(fixture(body: styledBody, head: head, extras: extras, binary: ["OPS/art.png": image]))
            let chapter = value.chapters[0]
            XCTAssertEqual(chapter.text, baseline.text, route)
            XCTAssertFalse(chapter.text.contains("Hidden canary"), route)
            XCTAssertEqual(chapter.fragments, baseline.fragments, route)
            XCTAssertEqual(chapter.illustrations.map(\.offset), baseline.illustrations.map(\.offset), route)
            XCTAssertEqual(chapter.illustrations.map(\.raster.hash), baseline.illustrations.map(\.raster.hash), route)
            XCTAssertEqual(chapter.illustrations.map(\.raster.path), baseline.illustrations.map(\.raster.path), route)
            let position = value.position(chapter: 0, offset: try XCTUnwrap(chapter.fragments["end"]))
            XCTAssertEqual(try value.restore(position).offset, baseline.fragments["end"], route)
        }
    }

    func testSignedSpacingCannotBypassOtherCSSValidation() throws {
        for unsafe in ["padding:-1px", "padding-right:-1em", "width:-1px", "height:-1px", "font-size:-1em", "line-height:-1",
                       "position:absolute", "left:-99999px", "transform:translateX(-1px)", "unknown-property:1",
                       "background:url(https://example.invalid/art.png)", "behavior:execute", "text-indent:calc(-1em)",
                       "margin:var(--offset)", "margin:1em !important", "opacity:0", "color:white;background:white"] {
            let css = "margin:-1em;text-indent:+2pt;\(unsafe)"
            assertEpubError(.unsupported) { _ = try EpubCSS.declarations(css, inline: true) }
            assertEpubError(.unsupported) { _ = try self.parse(self.fixture(head: "<style>p{\(css)}</style>")) }
            assertEpubError(.unsupported) { _ = try self.parse(self.fixture(head: "<link rel=\"stylesheet\" href=\"spacing.css\"/>", extras: ["OPS/spacing.css": "p{\(css)}"])) }
        }
        for hidden in ["display:none", "visibility:hidden"] {
            let css = "margin:-1em;text-indent:-2pt;\(hidden)"
            XCTAssertTrue(try EpubCSS.declarations(css, inline: true))
            assertEpubError(.unsupported) { try EpubCSS.stylesheet("p{\(css)}") }
        }
    }

    func testCSSAdversarialCommentAndRuleInputsUseBoundedForwardScans() throws {
        let start = Date()
        let unmatched = String(repeating: "/*a", count: 333_333)
        assertEpubError(.unsupported) { try EpubCSS.stylesheet(unmatched) }
        assertEpubError(.unsupported) { _ = try EpubCSS.declarations(unmatched, inline: true) }
        XCTAssertNoThrow(try EpubCSS.stylesheet(unmatched + "*/p{margin:0}"))
        XCTAssertNoThrow(try EpubCSS.stylesheet(String(repeating: "p{margin:0}", count: 80_000)))
        XCTAssertNoThrow(try EpubCSS.stylesheet("p{mar/*comment*/gin:0} /*trailing*/"))
        let oversizedLength = String(repeating: "9", count: 80_000) + "invalid"
        assertEpubError(.unsupported) { try EpubCSS.stylesheet("p{margin:\(oversizedLength)}") }
        // A generous regression ceiling, not a performance benchmark. The former scans revisited
        // the input for each unmatched comment opener or rule's remaining suffix.
        XCTAssertLessThan(Date().timeIntervalSince(start), 10)
    }

    func testExplicitEqualForegroundAndBackgroundCannotExposeInvisibleText() throws {
        for declaration in ["color:#ffffff;background-color:#ffffff", "background-color:White;color:#FFFFFF",
                            "color:grey;background:#808080", "color:#000000;background-color:black",
                            "color:#fff;background-color:#ffffff", "color:white;background-color:#fff",
                            "color:#ffffff;background-color:#ffffff;color:white"] {
            assertEpubError(.unsupported) { _ = try EpubCSS.declarations(declaration, inline: true) }
            assertEpubError(.unsupported) { try EpubCSS.stylesheet("p{\(declaration)}") }
            assertEpubError(.unsupported) { _ = try self.parse(self.fixture(body: "<p id=\"start\" style=\"\(declaration)\">SECRET</p>")) }
            assertEpubError(.unsupported) { _ = try self.parse(self.fixture(body: "<p id=\"start\">SECRET</p>", head: "<style>p{\(declaration)}</style>")) }
            assertEpubError(.unsupported) { _ = try self.parse(self.fixture(body: "<p id=\"start\">SECRET</p>", head: "<link rel=\"stylesheet\" href=\"colors.css\"/>", extras: ["OPS/colors.css": "p{\(declaration)}"])) }
        }
        // Unequal explicit colors and last-declaration overrides keep their existing support.
        for declaration in ["color:black;background-color:white", "color:white;background:#000000",
                            "color:white;background-color:white;background-color:black", "color:white;color:black;background:white"] {
            XCTAssertFalse(try EpubCSS.declarations(declaration, inline: true))
            XCTAssertNoThrow(try EpubCSS.stylesheet("p{\(declaration)}"))
        }
    }

    func testRepeatedSpineCachesHiddenSourceAndSharedCSSButRetainsOccurrenceIdentityAndBudget() throws {
        let body = "<p id=\"start\">Visible 👩‍💻</p><div hidden=\"hidden\">" + String(repeating: "x", count: 512_000) + "</div>"
        let url = try fixture(body: body, second: "<p>Second</p>", head: "<link rel=\"stylesheet\" href=\"simple.css\"/>",
                              extras: ["OPS/simple.css": "p { margin:0 auto; }", "OPS/two.xhtml": html("<p>Second</p>", head: "<link rel=\"stylesheet\" href=\"simple.css\"/>")], spineCopies: 2046)
        let archive = try EpubArchive(url: url)
        let publication = try archive.publication(hash: EpubWorker.hashFile(url))
        XCTAssertEqual(publication.chapters.count, 2048)
        // mimetype, container, OPF, two XHTML, one CSS and nav: repeated XHTML is not inflated again.
        XCTAssertEqual(archive.extractionCount, 7)
        XCTAssertEqual(publication.chapters.last?.spineOrdinal, 2047)
        XCTAssertEqual(publication.chapters[0].hash, publication.chapters[2047].hash)
        XCTAssertNotEqual(publication.position(chapter: 0, offset: 1), publication.position(chapter: 2047, offset: 1))
        var limits = EpubLimits(); limits.totalBytes = 600_000
        let budgetURL = try fixture(body: "<p id=\"start\">" + String(repeating: "a", count: 20_000) + "</p>", spineCopies: 40)
        assertEpubError(.limit) { _ = try self.parse(budgetURL, limits: limits) }
    }

    private func png(width: Int = 8, height: Int = 12) throws -> Data {
        let context = try XCTUnwrap(CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        context.setFillColor(CGColor(red: 0.2, green: 0.5, blue: 0.7, alpha: 1)); context.fill(CGRect(x: 0, y: 0, width: width, height: height))
        let output = NSMutableData()
        let destination = try XCTUnwrap(CGImageDestinationCreateWithData(output, "public.png" as CFString, 1, nil))
        CGImageDestinationAddImage(destination, try XCTUnwrap(context.makeImage()), nil)
        XCTAssertTrue(CGImageDestinationFinalize(destination))
        return output as Data
    }

    func testRasterIllustrationsUseStableUTF16ObjectsWithAltTextAndImageIdentity() throws {
        let image = try png()
        let url = try fixture(body: "<p id=\"start\">👩‍💻 é</p><img id=\"art\" src=\"art.png\" alt=\"Original caption\"/><p id=\"end\">After</p>",
                              repeatSpine: true, binary: ["OPS/art.png": image])
        let publication = try parse(url)
        let chapter = publication.chapters[0], illustration = try XCTUnwrap(chapter.illustrations.first)
        XCTAssertEqual(chapter.illustrations.count, 1)
        XCTAssertEqual((chapter.text as NSString).character(at: illustration.offset), 0xfffc)
        XCTAssertEqual(chapter.fragments["art"], illustration.offset)
        XCTAssertTrue(chapter.text.contains("\u{fffc} Original caption"))
        XCTAssertEqual(illustration.raster.image.width, 8); XCTAssertEqual(illustration.raster.image.height, 12)
        XCTAssertNotEqual(chapter.hash, epubDigest(Data(chapter.text.utf8)))
        XCTAssertEqual(chapter.hash, publication.chapters[1].hash)
        let position = publication.position(chapter: 1, offset: illustration.offset)
        XCTAssertEqual(position.projectionVersion, 2)
        XCTAssertEqual(try publication.restore(position).index, 1)
        XCTAssertEqual(try publication.restore(position).offset, illustration.offset)
        let changed = try parse(fixture(body: "<p id=\"start\">👩‍💻 é</p><img id=\"art\" src=\"art.png\" alt=\"Original caption\"/><p id=\"end\">After</p>",
            repeatSpine: true, binary: ["OPS/art.png": png(width: 9)]))
        XCTAssertEqual(changed.chapters[0].text, chapter.text)
        XCTAssertNotEqual(changed.chapters[0].hash, chapter.hash)
        assertEpubError(.changed) { _ = try changed.restore(position) }
    }

    func testInlineAndExternalSVGOnlyWrapAValidatedCompleteLocalRaster() throws {
        let raster = try png()
        let wrapper = "<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\" width=\"100%\" height=\"100%\" viewBox=\"0 0 8 12\" preserveAspectRatio=\"none\"><image width=\"8\" height=\"12\" xlink:href=\"art.png\"/></svg>"
        for body in ["<div id=\"start\">\(wrapper)</div>", "<div id=\"start\"><img src=\"cover.svg\" alt=\"Cover\"/></div>"] {
            let value = try parse(fixture(body: body, binary: ["OPS/art.png": raster, "OPS/cover.svg": Data(wrapper.utf8)]))
            XCTAssertEqual(value.chapters[0].illustrations.count, 1)
            XCTAssertEqual(value.chapters[0].illustrations[0].raster.path, "OPS/art.png")
        }
        for unsafe in [wrapper.replacingOccurrences(of: "0 0 8 12", with: "1 0 8 12"),
                       wrapper.replacingOccurrences(of: "0 0 8 12", with: "0 rubbish 0 8 12"),
                       wrapper.replacingOccurrences(of: "<image ", with: "<image onload=\"execute()\" "),
                       wrapper.replacingOccurrences(of: "art.png", with: "https://example.invalid/art.png"),
                       wrapper.replacingOccurrences(of: "</svg>", with: "<text>Required vector text</text></svg>"),
                       wrapper.replacingOccurrences(of: "<image ", with: "<image transform=\"translate(4)\" "),
                       wrapper.replacingOccurrences(of: "</svg>", with: "<script>execute()</script></svg>")] {
            assertEpubError(.unsupported) { _ = try self.parse(self.fixture(body: "<div id=\"start\">\(unsafe)</div>", binary: ["OPS/art.png": raster])) }
        }
        let wrongRoot = wrapper.replacingOccurrences(of: "<svg ", with: "<image ").replacingOccurrences(of: "</svg>", with: "</image>")
        assertEpubError(.unsupported) { _ = try self.parse(self.fixture(body: "<p id=\"start\"><img src=\"cover.svg\"/></p>", binary: ["OPS/cover.svg": Data(wrongRoot.utf8), "OPS/art.png": raster])) }
        let cycle = wrapper.replacingOccurrences(of: "art.png", with: "cover.svg")
        assertEpubError(.unsupported) { _ = try self.parse(self.fixture(body: "<p id=\"start\"><img src=\"cover.svg\"/></p>", binary: ["OPS/cover.svg": Data(cycle.utf8)])) }
    }

    func testSVGWithoutViewBoxRequiresBothExplicitMatchingViewportDimensions() throws {
        let raster = try png()
        func wrapper(_ dimensions: String) -> String {
            "<svg xmlns=\"http://www.w3.org/2000/svg\" \(dimensions)><image width=\"8\" height=\"12\" href=\"art.png\"/></svg>"
        }
        for dimensions in ["", "width=\"100%\" height=\"100%\"", "width=\"8\"", "height=\"12\"",
                           "width=\"8\" height=\"100%\"", "width=\"100%\" height=\"12\"",
                           "width=\"7\" height=\"12\"", "width=\"8\" height=\"13\""] {
            let svg = wrapper(dimensions)
            for body in ["<div id=\"start\">\(svg)</div>", "<p id=\"start\"><img src=\"cover.svg\"/></p>"] {
                assertEpubError(.unsupported) { _ = try self.parse(self.fixture(body: body, binary: ["OPS/art.png": raster, "OPS/cover.svg": Data(svg.utf8)])) }
            }
        }
        let svg = wrapper("width=\"8\" height=\"12\"")
        for body in ["<div id=\"start\">\(svg)</div>", "<p id=\"start\"><img src=\"cover.svg\"/></p>"] {
            let publication = try parse(fixture(body: body, binary: ["OPS/art.png": raster, "OPS/cover.svg": Data(svg.utf8)]))
            XCTAssertEqual(publication.chapters[0].illustrations.count, 1)
            XCTAssertEqual(publication.chapters[0].illustrations[0].raster.path, "OPS/art.png")
        }
    }

    func testRequiredRasterIntegrityTypeAndExpansionLimitsAreEnforced() throws {
        let image = try png()
        let body = "<div id=\"start\"><img src=\"art.png\"/></div>"
        var limits = EpubLimits(); limits.imageBytes = image.count - 1
        let valid = try fixture(body: body, binary: ["OPS/art.png": image])
        assertEpubError(.limit) { _ = try self.parse(valid, limits: limits) }
        limits = EpubLimits(); limits.imagePixels = 95
        assertEpubError(.limit) { _ = try self.parse(valid, limits: limits) }
        let second = try fixture(body: body + "<img src=\"second.png\"/>", binary: ["OPS/art.png": image, "OPS/second.png": image])
        limits.imagePixels = 191
        assertEpubError(.limit) { _ = try self.parse(second, limits: limits) }
        assertEpubError(.unsupported) { _ = try EpubRaster.decode(image, mediaType: "image/jpeg", path: "art.jpg") }
        XCTAssertThrowsError(try EpubRaster.decode(Data(image.prefix(24)), mediaType: "image/png", path: "art.png"))
        // Corrupt the required stored image payload while retaining ZIP's original CRC.
        var bytes = try Data(contentsOf: valid)
        let range = try XCTUnwrap(bytes.range(of: image)); bytes[range.lowerBound + image.count / 2] ^= 1
        try bytes.write(to: valid)
        assertEpubError(.integrity) { _ = try self.parse(valid) }
    }

    func testImagesCannotLoadRemoteOrHiddenResourcesOrCollapseVisibility() throws {
        let image = try png()
        for markup in ["<img src=\"https://example.invalid/art.png\"/>", "<img src=\"../../escape.png\"/>",
                       "<img src=\"art.png#part\"/>", "<img src=\"art.png\" width=\"0\"/>",
                       "<img src=\"art.png\" srcset=\"art.png 2x\"/>", "<img src=\"art.png\" style=\"opacity:0\"/>"] {
            XCTAssertThrowsError(try parse(fixture(body: "<p id=\"start\">Visible</p>\(markup)", binary: ["OPS/art.png": image])))
        }
        let value = try parse(fixture(body: "<p id=\"start\">Visible</p><div style=\"display:none\"><img src=\"https://example.invalid/art.png\" alt=\"HIDDEN\"/></div>"))
        XCTAssertEqual(value.chapters[0].text, "Visible"); XCTAssertTrue(value.chapters[0].illustrations.isEmpty)
        assertEpubError(.unsupported) { _ = try self.parse(self.fixture(body: "<p id=\"start\">Visible</p><div style=\"visibility:hidden\"><span style=\"visibility:visible\">Required</span></div>")) }
    }

    func testPageCSSOnlyAllowsValidatedSpacingAndCannotIntroduceHiddenOrGeneratedContent() throws {
        let css = "@page { margin:-2em +5pt; padding:1em; } p { display:block; font-size:1.2em; width:80%; color:#916b23; line-height:1.618em; }"
        let value = try parse(fixture(head: "<style>\(css)</style>"))
        XCTAssertTrue(value.chapters[0].text.contains("Visible"))
        for css in ["@page { content:'required'; }", "@page { @top-left { content:'required'; } }", "@page { padding:-2em; }",
                    "@page { size:0; }", "@media screen { p{display:none} }", "p { color:transparent }", "p { clip:rect(0,0,0,0) }"] {
            assertEpubError(.unsupported) { try EpubCSS.stylesheet(css) }
        }
    }

    func testV1TextOnlyAnchorsMigrateButV1ImagesAndFutureProjectionRejectSafely() throws {
        let publication = try parse(fixture(repeatSpine: true))
        let current = publication.position(chapter: 1, offset: 13)
        func version(_ n: Int, of p: EpubPosition) -> EpubPosition {
            EpubPosition(projectionVersion: n, archiveHash: p.archiveHash, chapterHash: p.chapterHash, spineOrdinal: p.spineOrdinal,
                manifestID: p.manifestID, path: p.path, utf16Offset: p.utf16Offset)
        }
        let legacy = version(1, of: current)
        XCTAssertEqual(try publication.restore(legacy).index, 1)
        XCTAssertEqual(try publication.restore(legacy).offset, current.utf16Offset)
        assertEpubError(.changed) { _ = try publication.restore(version(3, of: current)) }
        let illustrated = try parse(fixture(body: "<p id=\"start\"><img src=\"art.png\"/></p>", binary: ["OPS/art.png": png()]))
        assertEpubError(.changed) { _ = try illustrated.restore(version(1, of: illustrated.position(chapter: 0, offset: 0))) }
    }

    @MainActor func testImageValidationFailureLeavesExistingLibraryTransactionUnchanged() async throws {
        let store = LibraryStore(directory: directory.appendingPathComponent("image-library"))
        let initialResults = await store.importFilesAsync([try fixture()])
        let old = try XCTUnwrap(initialResults.first?.book?.id)
        store.flush()
        let target = directory.appendingPathComponent("image-library")
        let beforeIndex = try Data(contentsOf: target.appendingPathComponent("library.json"))
        let beforeFiles = Set(try FileManager.default.contentsOfDirectory(atPath: target.path))
        let bad = try fixture(body: "<div id=\"start\"><img src=\"art.png\"/></div>", binary: ["OPS/art.png": Data("invalid raster".utf8)])
        let result = await store.importFilesAsync([bad])
        XCTAssertEqual(result.first?.status, .importFailed)
        XCTAssertEqual(store.books.map(\.id), [old])
        XCTAssertEqual(try Data(contentsOf: target.appendingPathComponent("library.json")), beforeIndex)
        XCTAssertEqual(Set(try FileManager.default.contentsOfDirectory(atPath: target.path)), beforeFiles)
    }

    func testEPUB2And3ReadSpineNavigationAndOriginalUnicode() throws {
        for ncx in [false, true] {
            let publication = try parse(fixture(second: "<p>Second 日本語.</p>", ncx: ncx))
            XCTAssertEqual(publication.title, "原書 Title")
            XCTAssertEqual(publication.chapters.count, 2)
            XCTAssertEqual(publication.chapters[0].text, "Visible 👩‍💻 é 中文 한국어.")
            XCTAssertEqual(publication.chapters[1].text, "Second 日本語.")
            XCTAssertEqual(publication.toc[0].title, "First 原文")
            XCTAssertEqual(publication.toc[0].chapterIndex, 0)
            XCTAssertEqual(publication.toc[0].offset, 0)
        }
    }
    func testHiddenTextNeverEntersCanonicalChapterOrFragments() throws {
        let body = "<p id=\"start\">Shown.</p><div hidden=\"hidden\" id=\"hidden\">SECRET A</div><p aria-hidden=\"true\">SECRET B</p><div style=\"display:none\"><img src=\"remote\"/>SECRET C</div><p style=\"visibility:hidden\">SECRET D</p><p id=\"end\">End.</p>"
        let publication = try parse(fixture(body: body))
        XCTAssertEqual(publication.chapters[0].text, "Shown.\n\nEnd.")
        XCTAssertNil(publication.chapters[0].fragments["hidden"])
        XCTAssertEqual(publication.chapters[0].fragments["end"], 8)
    }
    func testOnlyPresentationStylesCanBeSimplified() throws {
        let head = "<link rel=\"stylesheet\" href=\"simple.css\"/>"
        let value = try parse(fixture(head: head, extras: ["OPS/simple.css": "p { font-weight:bold; margin:1em; }"]))
        XCTAssertTrue(value.chapters[0].text.contains("Visible"))
        for css in ["p{display:none}", "p{visibility:hidden}", "p{opacity:0}", "p{font-size:0}", "@import 'https://example.invalid/x.css';", "p{content:'secret'}", "@media print{p{display:none}}"] {
            assertEpubError(.unsupported) { _ = try self.parse(self.fixture(head: head, extras: ["OPS/simple.css": css])) }
        }
    }
    func testUnsafeOrUnrepresentableBodyFailsClosed() throws {
        for content in ["<script>alert(1)</script>", "<p onclick=\"call()\">Click</p>", "<img src=\"x.png\"/>", "<svg/>", "<table><tr><td>Required</td></tr></table>", "<iframe src=\"https://example.invalid\"/>", "<math/>", "<unknown>Required</unknown>"] {
            assertEpubError(.unsupported) { _ = try self.parse(self.fixture(body: "<p id=\"start\">Text.</p>" + content)) }
        }
    }
    func testListOrderIsPreservedAndSemanticMarkupIsNotFlattened() throws {
        let value = try parse(fixture(body: "<p id=\"start\">List</p><ol><li>Alpha</li><li>Beta<ul><li>Nested</li></ul></li></ol>"))
        XCTAssertTrue(value.chapters[0].text.contains("1. Alpha"))
        XCTAssertTrue(value.chapters[0].text.contains("2. Beta"))
        XCTAssertTrue(value.chapters[0].text.contains("• Nested"))
        for content in ["<ol start=\"5\"><li>Five</li></ol>", "<p>H<sub>2</sub>O</p>", "<p>x<sup>2</sup></p>", "<ruby>字<rt>zi</rt></ruby>"] {
            assertEpubError(.unsupported) { _ = try self.parse(self.fixture(body: "<p id=\"start\">Text</p>" + content)) }
        }
    }
    func testEncryptionFixedLayoutUnknownMediaAndMissingSpineFailClosed() throws {
        assertEpubError(.unsupported) { _ = try self.parse(self.fixture(extras: ["META-INF/encryption.xml": "<encryption/> "])) }
        assertEpubError(.unsupported) { _ = try self.parse(self.fixture(metadata: "<meta property=\"rendition:layout\">pre-paginated</meta>")) }
        assertEpubError(.unsupported) { _ = try self.parse(self.fixture(mediaType: "text/html")) }
        assertEpubError(.invalid) { _ = try self.parse(self.fixture(missing: true)) }
        assertEpubError(.unsupported) { _ = try self.parse(self.fixture(extras: ["OPS/nav.xhtml":
            "<unknown xmlns:epub=\"http://www.idpf.org/2007/ops\"><nav epub:type=\"toc\"><a href=\"one.xhtml#start\">Invalid format</a></nav></unknown>"])) }
    }
    func testActualEncryptedRequiredArchiveIsRefused() throws {
        // ZIPFoundation 0.9.21 MIT testExtractEncryptedArchiveErrorConditions.zip (349 bytes).
        // See ThirdParty/ZIPFoundation-LICENSE.txt. This is an upstream encrypted fixture, not patched ZIP flags.
        let bytes = try XCTUnwrap(Data(base64Encoded: "UEsDBBQAAQAIALR2d0cMfn/YEgAAAAQAAAAOACQAemlwNjQvdGVzdC50eHQKACAAAAAAAAEAGAA59IC+/iXRAboadr4CJtEB35F+vv4l0QHBu2Y4WohafKeZZhJwLeezJwlQSwECLQAUAAEACAC0dndHDH5/2BIAAAAEAAAADgAkAAAAAAAAACAIAAAAAAAAemlwNjQvdGVzdC50eHQKACAAAAAAAAEAGAA59IC+/iXRAboadr4CJtEB35F+vv4l0QFQSwUGAAAAAAEAAQBgAAAAYgAAAIUARW5jb2Rpbmc6aWJtNDM3IHx8IENvbXByZXNzaW9uOk5vbmUgfHwgRW5jcnlwdDpQa3ppcFdlYWsgfHwgWklQNjQ6TmV2ZXINCkNyZWF0ZWQgYXQgMjAxNS1Ob3YtMjMgMTU6MjI6MzcgfHwgRG90TmV0WmlwIFRvb2wgdjEuOS4xLjgNCg=="))
        let url = directory.appendingPathComponent("encrypted.epub")
        try bytes.write(to: url)
        assertEpubError(.invalid) { _ = try self.parse(url) }
    }
    func testPathsRejectTraversalRemoteAndCanonicalDuplicates() throws {
        XCTAssertEqual(try EpubArchive.resolve(base: "OPS/nav/toc.xhtml", href: "../one.xhtml#start").path, "OPS/one.xhtml")
        for href in ["../../../escape", "%2e%2e/%2e%2e/escape", "https://example.invalid/ch.xhtml", "//example.invalid/x", "/absolute", "x\\y"] {
            XCTAssertThrowsError(try EpubArchive.resolve(base: "OPS/book.opf", href: href))
        }
        assertEpubError(.invalid) { _ = try self.parse(self.fixture(extras: ["../escape": "bad"])) }
        let duplicate = try fixture(extras: ["OPS/é": "one"])
        do {
            let archive = try Archive(url: duplicate, accessMode: .update)
            let data = Data("two".utf8)
            try archive.addEntry(with: "OPS/é", type: .file, uncompressedSize: Int64(data.count)) { position, size in
                data.subdata(in: Int(position)..<Int(position) + size)
            }
        }
        assertEpubError(.invalid) { _ = try self.parse(duplicate) }
    }
    func testResourceAndExpansionBudgetsRejectBeforeCommit() throws {
        let file = try fixture()
        var limits = EpubLimits(); limits.entries = 1
        assertEpubError(.limit) { _ = try self.parse(file, limits: limits) }
        limits = EpubLimits(); limits.metadataBytes = 16
        assertEpubError(.limit) { _ = try self.parse(file, limits: limits) }
        limits = EpubLimits(); limits.chapterBytes = 16
        assertEpubError(.limit) { _ = try self.parse(file, limits: limits) }
        limits = EpubLimits(); limits.totalBytes = 32
        assertEpubError(.limit) { _ = try self.parse(file, limits: limits) }
        limits = EpubLimits(); limits.archiveBytes = 16
        assertEpubError(.limit) { _ = try self.parse(file, limits: limits) }
    }
    func testRequiredResourceCRCIsActuallyChecked() throws {
        let file = try fixture()
        var data = try Data(contentsOf: file)
        let range = try XCTUnwrap(data.range(of: Data("Visible".utf8)))
        data[range.lowerBound] = Character("X").asciiValue!
        try data.write(to: file)
        assertEpubError(.integrity) { _ = try self.parse(file) }
    }
    func testRequiredStylesheetCRCAndRepeatedProjectionBudgetAreChecked() throws {
        let file = try fixture(head: "<link rel=\"stylesheet\" href=\"simple.css\"/>", extras: ["OPS/simple.css": "p{font-weight:bold}"])
        var data = try Data(contentsOf: file)
        let range = try XCTUnwrap(data.range(of: Data("font-weight:bold".utf8)))
        data[range.lowerBound] = 88
        try data.write(to: file)
        assertEpubError(.integrity) { _ = try self.parse(file) }
        // Raw resources fit; repeated visible occurrences exceed the independent projection budget.
        let repeated = try fixture(body: "<p id=\"start\">" + String(repeating: "word ", count: 800) + "</p>", repeatSpine: true)
        var limits = EpubLimits(); limits.totalBytes = 7000
        assertEpubError(.limit) { _ = try self.parse(repeated, limits: limits) }
    }
    func testEntitiesAndExcessiveDepthAreRejected() throws {
        for source in ["<!DOCTYPE html [<!ENTITY injected 'SECRET'>]><html><body>&injected;</body></html>",
                       "<!DOCTYPE html [<!ENTITY injected SYSTEM 'file:///etc/passwd'>]><html><body>&injected;</body></html>"] {
            assertEpubError(.unsupported) { _ = try epubXML(Data(source.utf8)) }
        }
        let utf16DTD = try XCTUnwrap("<!DOCTYPE html><html/>".data(using: .utf16))
        assertEpubError(.unsupported) { _ = try epubXML(utf16DTD) }
        for source in ["<?xml-stylesheet href=\"https://example.invalid/x.css\"?><html/>", "<html xml:base=\"https://example.invalid/\"/>"] {
            assertEpubError(.unsupported) { _ = try epubXML(Data(source.utf8)) }
        }
        let deep = String(repeating: "<div>", count: 130) + "text" + String(repeating: "</div>", count: 130)
        assertEpubError(.limit) { _ = try self.parse(self.fixture(body: deep)) }
    }
    func testStableUnicodeAnchorsDistinguishRepeatedSpineOccurrences() throws {
        let publication = try parse(fixture(repeatSpine: true))
        let position = publication.position(chapter: 1, offset: 10)
        let restored = try publication.restore(position)
        XCTAssertEqual(restored.index, 1)
        XCTAssertEqual(restored.offset, ReadingLocation.textOffset(10, in: publication.chapters[1].text as NSString))
        XCTAssertEqual(position.spineOrdinal, 1)
        XCTAssertNotEqual(publication.position(chapter: 0, offset: 10), position)
        let roundtrip = try JSONDecoder().decode(EpubPosition.self, from: JSONEncoder().encode(position))
        XCTAssertEqual(try publication.restore(roundtrip).index, 1)
        let changed = EpubPosition(projectionVersion: 999, archiveHash: position.archiveHash, chapterHash: position.chapterHash,
            spineOrdinal: position.spineOrdinal, manifestID: position.manifestID, path: position.path, utf16Offset: position.utf16Offset)
        assertEpubError(.changed) { _ = try publication.restore(changed) }
        let different = try parse(fixture(body: "<p id=\"start\">Changed.</p>"))
        assertEpubError(.changed) { _ = try different.restore(position) }
    }
    @MainActor func testChapterAndLoadGenerationsRefuseStaleResultsAndCallbacks() throws {
        let publication = try parse(fixture(repeatSpine: true))
        let session = EpubReaderSession()
        let oldLoad = session.beginLoad(), currentLoad = session.beginLoad()
        XCTAssertFalse(try session.completeLoad(publication, position: nil, token: oldLoad))
        XCTAssertTrue(try session.completeLoad(publication, position: nil, token: currentLoad))
        let oldDisplay = try XCTUnwrap(session.display)
        session.activate(index: 1)
        XCTAssertFalse(session.accepts(oldDisplay.id))
        XCTAssertNil(session.position(token: oldDisplay.id, anchor: 0))
        let current = try XCTUnwrap(session.display)
        XCTAssertEqual(session.position(token: current.id, anchor: 10)?.spineOrdinal, 1)
        session.invalidate()
        XCTAssertFalse(session.accepts(current.id))
        XCTAssertFalse(try session.completeLoad(publication, position: nil, token: currentLoad))
    }
    @MainActor func testAsyncImportPersistsRestoresRepairsAndDeduplicatesConcurrently() async throws {
        let file = try fixture(body: "<p id=\"start\" style=\"text-indent:-.5em\">Original 👩‍💻 text.</p><img src=\"art.png\" alt=\"Illustration\"/>",
                               repeatSpine: true, head: "<link rel=\"stylesheet\" href=\"spacing.css\"/>",
                               extras: ["OPS/spacing.css": "p{margin:-2pt +1em} @page{margin:-1pt 0}"], binary: ["OPS/art.png": png()])
        let target = directory.appendingPathComponent("library")
        let store = LibraryStore(directory: target)
        async let first = store.importFilesAsync([file])
        async let second = store.importFilesAsync([file])
        let results = await [first, second]
        XCTAssertEqual(store.books.count, 1)
        XCTAssertEqual(Set(results.flatMap { $0 }.map(\.status)), [.imported, .alreadyImported])
        let book = try XCTUnwrap(store.books.first)
        let publication = try await store.loadEPUB(for: book)
        let imageOffset = try XCTUnwrap(publication.chapters[1].illustrations.first?.offset)
        let position = publication.position(chapter: 1, offset: imageOffset)
        store.updateEPUBPosition(id: book.id, position: position, progress: 0.6); store.flush()
        let restored = LibraryStore(directory: target)
        XCTAssertEqual(restored.books[0].epubPosition, position)
        XCTAssertEqual(restored.books[0].progress, 0.6)
        let reopened = try await restored.loadEPUB(for: restored.books[0])
        XCTAssertEqual(try reopened.restore(position).offset, imageOffset)
        XCTAssertEqual(reopened.chapters[1].illustrations.count, 1)
        try FileManager.default.removeItem(at: restored.fileURL(for: book))
        let repaired = await restored.importFilesAsync([file])
        XCTAssertEqual(repaired[0].status, .restoredFile)
        XCTAssertEqual(restored.books[0].epubPosition, position)
        XCTAssertEqual(restored.books[0].id, book.id)
    }
    @MainActor func testFailedIndexCommitRollsBackOnlyNewEPUB() async throws {
        let target = directory.appendingPathComponent("library")
        let store = LibraryStore(directory: target)
        try FileManager.default.createDirectory(at: target.appendingPathComponent("library.json"), withIntermediateDirectories: false)
        let file = try fixture()
        let results = await store.importFilesAsync([file])
        XCTAssertEqual(results[0].status, .importFailed)
        XCTAssertTrue(store.books.isEmpty)
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: target.path), ["library.json"])
        XCTAssertTrue(FileManager.default.fileExists(atPath: file.path))
    }
    @MainActor func testCancelledAndMixedImportsPreserveSuccessfulPeers() async throws {
        let target = directory.appendingPathComponent("library")
        let store = LibraryStore(directory: target)
        let first = try fixture(), bad = try fixture(mediaType: "unknown/type"), second = try fixture(body: "<p id=\"start\">Other text.</p>")
        let results = await store.importFilesAsync([first, bad, second])
        XCTAssertEqual(results.map(\.status), [.imported, .importFailed, .imported])
        XCTAssertEqual(store.books.count, 2)
        XCTAssertTrue(store.books.allSatisfy { $0.lastReadAt == nil && $0.epubPosition == nil })
        let cancelled = Task { @MainActor in await store.importFilesAsync([first]) }
        cancelled.cancel()
        let cancelledResults = await cancelled.value
        XCTAssertTrue(cancelledResults.isEmpty)
        XCTAssertEqual(LibraryStore(directory: target).books.count, 2)
    }
    @MainActor func testCancellationDuringStagingCleansTransactionAndAllowsNextImport() async throws {
        let target = directory.appendingPathComponent("library")
        let store = LibraryStore(directory: target)
        let file = try fixture(body: "<p id=\"start\">" + String(repeating: "Original words. ", count: 100_000) + "</p>")
        let temp = FileManager.default.temporaryDirectory
        let before = Set(try FileManager.default.contentsOfDirectory(atPath: temp.path))
        let task = Task { @MainActor in await store.importFilesAsync([file]) }
        var staged: String?
        for _ in 0..<1000 {
            let names = try FileManager.default.contentsOfDirectory(atPath: temp.path)
            staged = names.first { $0.hasPrefix("inkflow-epub-") && $0.hasSuffix(".epub") && !before.contains($0) }
            if staged != nil { break }
            try await Task.sleep(for: .milliseconds(1))
        }
        XCTAssertNotNil(staged, "Cancellation must reach the real staging operation")
        task.cancel()
        _ = await task.value
        XCTAssertTrue(store.books.isEmpty)
        XCTAssertTrue(try FileManager.default.contentsOfDirectory(atPath: target.path).isEmpty)
        if let staged { XCTAssertFalse(FileManager.default.fileExists(atPath: temp.appendingPathComponent(staged).path)) }
        let next = await store.importFilesAsync([try fixture()])
        XCTAssertEqual(next.first?.status, .imported)
        XCTAssertEqual(store.books.count, 1)
    }

    @MainActor func testCancellationOfLargeCSSReleasesSerialImportAndCleansStaging() async throws {
        let target = directory.appendingPathComponent("css-cancellation-library")
        let store = LibraryStore(directory: target)
        let large = try fixture(head: "<link rel=\"stylesheet\" href=\"large.css\"/>",
                                extras: ["OPS/large.css": String(repeating: "p{margin:0}", count: 80_000)])
        let good = try fixture(body: "<p id=\"start\">Next queued publication.</p>")
        let temp = FileManager.default.temporaryDirectory
        let before = Set(try FileManager.default.contentsOfDirectory(atPath: temp.path))
        let cancelledFinished = expectation(description: "Cancelled CSS worker unwinds")
        let nextFinished = expectation(description: "Next serial import completes")
        var cancelledResults: [LibraryImportEntry]?, nextResults: [LibraryImportEntry]?
        let task = Task { @MainActor in
            cancelledResults = await store.importFilesAsync([large])
            cancelledFinished.fulfill()
        }
        defer { task.cancel() }
        var staged: String?
        for _ in 0..<1000 {
            let names = try FileManager.default.contentsOfDirectory(atPath: temp.path)
            staged = names.first { $0.hasPrefix("inkflow-epub-") && $0.hasSuffix(".epub") && !before.contains($0) }
            if staged != nil { break }
            try await Task.sleep(for: .milliseconds(1))
        }
        XCTAssertNotNil(staged)
        // Allow the tiny XML and stored CSS resource to reach rule validation before cancelling.
        // The parser-only test separately exercises both adversarial scans at the full resource size.
        try await Task.sleep(for: .milliseconds(20))
        let next = Task { @MainActor in
            nextResults = await store.importFilesAsync([good])
            nextFinished.fulfill()
        }
        defer { next.cancel() }
        await Task.yield()
        task.cancel()
        await fulfillment(of: [cancelledFinished, nextFinished], timeout: 10)
        XCTAssertEqual(cancelledResults?.first?.status, .importFailed)
        XCTAssertEqual(nextResults?.first?.status, .imported)
        XCTAssertEqual(store.books.count, 1)
        XCTAssertEqual(LibraryStore(directory: target).books.count, 1)
        if let staged { XCTAssertFalse(FileManager.default.fileExists(atPath: temp.appendingPathComponent(staged).path)) }
        XCTAssertTrue(FileManager.default.fileExists(atPath: large.path))
    }

    #if canImport(UIKit)
    @MainActor func testTextKitCrossChapterCallbacksReflowAndRestorationUseOccurrenceAnchor() async throws {
        let file = try fixture(body: "<p id=\"start\">" + String(repeating: "Original 中文 👩‍💻 é words. ", count: 100) + "</p><img src=\"art.png\" alt=\"Illustration\"/>", repeatSpine: true, binary: ["OPS/art.png": png()])
        let libraryURL = directory.appendingPathComponent("library")
        let store = LibraryStore(directory: libraryURL)
        _ = await store.importFilesAsync([file])
        let book = try XCTUnwrap(store.books.first)
        let publication = try await store.loadEPUB(for: book)
        let session = EpubReaderSession()
        try session.completeLoad(publication, position: nil, token: session.beginLoad())
        var callback = expectation(description: "new chapter layout")
        var staleCallbacks = 0
        var latestRange = NSRange()
        func reader(_ display: EpubDisplayChapter, size: Double) -> TextKitReader {
            TextKitReader(text: display.text, fontSize: size, initialOffset: display.initialOffset, pageTurn: 0,
                onPage: { range, _, _, anchor in
                    guard let position = session.position(token: display.id, anchor: anchor) else { staleCallbacks += 1; return }
                    latestRange = range
                    store.updateEPUBPosition(id: book.id, position: position, progress: 0.9)
                    callback.fulfill()
                }, onSelection: { _ in }, illustrations: display.illustrations)
        }
        let view = PagedTextView(usingTextLayoutManager: true)
        view.frame = CGRect(x: 0, y: 0, width: 280, height: 340)
        view.textContainerInset = .zero; view.textContainer.lineFragmentPadding = 0
        let old = reader(try XCTUnwrap(session.display), size: 20).makeCoordinator()
        old.update(view) // Queued callback from the previous occurrence must not overwrite the new one.
        session.activate(index: 1, atEnd: true)
        let display = try XCTUnwrap(session.display)
        let currentReader = reader(display, size: 20)
        let current = currentReader.makeCoordinator()
        current.update(view)
        await fulfillment(of: [callback], timeout: 3)
        XCTAssertEqual(staleCallbacks, 1)
        XCTAssertEqual(NSMaxRange(latestRange), display.text.utf16.count)
        let anchor = try XCTUnwrap(store.books.first?.epubPosition)
        XCTAssertEqual(anchor.spineOrdinal, 1)
        XCTAssertEqual(anchor.utf16Offset, display.text.utf16.count)
        callback = expectation(description: "chapter reflow preserves anchor")
        current.parent = reader(display, size: 28)
        view.frame.size = CGSize(width: 500, height: 220)
        current.update(view)
        await fulfillment(of: [callback], timeout: 3)
        XCTAssertEqual(store.books.first?.epubPosition, anchor)
        store.flush()
        let reloaded = LibraryStore(directory: libraryURL)
        let restored = try publication.restore(reloaded.books.first?.epubPosition)
        XCTAssertEqual(restored.index, 1); XCTAssertEqual(restored.offset, anchor.utf16Offset)
    }
    #endif

    #if canImport(InkflowCore)
    @MainActor func testEPUBSharedCorePreparationCannotIncludeHiddenText() throws {
        let publication = try parse(fixture(body: "<p id=\"start\">Visible text.</p><div hidden=\"hidden\">HIDDEN_CONTEXT_CANARY</div>"))
        let chapter = publication.chapters[0]
        let context = CapturedReadingContext(title: publication.title, chapter: chapter.title, source: chapter.text,
            chapterIndex: 0, chapterCount: 1, readOffset: chapter.text.utf16.count,
            selection: NSRange(location: 0, length: 7))
        let bridge = SharedCoreBridge()
        XCTAssertTrue(bridge.isLinked)
        let prepared = bridge.prepare(context, prompt: "Explain", skillID: "reading.general")
        XCTAssertTrue(prepared.contains("Visible text."))
        XCTAssertTrue(prepared.contains("Not sent."))
        XCTAssertFalse(prepared.contains("HIDDEN_CONTEXT_CANARY"))
    }
    #endif

}
