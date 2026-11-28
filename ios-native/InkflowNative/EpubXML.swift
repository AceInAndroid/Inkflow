import Foundation
#if canImport(FoundationXML)
import FoundationXML
#endif

final class EpubXMLNode {
    enum Part { case text(String), node(EpubXMLNode) }
    let name: String
    let namespace: String
    let attributes: [String: String]
    var parts: [Part] = []
    var children: [EpubXMLNode] { parts.compactMap { if case .node(let node) = $0 { return node }; return nil } }
    var text: String { parts.map { switch $0 { case .text(let text): return text; case .node(let node): return node.text } }.joined() }
    init(_ name: String, namespace: String, attributes: [String: String]) {
        self.name = name; self.namespace = namespace; self.attributes = attributes
    }
    func descendants(_ name: String) -> [EpubXMLNode] {
        children.flatMap { ($0.name == name ? [$0] : []) + $0.descendants(name) }
    }
}

private final class EpubXMLDelegate: NSObject, XMLParserDelegate {
    var root: EpubXMLNode?
    var stack: [EpubXMLNode] = []
    var failure: Error?
    var count = 0
    var textBytes = 0
    func stop(_ parser: XMLParser, _ error: Error = EpubError.invalid) { failure = error; parser.abortParsing() }
    func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?, qualifiedName: String?, attributes: [String: String]) {
        count += 1
        guard count <= 100_000, stack.count < 128 else { stop(parser, EpubError.limit); return }
        let node = EpubXMLNode(elementName, namespace: namespaceURI ?? "", attributes: attributes)
        if let parent = stack.last { parent.parts.append(.node(node)) }
        else if root == nil { root = node }
        else { stop(parser); return }
        guard attributes["xml:base"] == nil else { stop(parser, EpubError.unsupported); return }
        stack.append(node)
    }
    func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName: String?) { _ = stack.popLast() }
    func parser(_ parser: XMLParser, foundCharacters string: String) {
        textBytes += string.utf8.count
        guard textBytes <= 4 * 1024 * 1024 else { stop(parser, EpubError.limit); return }
        stack.last?.parts.append(.text(string))
    }
    func parser(_ parser: XMLParser, foundCDATA CDATABlock: Data) {
        guard let text = String(data: CDATABlock, encoding: .utf8) else { stop(parser); return }
        self.parser(parser, foundCharacters: text)
    }
    func parser(_ parser: XMLParser, foundInternalEntityDeclarationWithName name: String, value: String?) { stop(parser, EpubError.unsupported) }
    func parser(_ parser: XMLParser, foundExternalEntityDeclarationWithName name: String, publicID: String?, systemID: String?) { stop(parser, EpubError.unsupported) }
    func parser(_ parser: XMLParser, foundSkippedEntity name: String) { stop(parser, EpubError.unsupported) }
    func parser(_ parser: XMLParser, foundProcessingInstructionWithTarget target: String, data: String?) { stop(parser, EpubError.unsupported) }
    func parser(_ parser: XMLParser, resolveExternalEntityName name: String, systemID: String?) -> Data? { stop(parser, EpubError.unsupported); return nil }
}

func epubXML(_ data: Data) throws -> EpubXMLNode {
    try Task.checkCancellation()
    // XMLParser may silently skip external entities without delegate callbacks. Reject DTDs
    // before parsing, including BOM-marked UTF-16; other XML encodings fail closed.
    let utf16 = data.starts(with: [0xff, 0xfe]) || data.starts(with: [0xfe, 0xff])
    guard let source = String(data: data, encoding: utf16 ? .utf16 : .utf8), !source.contains("\0") else { throw EpubError.invalid }
    guard !source.contains("<!DOCTYPE") else { throw EpubError.unsupported }
    let parser = XMLParser(data: data)
    parser.shouldProcessNamespaces = true
    parser.shouldReportNamespacePrefixes = true
    parser.shouldResolveExternalEntities = false
    parser.externalEntityResolvingPolicy = .never
    let delegate = EpubXMLDelegate(); parser.delegate = delegate
    let parsed = parser.parse()
    if let failure = delegate.failure { throw failure }
    guard parsed, let root = delegate.root else { throw EpubError.invalid }
    return root
}

/// Presentation-only CSS is disclosed as simplified. Unsupported hiding/generated rules fail closed.
/// No selector matching is attempted: stylesheet visibility rules reject the whole publication.
enum EpubCSS {
    /// Two bounded forward passes: remove comments, then visit each rule/declaration once.
    /// Never search again from every unmatched comment opener or trim the remaining suffix.
    private static func withoutComments(_ css: String) throws -> [UInt8] {
        try Task.checkCancellation()
        let bytes = Array(css.utf8)
        var output: [UInt8] = []
        output.reserveCapacity(bytes.count)
        var cursor = 0, checkpoint = 0
        var comment = false
        while cursor < bytes.count {
            if cursor >= checkpoint { try Task.checkCancellation(); checkpoint = cursor + 1024 }
            if comment {
                if bytes[cursor] == 42, cursor + 1 < bytes.count, bytes[cursor + 1] == 47 {
                    comment = false; cursor += 2
                } else { cursor += 1 }
            } else if bytes[cursor] == 47, cursor + 1 < bytes.count, bytes[cursor + 1] == 42 {
                comment = true; cursor += 2
            } else { output.append(bytes[cursor]); cursor += 1 }
        }
        try Task.checkCancellation()
        guard !comment else { throw EpubError.unsupported }
        return output
    }

    static func declarations(_ css: String, inline: Bool, page: Bool = false) throws -> Bool {
        try declarations(withoutComments(css)[...], inline: inline, page: page)
    }

    private static func declarations(_ bytes: ArraySlice<UInt8>, inline: Bool, page: Bool) throws -> Bool {
        var hidden = false
        var foreground: String?, background: String?
        let spacing: Set<String> = ["margin", "margin-top", "margin-bottom", "margin-left", "margin-right",
            "padding", "padding-top", "padding-bottom", "padding-left", "padding-right"]
        let presentation: Set<String> = ["font-family", "font-weight", "font-style", "text-align", "text-decoration",
            "text-indent", "border", "border-radius", "vertical-align"]
        let colors = ["black": "000000", "gray": "808080", "grey": "808080", "white": "ffffff",
            "red": "ff0000", "blue": "0000ff", "green": "008000"]
        func matches(_ value: String, _ pattern: String) -> Bool { value.range(of: pattern, options: .regularExpression) != nil }
        func validate(_ declaration: ArraySlice<UInt8>) throws {
            try Task.checkCancellation()
            let source = String(decoding: declaration, as: UTF8.self)
            if source.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return }
            let pieces = source.split(separator: ":", maxSplits: 1).map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
            guard pieces.count == 2, !pieces[0].isEmpty, !pieces[1].isEmpty else { throw EpubError.unsupported }
            let property = pieces[0], value = pieces[1]
            // !important, escapes, variable substitution, URLs and generated content are outside this profile.
            guard !value.contains("!"), !value.contains(":"), !value.contains("<") else { throw EpubError.unsupported }
            if spacing.contains(property) || property == "text-indent" {
                let values = value.split(whereSeparator: { $0.isWhitespace }).map(String.init)
                let shorthand = property == "margin" || property == "padding"
                guard !values.isEmpty, values.count <= (shorthand ? 4 : 1) else { throw EpubError.unsupported }
                for token in values {
                    try Task.checkCancellation()
                    if property.hasPrefix("margin") && token == "auto" { continue }
                    // Native layout ignores publisher spacing; signed margins/indent do not
                    // remove canonical text or rasters. Padding remains nonnegative.
                    let signed = property.hasPrefix("margin") || property == "text-indent"
                    let sign = signed ? "[+-]?" : ""
                    guard token.utf8.count <= 64, matches(token, "^\(sign)[0-9]*\\.?[0-9]+(em|rem|px|pt|pc|cm|mm|in|%)?$"),
                          let number = Double(token.prefix { $0.isNumber || $0 == "." || $0 == "+" || $0 == "-" }),
                          number.isFinite, signed || number >= 0,
                          number == 0 || token.last?.isLetter == true || token.last == "%" else { throw EpubError.unsupported }
                }
            } else if page { throw EpubError.unsupported }
            else if inline && ((property == "display" && value == "none") ||
                (property == "visibility" && ["hidden", "collapse"].contains(value))) { hidden = true }
            else if property == "display" {
                guard ["block", "inline", "inline-block"].contains(value) else { throw EpubError.unsupported }
            } else if ["font-size", "line-height", "width", "height"].contains(property) {
                if ["width", "height"].contains(property) && value == "auto" { return }
                guard value.utf8.count <= 64, matches(value, "^[0-9]*\\.?[0-9]+(em|rem|px|pt|%)?$"),
                      let number = Double(value.prefix { $0.isNumber || $0 == "." }), number.isFinite, number > 0 else { throw EpubError.unsupported }
            } else if ["color", "background", "background-color"].contains(property) {
                // Keep the existing accepted syntax (six-digit hex and the named subset).
                // Three-digit hex, alpha and color functions still fail closed.
                let normalized = colors[value] ?? (matches(value, "^#[0-9a-f]{6}$") ? String(value.dropFirst()) : nil)
                guard let normalized else { throw EpubError.unsupported }
                if property == "color" { foreground = normalized } else { background = normalized }
            } else if !spacing.contains(property) && !presentation.contains(property) { throw EpubError.unsupported }
        }
        var start = bytes.startIndex, cursor = start
        while cursor < bytes.endIndex {
            if cursor & 1023 == 0 { try Task.checkCancellation() }
            // All structural/functional CSS remains outside the declaration profile.
            if [92, 64, 123, 125, 40, 41].contains(bytes[cursor]) { throw EpubError.unsupported }
            if bytes[cursor] == 59 { try validate(bytes[start..<cursor]); start = cursor + 1 }
            cursor += 1
        }
        try validate(bytes[start..<cursor])
        // Only explicit colors in this declaration block are compared. No inheritance/cascade claim.
        if let foreground, foreground == background { throw EpubError.unsupported }
        return hidden
    }

    static func stylesheet(_ css: String) throws {
        let bytes = try withoutComments(css)
        var cursor = 0
        func scan(to delimiter: UInt8) throws -> Int {
            while cursor < bytes.count, bytes[cursor] != delimiter {
                if cursor & 1023 == 0 { try Task.checkCancellation() }
                cursor += 1
            }
            guard cursor < bytes.count else { throw EpubError.unsupported }
            return cursor
        }
        while cursor < bytes.count {
            try Task.checkCancellation()
            while cursor < bytes.count, [9, 10, 12, 13, 32].contains(bytes[cursor]) {
                if cursor & 1023 == 0 { try Task.checkCancellation() }
                cursor += 1
            }
            if cursor == bytes.count { break }
            let start = cursor, open = try scan(to: 123)
            let selector = String(decoding: bytes[start..<open], as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            cursor += 1
            let body = cursor, close = try scan(to: 125)
            let page = ["@page", "@page :first", "@page :left", "@page :right"].contains(selector)
            guard !selector.isEmpty, !selector.contains("\\"), (!selector.contains(":") && !selector.contains("@")) || page else { throw EpubError.unsupported }
            _ = try declarations(bytes[body..<close], inline: false, page: page)
            cursor += 1
        }
        try Task.checkCancellation()
    }
}

struct EpubTextProjection {
    let text: String
    let fragments: [String: Int]
    let illustrations: [EpubIllustration]
    static func project(_ root: EpubXMLNode, image: ((String) throws -> EpubRaster)? = nil) throws -> Self {
        guard root.name == "html", root.namespace == "http://www.w3.org/1999/xhtml",
              let body = root.children.first(where: { $0.name == "body" }) else { throw EpubError.unsupported }
        guard !root.attributes.keys.contains("hidden"), root.attributes["aria-hidden"]?.lowercased() != "true",
              !root.attributes.keys.contains(where: { $0.lowercased().hasPrefix("on") }) else { throw EpubError.unsupported }
        if let css = root.attributes["style"], try EpubCSS.declarations(css, inline: true) { throw EpubError.unsupported }
        var output = "", fragments: [String: Int] = [:]
        var illustrations: [EpubIllustration] = []
        let block: Set<String> = ["p", "div", "section", "article", "main", "header", "footer", "aside", "blockquote", "h1", "h2", "h3", "h4", "h5", "h6", "li", "ul", "ol", "dl", "dt", "dd", "pre", "hr", "figure", "figcaption"]
        let inline: Set<String> = ["span", "a", "b", "strong", "i", "em", "u", "s", "small", "code", "q", "cite", "abbr", "time", "mark", "wbr"]
        var lists: [(ordered: Bool, next: Int)] = []
        func boundary() { while output.last == " " { output.removeLast() }; if !output.isEmpty && !output.hasSuffix("\n\n") { output += output.hasSuffix("\n") ? "\n" : "\n\n" } }
        func appendImage(_ href: String, id: String?, alt: String?) throws {
            guard let image else { throw EpubError.unsupported }
            let raster = try image(href)
            boundary()
            if let id, !id.isEmpty {
                guard fragments[id] == nil else { throw EpubError.invalid }
                fragments[id] = output.utf16.count
            }
            illustrations.append(EpubIllustration(offset: output.utf16.count, raster: raster))
            output += "\u{fffc}"
            if let alt, !alt.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                output += " " + alt.split(whereSeparator: { $0.isWhitespace }).joined(separator: " ")
            }
            boundary()
        }
        func visit(_ node: EpubXMLNode, pre: Bool = false) throws {
            try Task.checkCancellation()
            if node.attributes.keys.contains("hidden") || node.attributes["aria-hidden"]?.lowercased() == "true" { return }
            if let css = node.attributes["style"], try EpubCSS.declarations(css, inline: true) {
                // visibility can be overridden by descendants, unlike display:none. Do not omit such content.
                if css.lowercased().contains("visibility"), !node.children.isEmpty { throw EpubError.unsupported }
                return
            }
            if node.name == "svg" {
                let href = try svgRasterReference(node)
                try appendImage(href, id: node.attributes["id"], alt: nil)
                return
            }
            guard node.namespace == "http://www.w3.org/1999/xhtml",
                  !node.attributes.keys.contains(where: { $0.lowercased().hasPrefix("on") }) else { throw EpubError.unsupported }
            if node.name == "script" || node.name == "style" { throw EpubError.unsupported }
            guard node.name == "body" || block.contains(node.name) || inline.contains(node.name) || node.name == "br" || node.name == "img" else { throw EpubError.unsupported }
            if node.name == "img" {
                guard let src = node.attributes["src"], node.attributes["srcset"] == nil,
                      node.parts.isEmpty else { throw EpubError.unsupported }
                for key in ["width", "height"] {
                    if let value = node.attributes[key] {
                        guard let dimension = Double(value), dimension.isFinite, dimension > 0 else { throw EpubError.unsupported }
                    }
                }
                try appendImage(src, id: node.attributes["id"], alt: node.attributes["alt"])
                return
            }
            if ["ol", "ul", "li"].contains(node.name),
               ["start", "reversed", "type", "value"].contains(where: { node.attributes[$0] != nil }) { throw EpubError.unsupported }
            if block.contains(node.name) || node.name == "br" { boundary() }
            if let id = node.attributes["id"], !id.isEmpty {
                guard fragments[id] == nil else { throw EpubError.invalid }
                fragments[id] = output.utf16.count
            }
            if node.name == "ol" || node.name == "ul" { lists.append((node.name == "ol", 1)) }
            if node.name == "li" {
                guard let list = lists.last else { throw EpubError.unsupported }
                output += list.ordered ? "\(list.next). " : "• "
                lists[lists.count - 1].next += 1
            }
            for part in node.parts {
                switch part {
                case .node(let child): try visit(child, pre: pre || node.name == "pre")
                case .text(let text):
                    if pre || node.name == "pre" { output += text.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n") }
                    else { for character in text { if character.isWhitespace { if !output.isEmpty && output.last?.isWhitespace == false { output += " " } } else { output.append(character) } } }
                }
            }
            if node.name == "ol" || node.name == "ul" { lists.removeLast() }
            if block.contains(node.name) { boundary() }
        }
        try visit(body)
        while output.last?.isWhitespace == true { output.removeLast() }
        guard !output.isEmpty else { throw EpubError.unsupported }
        fragments = fragments.mapValues { ReadingLocation.textOffset(min($0, output.utf16.count), in: output as NSString) }
        return Self(text: output, fragments: fragments, illustrations: illustrations)
    }
}

/// SVG is never rendered. Only a single local raster image wrapper can be represented natively.
func svgRasterReference(_ node: EpubXMLNode) throws -> String {
    let svg = "http://www.w3.org/2000/svg"
    let wrapperAttributes: Set<String> = ["version", "width", "height", "viewBox", "preserveAspectRatio", "id"]
    let imageAttributes: Set<String> = ["width", "height", "x", "y", "href", "xlink:href", "preserveAspectRatio"]
    guard node.name == "svg", node.namespace == svg, Set(node.attributes.keys).isSubset(of: wrapperAttributes),
          node.children.count == 1, let image = node.children.first, image.name == "image", image.namespace == svg,
          Set(image.attributes.keys).isSubset(of: imageAttributes), image.children.isEmpty,
          node.parts.allSatisfy({ if case .text(let value) = $0 { return value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }; return true }),
          image.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
          image.attributes["x"] == nil || image.attributes["x"] == "0",
          image.attributes["y"] == nil || image.attributes["y"] == "0",
          let href = image.attributes["href"] ?? image.attributes["xlink:href"],
          image.attributes["href"] == nil || image.attributes["xlink:href"] == nil else { throw EpubError.unsupported }
    // A wrapper must expose the whole raster. Crops/transforms/filters/clip paths cannot be flattened.
    func positive(_ value: String?) -> Double? {
        guard let value, let number = Double(value), number.isFinite, number > 0 else { return nil }; return number
    }
    guard let width = positive(image.attributes["width"]), let height = positive(image.attributes["height"]) else { throw EpubError.unsupported }
    if let box = node.attributes["viewBox"] {
        let tokens = box.split(whereSeparator: { $0.isWhitespace || $0 == "," })
        let values = tokens.compactMap { Double($0) }
        guard tokens.count == 4, values == [0, 0, width, height] else { throw EpubError.unsupported }
    }
    for element in [node, image] {
        if let aspect = element.attributes["preserveAspectRatio"], !["none", "xMidYMid meet"].contains(aspect) { throw EpubError.unsupported }
    }
    for (key, dimension) in [("width", width), ("height", height)] {
        if node.attributes["viewBox"] == nil {
            // Without a viewBox, missing/percentage viewport sizes cannot prove that nothing is cropped.
            guard positive(node.attributes[key]) == dimension else { throw EpubError.unsupported }
        } else if let value = node.attributes[key], value != "100%", positive(value) != dimension {
            throw EpubError.unsupported
        }
    }
    return href
}
