import AudioToolbox
import AVFoundation
import Foundation
import os

/// How the sound is shaped. The player's own volume, speed and fades are not part of this.
nonisolated struct SoundShape: Equatable, Sendable {
    var eqOn = false
    var gains = [Double](repeating: 0, count: 5)
    var bass = 0.0
    var boost = 0.0
    var pitch = 1.0
    var listenForSilence = false

    init() {}
    init(_ p: Prefs) {
        eqOn = p.eqOn
        gains = p.eq
        bass = p.bass
        boost = p.boost
        pitch = p.pitch
        listenForSilence = p.skipSilence
    }

    var usesEq: Bool { eqOn && (gains.contains { abs($0) > 0.05 } || bass > 0.01 || boost > 0.1) }
    /// Nothing to do: the song goes straight to the speakers, untouched.
    var isPlain: Bool { !usesEq && abs(pitch - 1) < 0.005 && !listenForSilence }
}

/// The shape every song follows, readable from the audio threads without waiting.
nonisolated final class SoundBoard: Sendable {
    static let shared = SoundBoard()
    private let state = OSAllocatedUnfairLock(initialState: (shape: SoundShape(), version: 0))
    private let quiet = OSAllocatedUnfairLock(initialState: 0.0)

    func set(_ s: SoundShape) { state.withLock { if $0.shape != s { $0 = (s, $0.version + 1) } } }
    /// Nil when nothing changed since `version`, or when the lock is busy (then next time will do).
    func newer(than version: Int) -> (SoundShape, Int)? {
        state.withLockIfAvailable { $0.version == version ? nil : ($0.shape, $0.version) } ?? nil
    }

    /// Seconds of silence up to now in the song being played.
    var quietFor: Double {
        get { quiet.withLock { $0 } }
        set { quiet.withLockIfAvailable { $0 = newValue } }
    }
}

/// One second-order filter, run on each channel with its own memory.
nonisolated struct Biquad {
    var b0 = 1.0, b1 = 0.0, b2 = 0.0, a1 = 0.0, a2 = 0.0

    enum Kind { case low, peak, high }

    /// The usual cookbook formulas for shelves and peaks.
    init(_ kind: Kind, hz: Double, gain: Double, q: Double, rate: Double) {
        guard hz < rate * 0.48, abs(gain) > 0.01 else { return }
        let a = pow(10, gain / 40), w = 2 * Double.pi * hz / rate
        let c = cos(w), alpha = sin(w) / (2 * q), s = 2 * a.squareRoot() * alpha
        let n: (Double, Double, Double, Double, Double, Double)
        switch kind {
        case .peak: n = (1 + alpha * a, -2 * c, 1 - alpha * a, 1 + alpha / a, -2 * c, 1 - alpha / a)
        case .low: n = (a * ((a + 1) - (a - 1) * c + s), 2 * a * ((a - 1) - (a + 1) * c), a * ((a + 1) - (a - 1) * c - s),
                        (a + 1) + (a - 1) * c + s, -2 * ((a - 1) + (a + 1) * c), (a + 1) + (a - 1) * c - s)
        case .high: n = (a * ((a + 1) + (a - 1) * c + s), -2 * a * ((a - 1) + (a + 1) * c), a * ((a + 1) + (a - 1) * c - s),
                         (a + 1) - (a - 1) * c + s, 2 * ((a - 1) - (a + 1) * c), (a + 1) - (a - 1) * c - s)
        }
        (b0, b1, b2, a1, a2) = (n.0 / n.3, n.1 / n.3, n.2 / n.3, n.4 / n.3, n.5 / n.3)
    }

    /// How much it changes a tone, in dB.
    func gain(at hz: Double, rate: Double) -> Double {
        let w = 2 * Double.pi * hz / rate
        func mag(_ x: Double, _ y: Double, _ z: Double) -> Double {
            let re = x + y * cos(w) + z * cos(2 * w), im = y * sin(w) + z * sin(2 * w)
            return re * re + im * im
        }
        return 10 * log10(mag(b0, b1, b2) / mag(1, a1, a2))
    }

    static func chain(_ s: SoundShape, rate: Double) -> [Biquad] {
        guard s.usesEq else { return [] }
        var f = eqFrequencies.indices.map { i in
            Biquad(i == 0 ? .low : i == 4 ? .high : .peak, hz: i == 0 ? 90 : i == 4 ? 10000 : eqFrequencies[i],
                   gain: s.gains[i], q: i == 0 || i == 4 ? 0.7 : 0.8, rate: rate)
        }
        if s.bass > 0.01 { f.append(Biquad(.low, hz: 105, gain: s.bass * 9, q: 0.8, rate: rate)) }
        return f
    }
}

/// Shapes the samples of one song in place. Lives on the audio thread; nothing here waits.
nonisolated final class SoundShaper {
    private let rate: Double
    private let channels: Int
    private var version = -1
    private var shape = SoundShape()
    private var filters: [Biquad] = []
    /// Two memories for each filter of each channel.
    private var memory: [Double]
    private var gain = 1.0
    private var hold = 1.0
    private let release: Double
    private var pitch: PitchShifter?
    private var quiet = 0.0
    private static let most = 8

    init(format: AudioStreamBasicDescription, frames: Int) {
        rate = format.mSampleRate
        channels = Int(format.mChannelsPerFrame)
        memory = [Double](repeating: 0, count: Self.most * 2 * max(1, channels))
        release = exp(-1 / (0.12 * format.mSampleRate))
        pitch = PitchShifter(format: format, frames: frames)
    }

    private func follow(_ board: SoundBoard) {
        guard let (s, v) = board.newer(than: version) else { return }
        version = v
        shape = s
        filters = Biquad.chain(s, rate: rate)
        gain = s.usesEq ? pow(10, s.boost / 20) : 1
        pitch?.cents = Float(1200 * log2(s.pitch))
    }

    func run(_ buffers: UnsafeMutableAudioBufferListPointer, frames: Int, board: SoundBoard) {
        follow(board)
        guard frames > 0 else { return }
        if shape.listenForSilence {
            var peak: Float = 0
            for b in buffers { if let p = b.mData?.assumingMemoryBound(to: Float.self) { for i in 0..<(Int(b.mDataByteSize) / 4) { peak = max(peak, abs(p[i])) } } }
            quiet = peak < 0.004 ? quiet + Double(frames) / rate : 0
            board.quietFor = quiet
        }
        if abs(shape.pitch - 1) >= 0.005 { pitch?.run(buffers, frames: frames) }
        guard !filters.isEmpty else { return }
        // Channels may come apart or woven together.
        let woven = buffers.count == 1 && channels > 1
        memory.withUnsafeMutableBufferPointer { mem in
            for ch in 0..<channels {
                guard let base = buffers[woven ? 0 : min(ch, buffers.count - 1)].mData?.assumingMemoryBound(to: Float.self) else { continue }
                if !woven && ch >= buffers.count { break }
                let step = woven ? channels : 1, start = woven ? ch : 0
                for (k, f) in filters.prefix(Self.most).enumerated() {
                    let m = (ch * Self.most + k) * 2
                    var z1 = mem[m], z2 = mem[m + 1]
                    var i = start
                    for _ in 0..<frames {
                        let x = Double(base[i]), y = f.b0 * x + z1
                        z1 = f.b1 * x - f.a1 * y + z2
                        z2 = f.b2 * x - f.a2 * y
                        base[i] = Float(y)
                        i += step
                    }
                    mem[m] = z1.isFinite ? z1 : 0
                    mem[m + 1] = z2.isFinite ? z2 : 0
                }
            }
        }
        // Louder, but never past full scale: peaks are held back instead of clipped.
        for i in 0..<frames {
            var peak = 0.0
            for b in 0..<buffers.count {
                guard let p = buffers[b].mData?.assumingMemoryBound(to: Float.self) else { continue }
                if woven { for c in 0..<channels { peak = max(peak, abs(Double(p[i * channels + c]))) } } else { peak = max(peak, abs(Double(p[i]))) }
            }
            peak *= gain
            let want = peak > 0.97 ? 0.97 / peak : 1
            hold = want < hold ? want : want + (hold - want) * release
            let g = Float(gain * hold)
            for b in 0..<buffers.count {
                guard let p = buffers[b].mData?.assumingMemoryBound(to: Float.self) else { continue }
                if woven { for c in 0..<channels { p[i * channels + c] *= g } } else { p[i] *= g }
            }
        }
    }
}

/// Moves the pitch and leaves the speed, with Apple's own time and pitch unit.
nonisolated final class PitchShifter {
    private var unit: AudioUnit?
    private let bytes: Int
    private let lists: Int
    private let room: Int
    /// What came in and hasn't been asked for yet, one store per buffer. A short silence in
    /// front covers the unit's look-ahead.
    private let store: UnsafeMutablePointer<UnsafeMutableRawPointer>
    private var filled: Int
    private var clock = 0.0

    var cents: Float = 0 {
        didSet { if let unit, cents != oldValue { AudioUnitSetParameter(unit, kNewTimePitchParam_Pitch, kAudioUnitScope_Global, 0, cents, 0) } }
    }

    init?(format: AudioStreamBasicDescription, frames: Int) {
        bytes = Int(format.mBytesPerFrame)
        lists = format.mFormatFlags & kAudioFormatFlagIsNonInterleaved != 0 ? Int(format.mChannelsPerFrame) : 1
        let lead = 4096
        room = frames * 4 + lead * 2
        filled = lead
        store = .allocate(capacity: max(1, lists))
        for i in 0..<max(1, lists) {
            store[i] = .allocate(byteCount: room * bytes, alignment: 16)
            store[i].initializeMemory(as: UInt8.self, repeating: 0, count: room * bytes)
        }
        var d = AudioComponentDescription(componentType: kAudioUnitType_FormatConverter, componentSubType: kAudioUnitSubType_NewTimePitch,
                                          componentManufacturer: kAudioUnitManufacturer_Apple, componentFlags: 0, componentFlagsMask: 0)
        guard let c = AudioComponentFindNext(nil, &d), AudioComponentInstanceNew(c, &unit) == noErr, let unit else { return nil }
        var f = format
        var most = UInt32(frames)
        let size = UInt32(MemoryLayout<AudioStreamBasicDescription>.size)
        var pull = AURenderCallbackStruct(inputProc: { me, _, _, _, n, data in
            guard let data else { return noErr }
            Unmanaged<PitchShifter>.fromOpaque(me).takeUnretainedValue().give(UnsafeMutableAudioBufferListPointer(data), Int(n))
            return noErr
        }, inputProcRefCon: Unmanaged.passUnretained(self).toOpaque())
        guard AudioUnitSetProperty(unit, kAudioUnitProperty_StreamFormat, kAudioUnitScope_Input, 0, &f, size) == noErr,
              AudioUnitSetProperty(unit, kAudioUnitProperty_StreamFormat, kAudioUnitScope_Output, 0, &f, size) == noErr,
              AudioUnitSetProperty(unit, kAudioUnitProperty_MaximumFramesPerSlice, kAudioUnitScope_Global, 0, &most, 4) == noErr,
              AudioUnitSetProperty(unit, kAudioUnitProperty_SetRenderCallback, kAudioUnitScope_Input, 0, &pull, UInt32(MemoryLayout<AURenderCallbackStruct>.size)) == noErr,
              AudioUnitInitialize(unit) == noErr
        else { return nil }
    }

    deinit {
        if let unit { AudioUnitUninitialize(unit); AudioComponentInstanceDispose(unit) }
        for i in 0..<max(1, lists) { store[i].deallocate() }
        store.deallocate()
    }

    private func give(_ out: UnsafeMutableAudioBufferListPointer, _ n: Int) {
        let have = min(n, filled)
        for i in 0..<min(out.count, lists) {
            guard let to = out[i].mData else { continue }
            memcpy(to, store[i], have * bytes)
            if have < n { memset(to + have * bytes, 0, (n - have) * bytes) }
            memmove(store[i], store[i] + have * bytes, (filled - have) * bytes)
        }
        filled -= have
    }

    func run(_ buffers: UnsafeMutableAudioBufferListPointer, frames: Int) {
        guard let unit, buffers.count == lists, filled + frames <= room else { return }
        for i in 0..<lists { if let p = buffers[i].mData { memcpy(store[i] + filled * bytes, p, frames * bytes) } }
        filled += frames
        var flags = AudioUnitRenderActionFlags()
        var time = AudioTimeStamp()
        time.mSampleTime = clock
        time.mFlags = .sampleTimeValid
        clock += Double(frames)
        AudioUnitRender(unit, &flags, &time, 0, UInt32(frames), buffers.unsafeMutablePointer)
    }
}

/// Hooks a shaper into what AVPlayer plays.
nonisolated enum SoundTap {
    private final class Seat {
        var shaper: SoundShaper?
    }

    static func mix(for track: AVAssetTrack) -> AVAudioMix? {
        var calls = MTAudioProcessingTapCallbacks(
            version: kMTAudioProcessingTapCallbacksVersion_0,
            clientInfo: Unmanaged.passRetained(Seat()).toOpaque(),
            init: { _, info, storage in storage.pointee = info },
            finalize: { tap in Unmanaged<Seat>.fromOpaque(MTAudioProcessingTapGetStorage(tap)).release() },
            prepare: { tap, frames, format in
                let f = format.pointee
                // Anything but plain floating point is left alone.
                guard f.mFormatID == kAudioFormatLinearPCM, f.mFormatFlags & kAudioFormatFlagIsFloat != 0, f.mBitsPerChannel == 32 else { return }
                Unmanaged<Seat>.fromOpaque(MTAudioProcessingTapGetStorage(tap)).takeUnretainedValue().shaper = SoundShaper(format: f, frames: Int(frames))
            },
            unprepare: { tap in Unmanaged<Seat>.fromOpaque(MTAudioProcessingTapGetStorage(tap)).takeUnretainedValue().shaper = nil },
            process: { tap, frames, _, buffers, got, flags in
                guard MTAudioProcessingTapGetSourceAudio(tap, frames, buffers, flags, nil, got) == noErr else { return }
                Unmanaged<Seat>.fromOpaque(MTAudioProcessingTapGetStorage(tap)).takeUnretainedValue()
                    .shaper?.run(UnsafeMutableAudioBufferListPointer(buffers), frames: Int(got.pointee), board: .shared)
            })
        var tap: MTAudioProcessingTap?
        guard MTAudioProcessingTapCreate(kCFAllocatorDefault, &calls, kMTAudioProcessingTapCreationFlag_PreEffects, &tap) == noErr, let tap else { return nil }
        let p = AVMutableAudioMixInputParameters(track: track)
        p.audioTapProcessor = tap
        let m = AVMutableAudioMix()
        m.inputParameters = [p]
        return m
    }
}
