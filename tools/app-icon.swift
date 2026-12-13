// Run from the repository root with "swift tools/app-icon.swift" on macOS 13+.
// The same paths and gradient coordinates feed the iOS catalog and Android VectorDrawables.
import CoreGraphics
import Foundation
import ImageIO

let catalog = "iosApp/Assets.xcassets/AppIcon.appiconset"
let resources = "app/src/androidMain/res"
let space = CGColorSpace(name: CGColorSpace.sRGB)!
let canvas = CGPath(rect: CGRect(x: 0, y: 0, width: 100, height: 100), transform: nil)
func point(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: x, y: y) }

func squircle(x: CGFloat, degrees: CGFloat) -> CGPath {
    let path = CGMutablePath()
    // Cubic approximation of the fourth-power curve used by SquircleShape.
    path.move(to: point(0, -26))
    for i in 0..<4 {
        let turn = CGAffineTransform(rotationAngle: CGFloat(i) * .pi / 2)
        path.addCurve(to: point(26, 0), control1: point(21.3, -26), control2: point(26, -21.3), transform: turn)
    }
    path.closeSubpath()
    var placement = CGAffineTransform(translationX: x, y: 49).rotated(by: degrees * .pi / 180)
    return path.copy(using: &placement)!
}

let left = squircle(x: 36.5, degrees: 18)
let right = squircle(x: 63.5, degrees: -18)
let overlap = left.intersection(right)
let heart = CGMutablePath()
heart.move(to: point(50, 62))
heart.addCurve(to: point(37.8, 47.5), control1: point(47.3, 60.5), control2: point(37.8, 54))
heart.addCurve(to: point(50, 43), control1: point(37.8, 40.3), control2: point(46.1, 38.1))
heart.addCurve(to: point(62.2, 47.5), control1: point(53.9, 38.1), control2: point(62.2, 40.3))
heart.addCurve(to: point(50, 62), control1: point(62.2, 54), control2: point(52.7, 60.5))
heart.closeSubpath()

struct Layer {
    let path: CGPath
    let colors: [UInt32] // ARGB, evenly spaced
    let start: CGPoint
    let end: CGPoint
    let radius: CGFloat

    init(_ path: CGPath, _ colors: [UInt32], _ start: CGPoint = .zero, _ end: CGPoint = .zero, radius: CGFloat = 0) {
        self.path = path
        self.colors = colors
        self.start = start
        self.end = end
        self.radius = radius
    }
}

let light = [
    Layer(canvas, [0xfff0f8ff, 0xfff9f8ff, 0xffe6e5ff], point(24, 0), point(70, 100)),
    Layer(canvas, [0x8074cfff, 0x0074cfff], point(25, 60), radius: 48),
    Layer(canvas, [0x75ff9db7, 0x00ff9db7], point(77, 60), radius: 48)
]
let dark = [
    Layer(canvas, [0xff0a1533, 0xff1a1031], point(0, 0), point(100, 100)),
    Layer(canvas, [0x993158cb, 0x003158cb], point(26, 53), radius: 54),
    Layer(canvas, [0x998e1c62, 0x008e1c62], point(74, 53), radius: 54)
]
let mark = [
    Layer(left, [0xff55dbff, 0xff2780ff, 0xff5040fc], point(30, 21), point(18, 74)),
    Layer(right, [0xffffa37e, 0xffff396b, 0xffc124bb], point(70, 21), point(82, 74)),
    Layer(left, [0xb69edefe, 0x009edefe], point(36, 74), radius: 27),
    Layer(right, [0xb6ffa5c4, 0x00ffa5c4], point(64, 74), radius: 27),
    Layer(overlap, [0xffbd9cff, 0xff8038fb, 0xffef99ff], point(50, 24), point(50, 75)),
    Layer(heart, [0xffffffff])
]
let tinted = [
    Layer(canvas, [0xff000000]),
    Layer(left, [0xffeeeeee, 0xff909090], point(10, 23), point(44, 75)),
    Layer(right, [0xfffdfdfd, 0xffadadad], point(90, 23), point(56, 75)),
    Layer(overlap, [0xff888888, 0xff383838, 0xff888888], point(50, 24), point(50, 75)),
    Layer(heart, [0xffffffff])
]

func render(_ name: String, _ layers: [Layer]) {
    let context = CGContext(data: nil, width: 1024, height: 1024, bitsPerComponent: 8, bytesPerRow: 0,
                            space: space, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
    context.translateBy(x: 0, y: 1024)
    context.scaleBy(x: 10.24, y: -10.24)
    for layer in layers {
        let colors = layer.colors.map { argb in
            CGColor(colorSpace: space, components: [16, 8, 0, 24].map { CGFloat(argb >> $0 & 255) / 255 })!
        }
        context.saveGState()
        context.addPath(layer.path)
        if colors.count == 1 {
            context.setFillColor(colors[0])
            context.fillPath()
        } else {
            context.clip()
            let gradient = CGGradient(colorsSpace: space, colors: colors as CFArray, locations: nil)!
            if layer.radius > 0 {
                context.drawRadialGradient(gradient, startCenter: layer.start, startRadius: 0,
                                           endCenter: layer.start, endRadius: layer.radius, options: [])
            } else {
                context.drawLinearGradient(gradient, start: layer.start, end: layer.end,
                                           options: [.drawsBeforeStartLocation, .drawsAfterEndLocation])
            }
        }
        context.restoreGState()
    }
    let url = URL(fileURLWithPath: "\(catalog)/AppIcon\(name)-1024.png")
    let png = CGImageDestinationCreateWithURL(url as CFURL, "public.png" as CFString, 1, nil)!
    CGImageDestinationAddImage(png, context.makeImage()!, nil)
    precondition(CGImageDestinationFinalize(png))
}

func pathData(_ path: CGPath) -> String {
    var data = ""
    path.applyWithBlock { element in
        let p = element.pointee
        let (op, count) = [("M", 1), ("L", 1), ("Q", 2), ("C", 3), ("Z", 0)][Int(p.type.rawValue)]
        data += op + (0..<count).map { String(format: "%.3f,%.3f", p.points[$0].x, p.points[$0].y) }.joined(separator: " ")
    }
    return data
}

func vector(_ name: String, _ layers: [Layer]) throws {
    var xml = """
    <!-- Generated by tools/app-icon.swift -->
    <vector xmlns:android="http://schemas.android.com/apk/res/android"
        xmlns:aapt="http://schemas.android.com/aapt"
        android:width="48dp" android:height="48dp"
        android:viewportWidth="100" android:viewportHeight="100">

    """
    for layer in layers {
        let colors = layer.colors.map { String(format: "#%08X", $0) }
        xml += "    <path android:pathData=\"\(pathData(layer.path))\""
        if colors.count == 1 {
            xml += "\n        android:fillColor=\"\(colors[0])\" />\n"
            continue
        }
        let coords = layer.radius > 0
            ? "android:type=\"radial\" android:centerX=\"\(layer.start.x)\" android:centerY=\"\(layer.start.y)\" android:gradientRadius=\"\(layer.radius)\""
            : "android:startX=\"\(layer.start.x)\" android:startY=\"\(layer.start.y)\" android:endX=\"\(layer.end.x)\" android:endY=\"\(layer.end.y)\""
        let mid = colors.count == 3 ? " android:centerColor=\"\(colors[1])\"" : ""
        xml += ">\n"
        xml += """
                <aapt:attr name="android:fillColor">
                    <gradient \(coords)
                        android:startColor="\(colors[0])"\(mid) android:endColor="\(colors.last!)" />
                </aapt:attr>
            </path>

        """
    }
    try (xml + "</vector>\n").write(toFile: "\(resources)/drawable/together_icon_\(name).xml", atomically: true, encoding: .utf8)
}

render("", light + mark)
render("-dark", dark + mark)
render("-tinted", tinted)
try vector("background", light)
try vector("foreground", mark)
try vector("monochrome", [Layer(left.union(right).subtracting(heart), [0xffffffff])])
