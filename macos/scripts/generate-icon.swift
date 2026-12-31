#!/usr/bin/env swift
import AppKit
import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

// Generates a crisp vector macOS Shield icon directly into an Apple .icns file (no iconutil required).
let outPath = CommandLine.arguments.count > 1 ? CommandLine.arguments[1] : "AppIcon.icns"

let specs: [(Int, String)] = [
    (16, "icp4"),
    (32, "icp5"),
    (64, "icp6"),
    (128, "ic07"),
    (256, "ic08"),
    (512, "ic09"),
    (1024, "ic10"),
    (32, "ic11"),
    (64, "ic12"),
    (256, "ic13"),
    (512, "ic14")
]

let colorSpace = CGColorSpace(name: CGColorSpace.sRGB)!

func renderPng(px: Int) -> Data? {
    let size = CGFloat(px)
    guard let ctx = CGContext(
        data: nil,
        width: px,
        height: px,
        bitsPerComponent: 8,
        bytesPerRow: 0,
        space: colorSpace,
        bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
    ) else { return nil }

    let nsCtx = NSGraphicsContext(cgContext: ctx, flipped: false)
    NSGraphicsContext.saveGraphicsState()
    NSGraphicsContext.current = nsCtx

    // Rounded macOS squircle background
    let inset = size * 0.08
    let bgRect = NSRect(x: inset, y: inset, width: size - inset * 2, height: size - inset * 2)
    let corner = size * 0.22
    let bgPath = NSBezierPath(roundedRect: bgRect, xRadius: corner, yRadius: corner)
    let gradient = NSGradient(
        starting: NSColor(srgbRed: 0.14, green: 0.16, blue: 0.44, alpha: 1.0),
        ending: NSColor(srgbRed: 0.06, green: 0.08, blue: 0.20, alpha: 1.0)
    )!
    gradient.draw(in: bgPath, angle: -60)

    NSColor(srgbRed: 1, green: 1, blue: 1, alpha: 0.16).setStroke()
    bgPath.lineWidth = max(1, size * 0.014)
    bgPath.stroke()

    // Crisp shield silhouette
    let shield = NSBezierPath()
    let cx = size * 0.5
    shield.move(to: NSPoint(x: cx, y: size * 0.78))
    shield.line(to: NSPoint(x: size * 0.73, y: size * 0.68))
    shield.curve(
        to: NSPoint(x: cx, y: size * 0.22),
        controlPoint1: NSPoint(x: size * 0.73, y: size * 0.42),
        controlPoint2: NSPoint(x: size * 0.61, y: size * 0.29)
    )
    shield.curve(
        to: NSPoint(x: size * 0.27, y: size * 0.68),
        controlPoint1: NSPoint(x: size * 0.39, y: size * 0.29),
        controlPoint2: NSPoint(x: size * 0.27, y: size * 0.42)
    )
    shield.close()

    let shieldGrad = NSGradient(
        starting: NSColor(srgbRed: 0.36, green: 0.52, blue: 1.0, alpha: 1.0),
        ending: NSColor(srgbRed: 0.20, green: 0.82, blue: 0.68, alpha: 1.0)
    )!
    shieldGrad.draw(in: shield, angle: -45)

    // Crisp checkmark
    let check = NSBezierPath()
    check.move(to: NSPoint(x: size * 0.39, y: size * 0.50))
    check.line(to: NSPoint(x: size * 0.47, y: size * 0.42))
    check.line(to: NSPoint(x: size * 0.62, y: size * 0.59))
    check.lineWidth = max(1.5, size * 0.065)
    check.lineCapStyle = .round
    check.lineJoinStyle = .round
    NSColor.white.setStroke()
    check.stroke()

    NSGraphicsContext.restoreGraphicsState()

    guard let cgImage = ctx.makeImage() else { return nil }
    let mutableData = NSMutableData()
    guard let dest = CGImageDestinationCreateWithData(mutableData, UTType.png.identifier as CFString, 1, nil) else {
        return nil
    }
    CGImageDestinationAddImage(dest, cgImage, nil)
    guard CGImageDestinationFinalize(dest) else { return nil }
    return mutableData as Data
}

var body = Data()
var cache: [Int: Data] = [:]

for (px, fourCC) in specs {
    let png = cache[px] ?? renderPng(px: px)
    if let png {
        cache[px] = png
        body.append(contentsOf: fourCC.utf8)
        var chunkLen = UInt32(png.count + 8).bigEndian
        withUnsafeBytes(of: &chunkLen) { body.append(contentsOf: $0) }
        body.append(png)
    }
}

var icns = Data("icns".utf8)
var totalLen = UInt32(body.count + 8).bigEndian
withUnsafeBytes(of: &totalLen) { icns.append(contentsOf: $0) }
icns.append(body)

try icns.write(to: URL(fileURLWithPath: outPath))
