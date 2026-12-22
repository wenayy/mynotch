import AVFoundation
import AppKit

/// The sound a phone call makes on this Mac, and the one that helps you find it.
/// Ringtones are the ones macOS ships with. "Your song" is a copy, so moving the original doesn't break it.
@Observable
final class Ringer {
    static let shared = Ringer()
    static let song = "song"                       // the tone id for your own file

    private(set) var previewing = false
    private(set) var finding = false
    private(set) var songName: String?
    @ObservationIgnored var gain: Float = 1        // 0 = run silently (used when testing)

    @ObservationIgnored private var player: AVAudioPlayer?
    @ObservationIgnored private var previewEnd: DispatchWorkItem?
    @ObservationIgnored private var findTimer: Timer?
    @ObservationIgnored private var before: (volume: Float, muted: Bool)?
    @ObservationIgnored private let folder = Paths.dir("Ringtone")

    static let tones: [String: URL] = {
        func list(_ dir: String, _ ext: String) -> [String: URL] {
            let files = (try? FileManager.default.contentsOfDirectory(at: URL(fileURLWithPath: dir), includingPropertiesForKeys: nil)) ?? []
            return Dictionary(files.filter { $0.pathExtension == ext }.map { ($0.deletingPathExtension().lastPathComponent.replacingOccurrences(of: "-EncoreInfinitum", with: ""), $0) },
                              uniquingKeysWith: { a, _ in a })
        }
        let ringtones = list("/System/Library/PrivateFrameworks/ToneLibrary.framework/Versions/A/Resources/Ringtones", "m4r")
        return ringtones.isEmpty ? list("/System/Library/Sounds", "aiff") : ringtones
    }()
    static let names = tones.keys.sorted { $0.localizedStandardCompare($1) == .orderedAscending }

    private init() { songName = songFile?.deletingPathExtension().lastPathComponent }

    private var songFile: URL? {
        (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil, options: .skipsHiddenFiles))?.first
    }

    static func exists(_ tone: String) -> Bool { tones[tone] != nil || (tone == song && shared.songName != nil) }

    /// False if macOS can't play it.
    func useSong(_ url: URL) -> Bool {
        guard (try? AVAudioPlayer(contentsOf: url)) != nil else { return false }
        let staged = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        guard (try? FileManager.default.copyItem(at: url, to: staged)) != nil else { return false }
        if let old = songFile { try? FileManager.default.removeItem(at: old) }
        guard (try? FileManager.default.moveItem(at: staged, to: folder.appendingPathComponent(url.lastPathComponent))) != nil else { return false }
        songName = url.deletingPathExtension().lastPathComponent
        return true
    }

    // MARK: Playing

    private func play(_ url: URL?, volume: Float) {
        player?.stop()
        guard let url, let p = try? AVAudioPlayer(contentsOf: url) else { player = nil; return }
        p.numberOfLoops = -1
        p.volume = 0
        p.play()
        p.setVolume(volume * gain, fadeDuration: 0.8)       // never a sudden blast
        player = p
    }

    private var chosen: URL? {
        let t = AppSettings.shared.callTone
        return (t == Self.song ? songFile : Self.tones[t]) ?? Self.tones["Opening"] ?? Self.tones.values.first
    }

    func ring() { endPreview(); play(chosen, volume: Float(AppSettings.shared.callVolume)) }

    func stop() { player?.stop(); player = nil }

    func preview() {
        guard !finding, PhoneLink.shared.call == nil else { return }
        ring()
        previewing = true
        let w = DispatchWorkItem { [weak self] in self?.stopPreview() }
        previewEnd = w
        DispatchQueue.main.asyncAfter(deadline: .now() + 6, execute: w)
    }

    func stopPreview() { guard previewing else { return }; endPreview(); stop() }
    private func endPreview() { previewEnd?.cancel(); previewEnd = nil; previewing = false }

    // MARK: Find my Mac

    /// Loud for 30 seconds, whatever the volume was, until someone touches the mouse. Then the volume goes back.
    func find() {
        guard !finding else { return }
        finding = true
        endPreview()
        let hud = HUDService.shared
        if gain > 0 {
            before = (hud.volume, hud.muted)
            hud.setVolume(max(0.75, hud.volume))
        }
        play(Self.tones["Radar"] ?? chosen, volume: 1)
        let mouse = NSEvent.mouseLocation, end = Date().addingTimeInterval(30)
        findTimer = Timer.scheduledTimer(withTimeInterval: 0.3, repeats: true) { [weak self] _ in
            let now = NSEvent.mouseLocation
            if hypot(now.x - mouse.x, now.y - mouse.y) > 4 || Date() > end { self?.found() }
        }
    }

    func found() {
        guard finding else { return }
        finding = false
        findTimer?.invalidate(); findTimer = nil
        stop()
        if let b = before { HUDService.shared.setVolume(b.volume); HUDService.shared.setMuted(b.muted); before = nil }
        PeekCenter.shared.withdraw(tag: "find-mac")
        PhoneLink.shared.macFound()
    }
}
