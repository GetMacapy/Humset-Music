import AppKit
import SwiftUI

/// Ink on a ground, at strengths that all stay readable, and the theme's own color.
nonisolated struct Look: Equatable, Sendable {
    var dark: Bool
    var ground: Palette.RGB
    var sheet: Palette.RGB
    var raised: Palette.RGB
    var accent: Palette.RGB

    /// White on dark, near-black on light.
    var ink: Palette.RGB { dark ? .init(r: 1, g: 1, b: 1) : .init(hex: 0x111114) }
    var ink1: Color { ink.color.opacity(dark ? 0.96 : 1) }
    var ink2: Color { ink.color.opacity(dark ? 0.66 : 0.74) }
    var ink3: Color { ink.color.opacity(dark ? 0.5 : 0.62) }
    var warn: Color { Palette.RGB(hex: dark ? 0xFFB86B : 0x9A4A00).color }

    static func colors(_ skin: Skin, dark: Bool) -> Look {
        let t: (UInt32, UInt32, UInt32, UInt32) = dark ? darks[skin]! : lights[skin]!
        return Look(dark: dark, ground: .init(hex: t.0), sheet: .init(hex: t.1), raised: .init(hex: t.2), accent: .init(hex: t.3))
    }

    static func of(_ p: Prefs, systemDark: Bool) -> Look {
        let dark = p.theme == .dark || p.theme == .system && systemDark
        var l = colors(p.skin, dark: dark)
        if dark && p.black {
            l.ground = .init(r: 0, g: 0, b: 0)
            l.sheet = l.sheet.shaded(0.7)
            l.raised = l.raised.shaded(0.75)
        }
        return l
    }

    private static let darks: [Skin: (UInt32, UInt32, UInt32, UInt32)] = [
        .humset: (0x09090B, 0x1C1C1E, 0x2C2C2E, 0x64A8FF), .rose: (0x0B090A, 0x1E1B1C, 0x2E2A2B, 0xFF6482),
        .midnight: (0x0A101C, 0x141C2C, 0x202B40, 0x8FB6FF), .starlight: (0x11100D, 0x1E1C18, 0x2D2A24, 0xEBD3A4),
        .graphite: (0x111113, 0x1F1F22, 0x303034, 0xE5E5EA), .alpine: (0x0A110D, 0x141E18, 0x202D25, 0x7ED9A0),
        .lavender: (0x100D17, 0x1B1725, 0x292338, 0xC4A9FF), .desert: (0x140F0C, 0x211A16, 0x312721, 0xFFAF87),
    ]
    private static let lights: [Skin: (UInt32, UInt32, UInt32, UInt32)] = [
        .humset: (0xFFFFFF, 0xF7F7F9, 0xECECF0, 0x0062D6), .rose: (0xFFFFFF, 0xFAF7F8, 0xF2ECEE, 0xD91C45),
        .midnight: (0xF4F7FC, 0xFBFCFF, 0xE3EAF5, 0x23509E), .starlight: (0xFAF7F1, 0xFFFDF9, 0xEFE9DD, 0x7D5A1A),
        .graphite: (0xF5F5F7, 0xFDFDFE, 0xE6E6EA, 0x2C2C2E), .alpine: (0xF4F9F5, 0xFBFEFC, 0xE2EDE5, 0x1B6B3C),
        .lavender: (0xF8F6FD, 0xFEFDFF, 0xEAE4F6, 0x6740BF), .desert: (0xFCF6F2, 0xFFFDFB, 0xF2E6DE, 0xA1461C),
    ]
}

nonisolated extension Palette.RGB {
    private static func linear(_ v: Double) -> Double { v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4) }
    /// Brightness as WCAG counts it.
    var light: Double { 0.2126 * Self.linear(r) + 0.7152 * Self.linear(g) + 0.0722 * Self.linear(b) }
    func contrast(_ o: Palette.RGB) -> Double { (max(light, o.light) + 0.05) / (min(light, o.light) + 0.05) }
    func mixed(_ o: Palette.RGB, _ k: Double) -> Palette.RGB { .init(r: r + (o.r - r) * k, g: g + (o.g - g) * k, b: b + (o.b - b) * k) }

    /// The same color, moved toward the ink only as far as it needs to be read.
    func readable(on l: Look) -> Palette.RGB {
        let ground = l.dark ? l.raised : l.ground
        let toward = l.dark ? Palette.RGB(r: 1, g: 1, b: 1) : Palette.RGB(r: 0, g: 0, b: 0)
        var c = self
        for _ in 0..<18 where c.contrast(ground) < 4.5 { c = c.mixed(toward, 0.08) }
        return c
    }
}

nonisolated extension Palette {
    /// Text and symbols on top of the accent.
    var onAccent: Color {
        let ink = RGB(hex: 0x111114)
        return ink.contrast(accent) >= RGB(r: 1, g: 1, b: 1).contrast(accent) ? ink.color : .white
    }

    /// A cover's colors, made to sit on this look.
    func on(_ l: Look) -> Palette {
        if l.dark { return Palette(base: l.ground.light == 0 ? base.shaded(0.45) : base, accent: accent.readable(on: l)) }
        let h = accent.hsv
        return Palette(base: RGB(h: h.h, s: min(h.s * 0.16, 0.12), v: 0.97),
                       accent: RGB(h: h.h, s: h.s < 0.15 ? h.s : max(h.s, 0.6), v: 0.72).readable(on: l))
    }
}

extension PrefStore {
    /// A cover's colors as this look shows them.
    func lit(_ cover: Palette) -> Palette { cover.on(look) }

    /// What the window and its buttons are tinted with.
    func tint(_ cover: Palette) -> Palette {
        let l = look
        let ground = l.dark ? l.raised.shaded(0.6) : l.sheet
        switch now.accent {
        case .cover: return cover.on(l)
        case .theme: return Palette(base: ground, accent: l.accent)
        case .system:
            let c = NSColor.controlAccentColor.usingColorSpace(.sRGB) ?? .systemBlue
            return Palette(base: ground, accent: .init(r: c.redComponent, g: c.greenComponent, b: c.blueComponent)).kept(on: l, ground)
        case .custom:
            return Palette(base: ground, accent: .init(h: now.hue / 360, s: 0.55, v: 1)).kept(on: l, ground)
        }
    }
}

private extension Palette {
    func kept(on l: Look, _ ground: RGB) -> Palette { Palette(base: ground, accent: on(l).accent) }
}

extension ShapeStyle where Self == Color {
    static var ink1: Color { PrefStore.shared.look.ink1 }
    static var ink2: Color { PrefStore.shared.look.ink2 }
    static var ink3: Color { PrefStore.shared.look.ink3 }
    static var warn: Color { PrefStore.shared.look.warn }
    /// What reads on top of solid ink.
    static var onInk: Color { PrefStore.shared.look.dark ? .black : .white }
    /// A thin wash of ink, for things that sit a little above the ground.
    static func veil(_ a: Double) -> Color { PrefStore.shared.look.ink.color.opacity(a) }
}

extension Font {
    /// Page and song titles, in the chosen type style.
    static func display(_ size: CGFloat, weight: Font.Weight = .heavy) -> Font {
        switch prefs.type {
        case .loud: .system(size: size, weight: weight).width(.expanded)
        case .clean: .system(size: size, weight: weight == .black || weight == .heavy ? .bold : weight)
        case .system: .system(size: size * 0.94, weight: .semibold, design: .rounded)
        }
    }
}

/// Corner radii follow the setting.
func corner(_ r: CGFloat) -> CGFloat {
    switch prefs.corners {
    case .sharp: r * 0.4
    case .soft: r
    case .round: r * 1.6
    }
}

/// Movement, unless it was turned off here or in System Settings.
func motion(_ a: Animation) -> Animation? {
    prefs.motion && !NSWorkspace.shared.accessibilityDisplayShouldReduceMotion ? a : nil
}

/// Glass in the chosen style: liquid bends what's behind it, frosted only blurs, solid is plain.
struct Pane: ViewModifier {
    var radius: CGFloat
    var tint: Color
    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: corner(radius), style: .continuous)
        switch prefs.glass {
        case .liquid: content.glassEffect(.regular.tint(tint), in: shape)
        case .frosted: content.background { shape.fill(.regularMaterial); shape.fill(tint.opacity(0.5)) }
                .overlay(shape.strokeBorder(.veil(0.1)))
        case .solid: content.background(PrefStore.shared.look.sheet.color, in: shape).overlay(shape.strokeBorder(.veil(0.1)))
        }
    }
}

extension View {
    func pane(_ radius: CGFloat, tint: Color) -> some View { modifier(Pane(radius: radius, tint: tint)) }
}
