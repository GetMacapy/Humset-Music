import AppKit
import SwiftUI

/// Colors taken from a cover: a deep base for backgrounds and one vivid accent.
nonisolated struct Palette: Equatable, Sendable {
    struct RGB: Equatable, Sendable {
        var r: Double, g: Double, b: Double
        var color: Color { Color(red: r, green: g, blue: b) }

        init(r: Double, g: Double, b: Double) { (self.r, self.g, self.b) = (r, g, b) }

        init(hex: UInt32) {
            r = Double((hex >> 16) & 0xff) / 255
            g = Double((hex >> 8) & 0xff) / 255
            b = Double(hex & 0xff) / 255
        }

        init(h: Double, s: Double, v: Double) {
            let c = NSColor(hue: h, saturation: s, brightness: v, alpha: 1).usingColorSpace(.sRGB)!
            (r, g, b) = (c.redComponent, c.greenComponent, c.blueComponent)
        }

        /// Relative brightness as the eye sees it, 0…1.
        var luminance: Double { 0.2126 * r + 0.7152 * g + 0.0722 * b }

        /// The same color, darker by `factor` (0…1, 1 keeps it).
        func shaded(_ factor: Double) -> RGB { RGB(r: r * factor, g: g * factor, b: b * factor) }

        var hsv: (h: Double, s: Double, v: Double) {
            let c = NSColor(srgbRed: r, green: g, blue: b, alpha: 1)
            var h: CGFloat = 0, s: CGFloat = 0, v: CGFloat = 0, a: CGFloat = 0
            c.getHue(&h, saturation: &s, brightness: &v, alpha: &a)
            return (h, s, v)
        }
    }

    var base: RGB
    var accent: RGB

    static let fallback = Palette(base: RGB(hex: 0x121726), accent: RGB(hex: 0x8FB8FF))

    /// Bucket the cover's pixels by hue, saturation and brightness; the most common
    /// bucket becomes the base, the most vivid well-populated one the accent.
    static func extract(from image: CGImage) -> Palette {
        let side = 28
        var px = [UInt8](repeating: 0, count: side * side * 4)
        let ok = px.withUnsafeMutableBytes { buf -> Bool in
            guard let ctx = CGContext(data: buf.baseAddress, width: side, height: side, bitsPerComponent: 8,
                                      bytesPerRow: side * 4, space: CGColorSpace(name: CGColorSpace.sRGB)!,
                                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
            else { return false }
            ctx.interpolationQuality = .medium
            ctx.draw(image, in: CGRect(x: 0, y: 0, width: side, height: side))
            return true
        }
        guard ok else { return .fallback }

        struct Bin { var n = 0.0; var r = 0.0; var g = 0.0; var b = 0.0; var s = 0.0; var v = 0.0 }
        var bins = [Int: Bin]()
        for i in stride(from: 0, to: px.count, by: 4) {
            let c = RGB(r: Double(px[i]) / 255, g: Double(px[i + 1]) / 255, b: Double(px[i + 2]) / 255)
            let (h, s, v) = c.hsv
            let key = (s < 0.18 ? 99 : Int(h * 12) % 12) * 100 + min(Int(s * 3), 2) * 10 + min(Int(v * 3), 2)
            var bin = bins[key, default: Bin()]
            bin.n += 1; bin.r += c.r; bin.g += c.g; bin.b += c.b; bin.s += s; bin.v += v
            bins[key] = bin
        }
        let avg = bins.values.map { b in
            (n: b.n, c: RGB(r: b.r / b.n, g: b.g / b.n, b: b.b / b.n), s: b.s / b.n, v: b.v / b.n)
        }
        guard let dominant = avg.max(by: { $0.n < $1.n }) else { return .fallback }

        // Base: the dominant color pushed dark enough for white text on top.
        let d = dominant.c.hsv
        let base = RGB(h: d.h, s: min(d.s * 0.9, 0.75), v: min(max(d.v * 0.35, 0.08), 0.2))

        // Accent: vivid and reasonably common; lifted so it reads on the dark base.
        let total = avg.reduce(0) { $0 + $1.n }
        let vivid = avg
            .filter { $0.n / total > 0.015 && $0.s > 0.25 && $0.v > 0.25 }
            .max { a, b in a.s * a.v * sqrt(a.n) < b.s * b.v * sqrt(b.n) }
        let accent: RGB
        if let v = vivid {
            let h = v.c.hsv
            accent = RGB(h: h.h, s: min(max(h.s, 0.5), 0.85), v: max(h.v, 0.88))
        } else {
            // A grey cover: a pale tint of its own hue.
            accent = RGB(h: d.h, s: 0.12, v: 0.95)
        }
        return Palette(base: base, accent: accent)
    }
}

// MARK: - The room: a blurred cover filling the window

struct AmbientBackdrop: View {
    let url: String?
    let palette: Palette
    var strength: Double = 1
    /// The player and the menu bar panel stay lit by their cover even when pages are kept neutral.
    var lit = false

    var body: some View {
        let look = PrefStore.shared.look, style = prefs.backdrop
        let full = style == .aurora || lit && style != .plain
        ZStack {
            full ? palette.base.color : look.ground.color
            if full, let url {
                BlurredCover(url: url)
                    .opacity(min(0.95, (look.dark ? 0.55 : 0.6) * strength))
                    .id(url)
                    .transition(.opacity)
            }
            if full || style == .glow {
                RadialGradient(colors: [palette.accent.color.opacity((look.dark ? 0.22 : 0.14) * strength), .clear],
                               center: .topTrailing, startRadius: 0, endRadius: 900)
            }
            if look.dark {
                if full { LinearGradient(colors: [.black.opacity(0.15), .black.opacity(0.55)], startPoint: .top, endPoint: .bottom) }
            } else if full {
                LinearGradient(colors: [look.ground.color.opacity(0.62), look.ground.color.opacity(0.8)], startPoint: .top, endPoint: .bottom)
            }
        }
        .ignoresSafeArea()
        .animation(motion(.easeInOut(duration: 1.2)), value: url)
        .animation(motion(.easeInOut(duration: 1.2)), value: palette)
    }
}

/// A tiny copy of the cover, scaled up and blurred: soft color, no detail.
private struct BlurredCover: View {
    let url: String
    @State private var image: NSImage?

    var body: some View {
        GeometryReader { geo in
            if let image {
                Image(nsImage: image)
                    .resizable()
                    .interpolation(.high)
                    .aspectRatio(contentMode: .fill)
                    .frame(width: geo.size.width * 1.3, height: geo.size.height * 1.3)
                    .offset(x: -geo.size.width * 0.15, y: -geo.size.height * 0.15)
                    .blur(radius: 70)
                    .saturation(1.35)
            }
        }
        .task(id: url) { image = await Artwork.shared.image(url, pixels: 64) }
    }
}

// MARK: - Small pieces

/// Three bars that move while the current song plays.
struct EqualizerBars: View {
    var playing: Bool
    var color: Color
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        TimelineView(.animation(minimumInterval: 1 / 12, paused: !playing || reduceMotion)) { ctx in
            let t = ctx.date.timeIntervalSinceReferenceDate
            HStack(alignment: .bottom, spacing: 2) {
                ForEach(0..<3, id: \.self) { i in
                    let phase = sin(t * (5 + Double(i) * 1.7) + Double(i))
                    Capsule()
                        .fill(color)
                        .frame(width: 3, height: playing && !reduceMotion ? 5 + 7 * (phase + 1) / 2 : 6)
                }
            }
            .frame(width: 14, height: 13, alignment: .bottom)
        }
    }
}

struct PrimaryPill: ButtonStyle {
    var tint: Color
    var on: Color = .onInk
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 13, weight: .semibold))
            .foregroundStyle(on)
            .padding(.horizontal, 18)
            .padding(.vertical, 9)
            .background(Capsule().fill(tint))
            .opacity(configuration.isPressed ? 0.8 : 1)
            .contentShape(Capsule())
    }
}

struct GhostPill: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 13, weight: .semibold))
            .foregroundStyle(.ink1)
            .padding(.horizontal, 16)
            .padding(.vertical, 9)
            .background(Capsule().fill(.veil(configuration.isPressed ? 0.2 : 0.11)))
            .contentShape(Capsule())
    }
}

/// Plain icon buttons for transport controls.
struct IconButton: ButtonStyle {
    var size: CGFloat = 15
    var active = false
    var tint: Color = .ink1
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: size, weight: .semibold))
            .foregroundStyle(active ? tint : .ink2)
            .frame(width: size * 2, height: size * 2)
            .contentShape(Rectangle())
            .scaleEffect(configuration.isPressed ? 0.88 : 1)
            .animation(motion(.spring(response: 0.25, dampingFraction: 0.6)), value: configuration.isPressed)
    }
}
