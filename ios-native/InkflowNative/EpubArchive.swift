import Foundation
import CryptoKit
import ZIPFoundation

struct EpubLimits {
    var archiveBytes = 64 * 1024 * 1024
    var entries = 4096
    var metadataBytes = 1024 * 1024
    var chapterBytes = 4 * 1024 * 1024
    var totalBytes = 64 * 1024 * 1024
    var imageBytes = 8 * 1024 * 1024
    var imagePixels = 32_000_000
}

/// Reads required publication resources only. ZIPFoundation's public iterator is not a strict whole-directory validator.
final class EpubArchive {
    private let archive: Archive
    private let limits: EpubLimits
    private var entries: [String: Entry] = [:]
    private var consumed: Set<String> = []
    private var totalBytes = 0
    private(set) var extractionCount = 0
    init(url: URL, limits: EpubLimits = EpubLimits()) throws {
        self.limits = limits
        let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? Int.max
        guard size <= limits.archiveBytes else { throw EpubError.limit }
        do { archive = try Archive(url: url, accessMode: .read) }
        catch { throw EpubError.invalid }
        var count = 0
        for entry in archive {
            try Task.checkCancellation(); count += 1
            guard count <= limits.entries else { throw EpubError.limit }
            guard entry.type != .symlink else { throw EpubError.unsupported }
            if entry.type == .directory { continue }
            let path = try Self.entryPath(entry.path)
            guard entries[path] == nil else { throw EpubError.invalid }
            entries[path] = entry
        }
        if entries["META-INF/encryption.xml"] != nil || entries["META-INF/rights.xml"] != nil { throw EpubError.unsupported }
    }
    static func entryPath(_ path: String) throws -> String {
        guard !path.isEmpty, !path.hasPrefix("/"), !path.contains("\\"), !path.contains("\0"),
              !path.split(separator: "/", omittingEmptySubsequences: false).contains(where: { $0 == "." || $0 == ".." || $0.isEmpty }),
              !path.contains(":") else { throw EpubError.invalid }
        return path.precomposedStringWithCanonicalMapping
    }
    static func resolve(base: String, href: String) throws -> (path: String, fragment: String?) {
        guard let components = URLComponents(string: href), components.scheme == nil, components.host == nil,
              components.query == nil, !href.hasPrefix("/"), !href.contains("\\"),
              let decoded = components.percentEncodedPath.removingPercentEncoding, !decoded.hasPrefix("/"),
              !decoded.contains("\\"), !decoded.contains("\0") else { throw EpubError.unsupported }
        var parts = base.split(separator: "/").dropLast().map(String.init)
        if decoded.isEmpty { return (try entryPath(base), components.fragment) }
        for part in decoded.split(separator: "/", omittingEmptySubsequences: false) {
            if part == ".." { guard !parts.isEmpty else { throw EpubError.invalid }; parts.removeLast() }
            else if part != "." && !part.isEmpty { parts.append(String(part)) }
            else if part.isEmpty { throw EpubError.invalid }
        }
        return (try entryPath(parts.joined(separator: "/")), components.fragment)
    }
    func read(_ path: String, maximum: Int) throws -> Data {
        try Task.checkCancellation()
        guard let entry = entries[path], entry.type == .file else { throw EpubError.invalid }
        guard entry.uncompressedSize <= UInt64(maximum) else { throw EpubError.limit }
        extractionCount += 1
        var data = Data()
        let checksum: CRC32
        do {
            checksum = try archive.extract(entry, bufferSize: 32 * 1024, skipCRC32: false) { chunk in
                try Task.checkCancellation()
                guard chunk.count <= maximum - data.count else { throw EpubError.limit }
                if !self.consumed.contains(path) {
                    guard chunk.count <= self.limits.totalBytes - self.totalBytes else { throw EpubError.limit }
                    self.totalBytes += chunk.count
                }
                data.append(chunk)
            }
        } catch let error as EpubError { throw error }
        catch is CancellationError { throw CancellationError() }
        catch { throw EpubError.integrity }
        guard UInt64(data.count) == entry.uncompressedSize, checksum == entry.checksum else { throw EpubError.integrity }
        consumed.insert(path)
        return data
    }
    func publication(hash: String) throws -> EpubPublication {
        guard let mimetype = entries["mimetype"], !mimetype.isCompressed,
              try read("mimetype", maximum: 64) == Data("application/epub+zip".utf8) else { throw EpubError.invalid }
        let container = try epubXML(read("META-INF/container.xml", maximum: limits.metadataBytes))
        guard container.name == "container", container.namespace == "urn:oasis:names:tc:opendocument:xmlns:container",
              let rootfile = container.descendants("rootfile").first,
              rootfile.attributes["media-type"] == "application/oebps-package+xml",
              let fullPath = rootfile.attributes["full-path"] else { throw EpubError.invalid }
        let opfPath = try Self.entryPath(fullPath)
        let package = try epubXML(read(opfPath, maximum: limits.metadataBytes))
        guard package.name == "package", package.namespace == "http://www.idpf.org/2007/opf",
              ["2.0", "3.0"].contains(package.attributes["version"] ?? ""),
              let metadata = package.children.first(where: { $0.name == "metadata" }),
              let manifest = package.children.first(where: { $0.name == "manifest" }),
              let spine = package.children.first(where: { $0.name == "spine" }) else { throw EpubError.unsupported }
        guard !metadata.children.contains(where: { ($0.attributes["property"] == "rendition:layout" && $0.text.trimmingCharacters(in: .whitespacesAndNewlines) == "pre-paginated") ||
            ($0.attributes["name"] == "fixed-layout" && $0.attributes["content"] == "true") }),
              !package.children.contains(where: { $0.name == "bindings" }) else { throw EpubError.unsupported }
        var items: [String: EpubXMLNode] = [:], paths: [String: String] = [:]
        for item in manifest.children {
            guard item.name == "item", let id = item.attributes["id"], !id.isEmpty, items[id] == nil,
                  let href = item.attributes["href"] else { throw EpubError.invalid }
            items[id] = item
            // Unreferenced remote/unsupported resources are never read or executed.
            if let local = try? Self.resolve(base: opfPath, href: href), local.fragment == nil { paths[id] = local.path }
        }
        let title = metadata.children.first(where: { $0.name == "title" })?.text.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        var rasters: [String: EpubRaster] = [:]
        var pixels = 0, decodedBytes = 0, illustrationCount = 0
        func image(base: String, href: String, wrappers: Set<String> = []) throws -> EpubRaster {
            let reference = try Self.resolve(base: base, href: href)
            guard reference.fragment == nil, !wrappers.contains(reference.path), wrappers.count < 4 else { throw EpubError.unsupported }
            if let cached = rasters[reference.path] { return cached }
            let matching = items.filter { paths[$0.key] == reference.path }
            let types = Set(matching.values.compactMap { $0.attributes["media-type"] })
            guard types.count == 1, let type = types.first, ["image/jpeg", "image/png", "image/gif", "image/svg+xml"].contains(type),
                  matching.values.allSatisfy({ $0.attributes["fallback"] == nil }) else { throw EpubError.unsupported }
            if type == "image/svg+xml" {
                let wrapper = try epubXML(read(reference.path, maximum: limits.metadataBytes))
                let raster = try image(base: reference.path, href: svgRasterReference(wrapper), wrappers: wrappers.union([reference.path]))
                rasters[reference.path] = raster
                return raster
            }
            let data = try read(reference.path, maximum: limits.imageBytes)
            let raster = try EpubRaster.decode(data, mediaType: type, path: reference.path, remainingPixels: limits.imagePixels - pixels)
            pixels += raster.image.width * raster.image.height
            decodedBytes += raster.image.bytesPerRow * raster.image.height
            guard decodedBytes <= 128 * 1024 * 1024 else { throw EpubError.limit }
            rasters[reference.path] = raster
            return raster
        }
        var chapters: [EpubChapter] = []
        var projectedBytes = 0
        var projectionCache: [String: (value: EpubTextProjection, title: String, hash: String, bytes: Int)] = [:]
        var validatedStylesheets: Set<String> = []
        guard spine.children.count <= 2048 else { throw EpubError.limit }
        for (ordinal, ref) in spine.children.enumerated() {
            guard ref.name == "itemref", let id = ref.attributes["idref"], let item = items[id], let path = paths[id] else { throw EpubError.invalid }
            guard ref.attributes["linear"] != "no", item.attributes["media-type"] == "application/xhtml+xml",
                  item.attributes["media-overlay"] == nil,
                  Set((item.attributes["properties"] ?? "").split(separator: " ")).isDisjoint(with: ["scripted", "remote-resources", "mathml"]),
                  !(ref.attributes["properties"] ?? "").contains("pre-paginated") else { throw EpubError.unsupported }
            if projectionCache[path] == nil {
                let html = try epubXML(read(path, maximum: limits.chapterBytes))
                guard html.descendants("script").isEmpty, html.descendants("base").isEmpty else { throw EpubError.unsupported }
                for style in html.descendants("style") { try EpubCSS.stylesheet(style.text) }
                for link in html.descendants("link") where (link.attributes["rel"] ?? "").lowercased().split(separator: " ").contains("stylesheet") {
                    guard let href = link.attributes["href"] else { throw EpubError.invalid }
                    let cssPath = try Self.resolve(base: path, href: href)
                    guard cssPath.fragment == nil,
                          items.contains(where: { paths[$0.key] == cssPath.path && $0.value.attributes["media-type"] == "text/css" }) else { throw EpubError.unsupported }
                    if !validatedStylesheets.contains(cssPath.path) {
                        guard let css = String(data: try read(cssPath.path, maximum: limits.metadataBytes), encoding: .utf8) else { throw EpubError.unsupported }
                        try EpubCSS.stylesheet(css)
                        validatedStylesheets.insert(cssPath.path)
                    }
                }
                let projection = try EpubTextProjection.project(html) { try image(base: path, href: $0) }
                // v1 text-only hashes stay byte-for-byte compatible. Images add resource identity in v2.
                var hashData = Data(projection.text.utf8)
                for illustration in projection.illustrations {
                    hashData.append(Data("\0image-v2:\(illustration.offset):\(illustration.raster.path):\(illustration.raster.hash)".utf8))
                }
                let title = html.descendants("title").first?.text.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                projectionCache[path] = (projection, title, epubDigest(hashData), projection.text.utf8.count)
            }
            guard let cached = projectionCache[path] else { throw EpubError.invalid }
            let projection = cached.value
            illustrationCount += projection.illustrations.count
            projectedBytes += cached.bytes
            guard projectedBytes <= limits.totalBytes, illustrationCount <= 4096 else { throw EpubError.limit }
            chapters.append(EpubChapter(spineOrdinal: ordinal, manifestID: id, path: path, title: cached.title,
                text: projection.text, hash: cached.hash, fragments: projection.fragments, illustrations: projection.illustrations))
            guard chapters.count <= 2048 else { throw EpubError.limit }
        }
        guard !chapters.isEmpty else { throw EpubError.invalid }
        var toc: [EpubTOCEntry] = []
        func target(base: String, href: String, label: String, depth: Int) throws {
            let resolved = try Self.resolve(base: base, href: href)
            guard let index = chapters.firstIndex(where: { $0.path == resolved.path }) else { throw EpubError.unsupported }
            let offset: Int
            if let fragment = resolved.fragment, !fragment.isEmpty {
                guard let value = chapters[index].fragments[fragment] else { throw EpubError.unsupported }; offset = value
            } else { offset = 0 }
            toc.append(EpubTOCEntry(id: toc.count, title: label.trimmingCharacters(in: .whitespacesAndNewlines), chapterIndex: index, offset: offset, depth: depth))
        }
        if let navID = items.keys.sorted().first(where: { (items[$0]?.attributes["properties"] ?? "").split(separator: " ").contains("nav") }) {
            guard let path = paths[navID], items[navID]?.attributes["media-type"] == "application/xhtml+xml" else { throw EpubError.unsupported }
            let nav = try epubXML(read(path, maximum: limits.metadataBytes))
            guard nav.name == "html", nav.namespace == "http://www.w3.org/1999/xhtml",
                  nav.descendants("script").isEmpty,
                  let element = nav.descendants("nav").first(where: { ($0.attributes["epub:type"] ?? "").split(separator: " ").contains("toc") }) else { throw EpubError.unsupported }
            func walk(_ node: EpubXMLNode, depth: Int) throws {
                for child in node.children {
                    if child.name == "a", let href = child.attributes["href"] { try target(base: path, href: href, label: child.text, depth: depth) }
                    else { try walk(child, depth: depth + (child.name == "ol" ? 1 : 0)) }
                }
            }
            try walk(element, depth: -1)
        } else if let ncxID = spine.attributes["toc"] ?? items.keys.sorted().first(where: { items[$0]?.attributes["media-type"] == "application/x-dtbncx+xml" }) {
            guard let path = paths[ncxID] else { throw EpubError.invalid }
            let ncx = try epubXML(read(path, maximum: limits.metadataBytes))
            guard ncx.name == "ncx", ncx.namespace == "http://www.daisy.org/z3986/2005/ncx/",
                  let map = ncx.descendants("navMap").first else { throw EpubError.invalid }
            func walk(_ node: EpubXMLNode, depth: Int) throws {
                for point in node.children where point.name == "navPoint" {
                    guard let content = point.children.first(where: { $0.name == "content" }), let href = content.attributes["src"] else { throw EpubError.invalid }
                    try target(base: path, href: href, label: point.children.first(where: { $0.name == "navLabel" })?.text ?? "", depth: depth)
                    try walk(point, depth: depth + 1)
                }
            }
            try walk(map, depth: 0)
        }
        if toc.isEmpty { toc = chapters.enumerated().map { EpubTOCEntry(id: $0.offset, title: $0.element.title, chapterIndex: $0.offset, offset: 0, depth: 0) } }
        return EpubPublication(archiveHash: hash, title: title, chapters: chapters, toc: toc)
    }
}

struct PreparedEpub: Sendable { let url: URL; let hash: String; let title: String }

enum EpubWorker {
    static func prepare(_ source: URL) async throws -> PreparedEpub {
        let task = Task.detached(priority: .userInitiated) { () throws -> PreparedEpub in
            let scoped = source.startAccessingSecurityScopedResource()
            defer { if scoped { source.stopAccessingSecurityScopedResource() } }
            let target = FileManager.default.temporaryDirectory.appendingPathComponent("inkflow-epub-\(UUID().uuidString).epub")
            do {
                let hash = try copy(source, to: target)
                let publication = try EpubArchive(url: target).publication(hash: hash)
                try Task.checkCancellation()
                return PreparedEpub(url: target, hash: hash, title: publication.title)
            } catch { try? FileManager.default.removeItem(at: target); throw error }
        }
        return try await withTaskCancellationHandler { try await task.value } onCancel: { task.cancel() }
    }
    static func load(_ url: URL, expectedHash: String) async throws -> EpubPublication {
        let task = Task.detached(priority: .userInitiated) {
            let hash = try hashFile(url)
            guard hash == expectedHash else { throw EpubError.changed }
            return try EpubArchive(url: url).publication(hash: hash)
        }
        return try await withTaskCancellationHandler { try await task.value } onCancel: { task.cancel() }
    }
    static func discard(_ url: URL) async { await Task.detached { try? FileManager.default.removeItem(at: url) }.value }
    static func install(_ prepared: PreparedEpub, to target: URL) async throws -> Bool {
        try await Task.detached {
            guard !FileManager.default.fileExists(atPath: target.path) else {
                guard try hashFile(target) == prepared.hash else { throw EpubError.changed }; return false
            }
            try FileManager.default.moveItem(at: prepared.url, to: target)
            return true
        }.value
    }
    private static func copy(_ source: URL, to target: URL) throws -> String {
        guard FileManager.default.createFile(atPath: target.path, contents: nil) else { throw EpubError.invalid }
        let input = try FileHandle(forReadingFrom: source), output = try FileHandle(forWritingTo: target)
        defer { try? input.close(); try? output.close() }
        return try stream(input) { try output.write(contentsOf: $0) }
    }
    static func hashFile(_ url: URL) throws -> String {
        let input = try FileHandle(forReadingFrom: url); defer { try? input.close() }
        return try stream(input) { _ in }
    }
    private static func stream(_ input: FileHandle, consumer: (Data) throws -> Void) throws -> String {
        var hash = SHA256(), total = 0
        while let data = try input.read(upToCount: 64 * 1024), !data.isEmpty {
            try Task.checkCancellation(); total += data.count
            guard total <= 64 * 1024 * 1024 else { throw EpubError.limit }
            hash.update(data: data); try consumer(data)
        }
        return hash.finalize().map { String(format: "%02x", $0) }.joined()
    }
}
