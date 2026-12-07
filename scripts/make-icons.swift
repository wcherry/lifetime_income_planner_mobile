// Draws the app icon for iOS and Android from one description, so both match the Mac app's icon.
//
//   swift scripts/make-icons.swift
//
// Writes:
// - iosApp/iosApp/Assets.xcassets/AppIcon.appiconset: one opaque 1024 px PNG (iOS makes the rest).
// - composeApp/src/androidMain/res/drawable/ic_launcher_{background,foreground}.xml: the
//   adaptive icon's layers as vectors (the launcher masks and scales them).
// - store/play-store-icon.png: the 512 px icon Google Play asks for.
//
// The artwork is the Mac app's (lifetime_income_planner_macos/scripts/make-icon.swift), measured
// there on a 1024 canvas whose rounded body runs from 100 to 924. Here the body is the whole
// icon: iOS and Android cut their own shapes, so the background fills the square.
import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()

// MARK: The artwork, in body units: 0...1, origin bottom left.

/// Converts a Mac-canvas fraction (0...1 of 1024) to a body fraction.
func body(_ v: Double) -> Double { (v * 1024 - 100) / 824 }
func body(_ p: (Double, Double)) -> (Double, Double) { (body(p.0), body(p.1)) }
func bodyLength(_ v: Double) -> Double { v * 1024 / 824 }

struct RGB { let r, g, b: Double
    var hex: String { String(format: "#%02X%02X%02X", Int((r * 255).rounded()), Int((g * 255).rounded()), Int((b * 255).rounded())) }
}
let gradientStart = RGB(r: 0.09, g: 0.33, b: 0.75)   // bottom left
let gradientEnd = RGB(r: 0.13, g: 0.62, b: 0.62)     // top right
let gradientAngle = 60.0                              // degrees, counterclockwise from +x
let line = [(0.27, 0.36), (0.42, 0.50), (0.53, 0.44), (0.73, 0.66)].map(body)
let lineWidth = bodyLength(0.055)
let dotDiameter = bodyLength(0.075)
let baseline = (from: body((0.25, 0.27)), to: body((0.75, 0.27)))
let baselineWidth = bodyLength(0.022)
let baselineAlpha = 0.55

/// The gradient's ends for a square of side `side` centred at (c, c), the way NSGradient lays an
/// angled gradient over a rect: through the centre, reaching the far corners. Origin bottom left.
func gradientEnds(side: Double, c: Double) -> (start: (Double, Double), end: (Double, Double)) {
    let a = gradientAngle * .pi / 180
    let half = side / 2 * (abs(cos(a)) + abs(sin(a)))
    return ((c - cos(a) * half, c - sin(a) * half), (c + cos(a) * half, c + sin(a) * half))
}

// MARK: PNG (iOS, Play Store)

func png(size: Int, to url: URL) throws {
    let s = Double(size)
    let space = CGColorSpace(name: CGColorSpace.sRGB)!
    // No alpha channel: the App Store rejects icons with one.
    let ctx = CGContext(data: nil, width: size, height: size, bitsPerComponent: 8, bytesPerRow: 0, space: space,
                        bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
    func color(_ c: RGB, _ alpha: Double = 1) -> CGColor { CGColor(colorSpace: space, components: [c.r, c.g, c.b, alpha])! }
    let ends = gradientEnds(side: s, c: s / 2)
    let gradient = CGGradient(colorsSpace: space, colors: [color(gradientStart), color(gradientEnd)] as CFArray,
                              locations: [0, 1])!
    ctx.drawLinearGradient(gradient, start: CGPoint(x: ends.start.0, y: ends.start.1),
                           end: CGPoint(x: ends.end.0, y: ends.end.1),
                           options: [.drawsBeforeStartLocation, .drawsAfterEndLocation])
    let white = CGColor(colorSpace: space, components: [1, 1, 1, 1])!
    ctx.setLineCap(.round)
    ctx.setLineJoin(.round)
    ctx.setStrokeColor(white)
    ctx.setLineWidth(lineWidth * s)
    ctx.addLines(between: line.map { CGPoint(x: $0.0 * s, y: $0.1 * s) })
    ctx.strokePath()
    let tip = line.last!, d = dotDiameter * s
    ctx.setFillColor(white)
    ctx.fillEllipse(in: CGRect(x: tip.0 * s - d / 2, y: tip.1 * s - d / 2, width: d, height: d))
    ctx.setStrokeColor(CGColor(colorSpace: space, components: [1, 1, 1, baselineAlpha])!)
    ctx.setLineWidth(baselineWidth * s)
    ctx.addLines(between: [CGPoint(x: baseline.from.0 * s, y: baseline.from.1 * s),
                           CGPoint(x: baseline.to.0 * s, y: baseline.to.1 * s)])
    ctx.strokePath()

    try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
    let dest = CGImageDestinationCreateWithURL(url as CFURL, UTType.png.identifier as CFString, 1, nil)!
    CGImageDestinationAddImage(dest, ctx.makeImage()!, nil)
    guard CGImageDestinationFinalize(dest) else { throw CocoaError(.fileWriteUnknown) }
    print("wrote", url.path.replacingOccurrences(of: root.path + "/", with: ""))
}

func write(_ text: String, to path: String) throws {
    let url = root.appending(path: path)
    try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
    try text.write(to: url, atomically: true, encoding: .utf8)
    print("wrote", path)
}

// iOS
let iconset = "iosApp/iosApp/Assets.xcassets/AppIcon.appiconset"
try png(size: 1024, to: root.appending(path: "\(iconset)/AppIcon.png"))
try write("""
{
  "images" : [
    { "filename" : "AppIcon.png", "idiom" : "universal", "platform" : "ios", "size" : "1024x1024" }
  ],
  "info" : { "author" : "xcode", "version" : 1 }
}

""", to: "\(iconset)/Contents.json")
try write("""
{
  "info" : { "author" : "xcode", "version" : 1 }
}

""", to: "iosApp/iosApp/Assets.xcassets/Contents.json")

// Google Play
try png(size: 512, to: root.appending(path: "store/play-store-icon.png"))

// MARK: Android adaptive icon (108 dp canvas; the body is the 72 dp the launcher shows)

let canvas = 108.0, shown = 72.0, offset = (canvas - shown) / 2
/// Body units to viewport units, origin top left.
func dp(_ p: (Double, Double)) -> String { "\(fmt(offset + p.0 * shown)),\(fmt(offset + (1 - p.1) * shown))" }
func fmt(_ v: Double) -> String { String(format: "%.2f", v).replacingOccurrences(of: #"\.?0+$"#, with: "", options: .regularExpression) }

let ends = gradientEnds(side: canvas, c: canvas / 2)
try write("""
<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by scripts/make-icons.swift. Don't edit by hand. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp" android:height="108dp"
    android:viewportWidth="108" android:viewportHeight="108">
    <path android:pathData="M0,0h108v108h-108z">
        <aapt:attr name="android:fillColor">
            <gradient android:type="linear"
                android:startX="\(fmt(ends.start.0))" android:startY="\(fmt(canvas - ends.start.1))"
                android:endX="\(fmt(ends.end.0))" android:endY="\(fmt(canvas - ends.end.1))"
                android:startColor="\(gradientStart.hex)" android:endColor="\(gradientEnd.hex)" />
        </aapt:attr>
    </path>
</vector>

""", to: "composeApp/src/androidMain/res/drawable/ic_launcher_background.xml")

let tip = line.last!, r = dotDiameter * shown / 2
let tipX = offset + tip.0 * shown, tipY = offset + (1 - tip.1) * shown
let foregroundPaths = """
    <path android:strokeColor="#FFFFFF" android:strokeAlpha="\(fmt(baselineAlpha))" android:strokeWidth="\(fmt(baselineWidth * shown))"
        android:strokeLineCap="round" android:pathData="M\(dp(baseline.from)) L\(dp(baseline.to))" />
    <path android:strokeColor="#FFFFFF" android:strokeWidth="\(fmt(lineWidth * shown))" android:strokeLineCap="round"
        android:strokeLineJoin="round" android:fillColor="#00000000"
        android:pathData="M\(line.map(dp).joined(separator: " L"))" />
    <path android:fillColor="#FFFFFF"
        android:pathData="M\(fmt(tipX - r)),\(fmt(tipY)) a\(fmt(r)),\(fmt(r)) 0,1 0,\(fmt(2 * r)),0 a\(fmt(r)),\(fmt(r)) 0,1 0,\(fmt(-2 * r)),0" />
"""
try write("""
<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by scripts/make-icons.swift. Don't edit by hand.
     The Mac icon's rising line and baseline; inside the 66 dp safe zone of the 108 dp canvas. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp" android:height="108dp"
    android:viewportWidth="108" android:viewportHeight="108">
\(foregroundPaths)
</vector>

""", to: "composeApp/src/androidMain/res/drawable/ic_launcher_foreground.xml")
