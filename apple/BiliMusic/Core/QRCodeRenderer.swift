import CoreImage
import CoreImage.CIFilterBuiltins
import Foundation

#if canImport(UIKit)
import UIKit
#else
import AppKit
#endif

/// 本地生成二维码位图，避免把登录 URL 交给第三方图片服务。
enum QRCodeRenderer {
    static func image(from string: String, size: CGFloat) -> PlatformImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(string.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage else { return nil }

        let scale = size / output.extent.width
        let scaled = output.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
        let context = CIContext()
        guard let cgImage = context.createCGImage(scaled, from: scaled.extent) else { return nil }

        #if os(macOS)
        return NSImage(cgImage: cgImage, size: NSSize(width: size, height: size))
        #else
        return UIImage(cgImage: cgImage)
        #endif
    }
}
