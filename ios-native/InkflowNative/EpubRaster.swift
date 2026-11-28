import Foundation
import ImageIO
import CoreGraphics

/// Fully decoded on the EPUB worker. No paths or encoded bytes reach a network-capable renderer.
struct EpubRaster: @unchecked Sendable {
    let image: CGImage
    let hash: String
    let path: String

    static func decode(_ data: Data, mediaType: String, path: String, remainingPixels: Int = 32_000_000) throws -> Self {
        let types = ["image/jpeg": "public.jpeg", "image/png": "public.png", "image/gif": "com.compuserve.gif"]
        guard let expected = types[mediaType],
              let source = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary),
              CGImageSourceGetType(source) as String? == expected,
              CGImageSourceGetCount(source) == 1,
              CGImageSourceGetStatus(source) == .statusComplete,
              let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = properties[kCGImagePropertyPixelWidth] as? Int,
              let height = properties[kCGImagePropertyPixelHeight] as? Int else { throw EpubError.unsupported }
        guard width > 0, height > 0, width <= 8192, height <= 8192, width <= min(16_000_000, remainingPixels) / height else { throw EpubError.limit }
        // ImageIO applies EXIF orientation here; decoding and allocation happen off the UI actor.
        guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: max(width, height),
            kCGImageSourceShouldCacheImmediately: true
        ] as CFDictionary), CGImageSourceGetStatusAtIndex(source, 0) == .statusComplete else { throw EpubError.integrity }
        return Self(image: image, hash: epubDigest(data), path: path)
    }
}

struct EpubIllustration: Sendable {
    let offset: Int
    let raster: EpubRaster
}
