import AppKit
import Observation

// The names in quotes are the ones the Android app uses, so a backup from either opens in both.

nonisolated enum ThemeMode: String, CaseIterable { case system = "SYSTEM", light = "LIGHT", dark = "DARK" }
nonisolated enum Skin: String, CaseIterable, Identifiable {
    case humset = "HUMSET", rose = "ROSE", midnight = "MIDNIGHT", starlight = "STARLIGHT"
    case graphite = "GRAPHITE", alpine = "ALPINE", lavender = "LAVENDER", desert = "DESERT"
    var id: String { rawValue }
    var name: String { self == .humset ? "Humset" : rawValue.capitalized }
}
/// Where the color of buttons and highlights comes from.
nonisolated enum AccentSource: String, CaseIterable { case cover = "COVER", theme = "HUMSET", system = "WALLPAPER", custom = "CUSTOM" }
/// AURORA melts the cover behind everything; GLOW is a hint of it; CLEAN lights only the player.
nonisolated enum BackdropStyle: String, CaseIterable { case aurora = "AURORA", glow = "GLOW", clean = "CLEAN", plain = "PLAIN" }
nonisolated enum TypeStyle: String, CaseIterable { case loud = "LOUD", clean = "CLEAN", system = "SYSTEM" }
nonisolated enum GlassStyle: String, CaseIterable { case liquid = "LIQUID", frosted = "FROSTED", solid = "SOLID" }
nonisolated enum CornerStyle: String, CaseIterable { case sharp = "SHARP", soft = "SOFT", round = "ROUND" }
nonisolated enum RowDensity: String, CaseIterable { case compact = "COMPACT", comfortable = "COMFORTABLE" }
nonisolated enum CoverStyle: String, CaseIterable { case deck = "DECK", full = "FULL", vinyl = "VINYL" }
nonisolated enum ScrubStyle: String, CaseIterable { case line = "LINE", wave = "WAVE", bars = "BARS" }
nonisolated enum StartTab: String, CaseIterable { case home = "HOME", library = "LIBRARY", search = "SEARCH" }
nonisolated enum Quality: String, CaseIterable { case high = "HIGH", saver = "SAVER" }
nonisolated enum LyricSize: String, CaseIterable { case small = "SMALL", medium = "MEDIUM", large = "LARGE" }

nonisolated let eqFrequencies: [Double] = [60, 230, 910, 3600, 14000]
nonisolated let eqPresets: [(name: String, gains: [Double])] = [
    ("Flat", [0, 0, 0, 0, 0]), ("Bass", [6, 4, 0, 0, 1]), ("Vocal", [-2, 1, 4, 3, 0]), ("Bright", [-1, 0, 1, 4, 6]),
    ("Rock", [5, 2, -1, 3, 5]), ("Electronic", [5, 3, -1, 2, 4]), ("Acoustic", [3, 2, 1, 3, 2]), ("Late night", [-4, -1, 2, 1, -2]),
]

/// Everything a person can set.
nonisolated struct Prefs: Equatable {
    // Appearance
    var theme = ThemeMode.dark
    var skin = Skin.humset
    var black = false
    var accent = AccentSource.cover
    var hue = 262.0
    var backdrop = BackdropStyle.aurora
    var glass = GlassStyle.liquid
    var type = TypeStyle.loud
    var corners = CornerStyle.soft
    var density = RowDensity.comfortable
    var motion = true
    // Player
    var cover = CoverStyle.deck
    var scrub = ScrubStyle.line
    var seekStep = 10
    var keepScreenOn = false
    var volumeBar = true
    var lyricSize = LyricSize.medium
    var lyricsInLatin = false
    // Browsing
    var startTab = StartTab.home
    var showRecent = true
    // Playback
    var quality = Quality.high
    var downloadQuality = Quality.high
    var downloadOnWifi = true
    var cacheMb = 512
    var autoplay = true
    var pauseOnUnplug = true
    var keepHistory = true
    var downloadLiked = false
    // Sound
    var speed = 1.0
    var pitch = 1.0
    var skipSilence = false
    var fadeSecs = 0
    var eqOn = false
    var eq = [Double](repeating: 0, count: 5)
    var bass = 0.0
    var boost = 0.0

    init() {}

    /// Unknown or broken values keep their default.
    init(_ o: [String: Any]) {
        func pick<T: RawRepresentable>(_ k: String, _ v: inout T) where T.RawValue == String {
            if let s = o[k] as? String, let x = T(rawValue: s) { v = x }
        }
        func flag(_ k: String, _ v: inout Bool) { if let b = o[k] as? Bool { v = b } }
        func num(_ k: String, _ v: inout Double, _ r: ClosedRange<Double>) {
            if let n = (o[k] as? NSNumber)?.doubleValue, n.isFinite { v = min(max(n, r.lowerBound), r.upperBound) }
        }
        func whole(_ k: String, _ v: inout Int, _ r: ClosedRange<Int>) {
            if let n = (o[k] as? NSNumber)?.intValue { v = min(max(n, r.lowerBound), r.upperBound) }
        }
        pick("theme", &theme); pick("skin", &skin); flag("black", &black); pick("accent", &accent); num("hue", &hue, 0...360)
        pick("backdrop", &backdrop); pick("glass", &glass); pick("type", &type); pick("corners", &corners)
        pick("density", &density); flag("motion", &motion)
        pick("cover", &cover); pick("scrub", &scrub); whole("seekStep", &seekStep, 5...30); flag("keepScreenOn", &keepScreenOn)
        flag("volumeBar", &volumeBar); pick("lyricSize", &lyricSize); flag("lyricsInLatin", &lyricsInLatin)
        pick("startTab", &startTab); flag("showRecent", &showRecent)
        pick("wifiQuality", &quality); pick("downloadQuality", &downloadQuality); flag("downloadOnWifi", &downloadOnWifi)
        flag("autoplay", &autoplay); flag("pauseOnUnplug", &pauseOnUnplug); flag("keepHistory", &keepHistory); flag("downloadLiked", &downloadLiked); whole("cacheMb", &cacheMb, 128...4096)
        num("speed", &speed, 0.5...2); num("pitch", &pitch, 0.5...2); flag("skipSilence", &skipSilence); whole("fadeSecs", &fadeSecs, 0...12)
        flag("eqOn", &eqOn); num("bass", &bass, 0...1); num("boost", &boost, 0...10)
        if let a = o["eq"] as? [NSNumber], a.count == 5 { eq = a.map { min(max($0.doubleValue, -12), 12) } }
    }

    var json: [String: Any] {
        [
            "theme": theme.rawValue, "skin": skin.rawValue, "black": black, "accent": accent.rawValue, "hue": hue,
            "backdrop": backdrop.rawValue, "glass": glass.rawValue, "type": type.rawValue, "corners": corners.rawValue,
            "density": density.rawValue, "motion": motion, "look": 2,
            "cover": cover.rawValue, "scrub": scrub.rawValue, "seekStep": seekStep, "keepScreenOn": keepScreenOn,
            "volumeBar": volumeBar, "lyricSize": lyricSize.rawValue, "lyricsInLatin": lyricsInLatin,
            "startTab": startTab.rawValue, "showRecent": showRecent,
            "wifiQuality": quality.rawValue, "downloadQuality": downloadQuality.rawValue, "downloadOnWifi": downloadOnWifi,
            "autoplay": autoplay, "pauseOnUnplug": pauseOnUnplug, "keepHistory": keepHistory, "downloadLiked": downloadLiked, "cacheMb": cacheMb,
            "speed": speed, "pitch": pitch, "skipSilence": skipSilence, "fadeSecs": fadeSecs,
            "eqOn": eqOn, "eq": eq, "bass": bass, "boost": boost,
        ]
    }
}

/// The settings, on disk as one JSON value, and the colors that follow from them.
@Observable
final class PrefStore {
    static let shared = PrefStore()

    var now: Prefs {
        didSet {
            guard now != oldValue else { return }
            save()
            relook()
            for f in listeners { f(oldValue, now) }
        }
    }
    private(set) var look: Look
    private var systemDark: Bool
    @ObservationIgnored private var listeners: [(Prefs, Prefs) -> Void] = []
    @ObservationIgnored private var watch: NSKeyValueObservation?
    private static let key = "prefs"

    private init() {
        let text = UserDefaults.standard.string(forKey: Self.key)
        var p = text.flatMap { try? JSONSerialization.jsonObject(with: Data($0.utf8)) as? [String: Any] }.map { Prefs($0) } ?? Prefs()
        // The one setting that existed before this store.
        if text == nil { p.lyricsInLatin = UserDefaults.standard.bool(forKey: "lyricsInLatin") }
        let dark = Self.isDark(NSApplication.shared.effectiveAppearance)
        now = p
        systemDark = dark
        look = Look.of(p, systemDark: dark)
        watch = NSApplication.shared.observe(\.effectiveAppearance) { [weak self] _, _ in
            DispatchQueue.main.async { MainActor.assumeIsolated { self?.systemChanged() } }
        }
    }

    /// Hear about changes outside of a view.
    func onChange(_ f: @escaping (_ old: Prefs, _ new: Prefs) -> Void) { listeners.append(f) }

    private static func isDark(_ a: NSAppearance) -> Bool { a.bestMatch(from: [.aqua, .darkAqua]) == .darkAqua }

    private func systemChanged() {
        let d = Self.isDark(NSApplication.shared.effectiveAppearance)
        guard d != systemDark else { return }
        systemDark = d
        relook()
    }

    private func relook() {
        let l = Look.of(now, systemDark: systemDark)
        if l != look { look = l }
    }

    private func save() {
        guard let d = try? JSONSerialization.data(withJSONObject: now.json, options: .sortedKeys) else { return }
        UserDefaults.standard.set(String(decoding: d, as: UTF8.self), forKey: Self.key)
    }
}

/// The settings right now. Reading this in a view's body keeps the view up to date.
var prefs: Prefs { PrefStore.shared.now }
