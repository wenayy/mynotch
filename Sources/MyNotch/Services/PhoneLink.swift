import AppKit
import CryptoKit
import SwiftUI
import SystemConfiguration

/// The Android companion app: phone notifications and calls in the notch.
///
/// The phone always dials the Mac (POST /l on PhoneDrop's server). Bodies both ways are JSON sealed
/// with AES-256-GCM under a key that only ever travels in the pairing QR code, so nobody else on the
/// Wi-Fi can read notifications or answer calls. One `poll` request is always parked here; the Mac
/// answers it when it has a command (answer, reply, dismiss…). Everything below runs on the main thread.
@Observable
final class PhoneLink {
    static let shared = PhoneLink()

    struct Note: Identifiable, Equatable {
        struct Action: Equatable { var index: Int; var title: String; var isReply: Bool }
        let id: String            // Android's notification key
        var pkg: String
        var app: String
        var title: String
        var text: String
        var time: Date
        var important: Bool       // the phone's guess: a message, missed call, reminder…
        var actions: [Action]
    }

    struct Call: Equatable {
        enum State { case ringing, active }
        var id: String
        var name: String
        var app: String
        var state: State
        var since: Date
        var pending: String? = nil      // "Answering…" until the phone confirms
    }

    /// What one app's notifications may do.
    enum Rule: String, Codable, CaseIterable, Identifiable {
        case auto, alert, quiet, off
        var id: String { rawValue }
        var title: String {
            switch self {
            case .auto: "Automatic"
            case .alert: "Always alert"
            case .quiet: "List only"
            case .off: "Never send"
            }
        }
    }

    private(set) var notes: [Note] = []
    private(set) var call: Call?
    private(set) var deviceName: String? = UserDefaults.standard.string(forKey: "phoneName")
    private(set) var battery: Int?
    private(set) var charging = false
    private(set) var connected = false
    private(set) var lastContact: Date?
    private(set) var apps: [String: String] = PhoneLink.stored("phoneApps", [:])     // package → name, everything seen so far
    private(set) var rules: [String: Rule] = PhoneLink.stored("phoneRules", [:])

    var alertsOn = UserDefaults.standard.object(forKey: "phoneAlerts") as? Bool ?? true { didSet { UserDefaults.standard.set(alertsOn, forKey: "phoneAlerts") } }
    var showText = UserDefaults.standard.object(forKey: "phoneShowText") as? Bool ?? true { didSet { UserDefaults.standard.set(showText, forKey: "phoneShowText") } }

    var isPaired: Bool { deviceName != nil }

    @ObservationIgnored private var keyData: Data
    @ObservationIgnored private var seen: [String: Date] = [:]                     // request ids, against replays
    @ObservationIgnored private var parked: (id: String, reply: (Data?) -> Void, work: DispatchWorkItem)?
    @ObservationIgnored private var commands: [(body: [String: Any], expires: Date)] = []
    @ObservationIgnored private var synced = false                                 // have we had a full snapshot since launch?
    @ObservationIgnored private var icons: [String: NSImage] = [:]
    @ObservationIgnored private var watchdog: Timer?

    private static let iconDir: URL = {
        let u = Paths.appSupport.appendingPathComponent("PhoneIcons", isDirectory: true)
        try? FileManager.default.createDirectory(at: u, withIntermediateDirectories: true)
        return u
    }()

    private init() {
        if let s = UserDefaults.standard.string(forKey: "phonePairKey"), let k = Data(base64Encoded: s), k.count == 32 { keyData = k }
        else { keyData = Self.newKey() }
    }

    private static func newKey() -> Data {
        let k = SymmetricKey(size: .bits256).withUnsafeBytes { Data($0) }
        UserDefaults.standard.set(k.base64EncodedString(), forKey: "phonePairKey")
        return k
    }

    private static func stored<T: Decodable>(_ key: String, _ fallback: T) -> T {
        UserDefaults.standard.data(forKey: key).flatMap { try? JSONDecoder().decode(T.self, from: $0) } ?? fallback
    }
    private func store<T: Encodable>(_ v: T, _ key: String) { UserDefaults.standard.set(try? JSONEncoder().encode(v), forKey: key) }

    // MARK: Pairing

    /// QR content. Token and key sit after the `#`, which browsers never send to the server.
    var pairURL: URL? {
        let drop = PhoneDrop.shared
        guard drop.running, drop.linkReady else { return nil }
        let k = keyData.base64EncodedString().replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        return URL(string: "\(PhoneDrop.linkBase)/p/\(drop.linkID)#\(drop.token).\(k)")
    }

    /// Forgets the phone and changes the key, so the old pairing can never connect again.
    func unpair() {
        keyData = Self.newKey()
        deviceName = nil; battery = nil; lastContact = nil; connected = false; synced = false
        notes = []; call = nil; commands = []
        UserDefaults.standard.removeObject(forKey: "phoneName")
        release([])
    }

    // MARK: Wire

    static let maxBody = 4_000_000

    /// `reply(nil)` means "not our phone" (HTTP 403).
    func handle(_ body: Data, reply: @escaping (Data?) -> Void) {
        guard let box = try? AES.GCM.SealedBox(combined: body),
              let plain = try? AES.GCM.open(box, using: SymmetricKey(data: keyData)),
              let msg = (try? JSONSerialization.jsonObject(with: plain)) as? [String: Any],
              let id = msg["n"] as? String, id.count >= 16,
              let ms = (msg["t"] as? NSNumber)?.doubleValue else { return reply(nil) }
        let now = Date()
        seen = seen.filter { now.timeIntervalSince($0.value) < 700 }
        guard abs(ms / 1000 - now.timeIntervalSince1970) < 300, seen[id] == nil else { return reply(nil) }
        seen[id] = now

        let previousContact = lastContact
        lastContact = now
        if let b = msg["bat"] as? Int { battery = min(100, max(0, b)) }
        charging = msg["chg"] as? Bool ?? false
        if !connected { withAnimation { connected = true } }
        startWatchdog()
        saveIcons(msg["icons"] as? [String: String] ?? [:])

        switch msg["kind"] as? String {
        case "hello":
            let name = String((msg["device"] as? String ?? "Android phone").prefix(60))
            if name != deviceName { deviceName = name; UserDefaults.standard.set(name, forKey: "phoneName") }
            let known = Set(notes.map(\.id))
            let list = (msg["notes"] as? [[String: Any]] ?? []).compactMap(parse).sorted { $0.time > $1.time }
            withAnimation(.easeInOut(duration: 0.2)) { notes = list }
            apply(call: msg["call"] as? [String: Any])
            synced = true
            // Anything that arrived while the phone couldn't reach us still deserves its alert.
            if let last = previousContact {
                for n in list.filter({ !known.contains($0.id) && $0.time > last && now.timeIntervalSince($0.time) < 600 }).prefix(3).reversed() { announce(n) }
            }
            reply(seal(id, [["c": "off", "pkgs": rules.filter { $0.value == .off }.map(\.key)]]))
        case "poll":
            release([])
            let work = DispatchWorkItem { [weak self] in self?.release([]) }
            parked = (id, reply, work)
            if !synced { return release([["c": "hello"]]) }
            flush()
            if parked != nil { DispatchQueue.main.asyncAfter(deadline: .now() + 25, execute: work) }
        case "event":
            for e in msg["events"] as? [[String: Any]] ?? [] { apply(event: e) }
            reply(seal(id, []))
        default:
            reply(seal(id, []))
        }
    }

    private func seal(_ id: String, _ cmds: [[String: Any]]) -> Data? {
        // Echoing the request id proves this answer is fresh, not a recording.
        let o: [String: Any] = ["n": id, "mac": SCDynamicStoreCopyComputerName(nil, nil) as String? ?? "Mac", "cmds": cmds]
        guard let d = try? JSONSerialization.data(withJSONObject: o) else { return nil }
        return try? AES.GCM.seal(d, using: SymmetricKey(data: keyData)).combined
    }

    private func release(_ cmds: [[String: Any]]) {
        guard let p = parked else { return }
        parked = nil
        p.work.cancel()
        p.reply(seal(p.id, cmds))
    }

    /// Commands expire: nobody wants a call answered a minute after they clicked.
    private func send(_ c: [String: Any], ttl: TimeInterval = 300) {
        commands.append((c, Date().addingTimeInterval(ttl)))
        flush()
    }

    private func flush() {
        commands.removeAll { $0.expires < Date() }
        guard parked != nil, !commands.isEmpty else { return }
        let out = commands.map(\.body)
        commands = []
        release(out)
    }

    private func startWatchdog() {
        guard watchdog == nil else { return }
        watchdog = Timer.scheduledTimer(withTimeInterval: 5, repeats: true) { [weak self] t in
            guard let self else { return t.invalidate() }
            let quiet = Date().timeIntervalSince(self.lastContact ?? .distantPast)
            if self.connected, quiet > 45 { withAnimation { self.connected = false } }
            if quiet > 90 {                      // phone gone: a call we can't see the end of must not hang around
                if self.call != nil { self.setCall(nil) }
                t.invalidate(); self.watchdog = nil
            }
        }
    }

    // MARK: Events from the phone

    private func parse(_ o: [String: Any]) -> Note? {
        guard let key = o["key"] as? String, let pkg = o["pkg"] as? String, rules[pkg] != .off else { return nil }
        let app = o["app"] as? String ?? pkg
        if apps[pkg] != app { apps[pkg] = app; store(apps, "phoneApps") }
        let actions = (o["actions"] as? [[String: Any]] ?? []).compactMap { a -> Note.Action? in
            guard let i = a["i"] as? Int, let t = a["title"] as? String else { return nil }
            return .init(index: i, title: t, isReply: a["reply"] as? Bool ?? false)
        }
        let title = (o["title"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        return Note(id: key, pkg: pkg, app: app, title: title.isEmpty ? app : title,
                    text: (o["text"] as? String ?? "").trimmingCharacters(in: .whitespacesAndNewlines),
                    time: Date(timeIntervalSince1970: ((o["time"] as? NSNumber)?.doubleValue ?? 0) / 1000),
                    important: o["important"] as? Bool ?? false, actions: actions)
    }

    private func apply(event e: [String: Any]) {
        switch e["e"] as? String {
        case "note":
            guard let n = parse(e) else { return }
            withAnimation(.easeInOut(duration: 0.2)) {
                notes.removeAll { $0.id == n.id }
                notes.insert(n, at: 0)
                if notes.count > 100 { notes.removeLast(notes.count - 100) }
            }
            announce(n)
        case "gone":
            guard let key = e["key"] as? String else { return }
            withAnimation(.easeInOut(duration: 0.2)) { notes.removeAll { $0.id == key } }
            PeekCenter.shared.withdraw(tag: key)       // read on the phone: no point alerting any more
        case "call":
            apply(call: e)
        default: break
        }
    }

    private func announce(_ n: Note) {
        let rule = rules[n.pkg] ?? .auto
        guard alertsOn, rule == .alert || (rule == .auto && n.important) else { return }
        PeekCenter.shared.post(Peek(symbol: "bell.fill", image: icon(n.pkg), tint: .white, title: n.title,
                                    subtitle: showText && !n.text.isEmpty ? n.text.replacingOccurrences(of: "\n", with: " ") : n.app,
                                    tool: .phone, duration: 6, sound: NSSound.Name("Pop"), lead: n.title,
                                    short: showText && !n.text.isEmpty ? n.text.replacingOccurrences(of: "\n", with: " ") : "New", tag: n.id))
    }

    private func apply(call o: [String: Any]?) {
        guard let o, let id = o["id"] as? String, let state = o["state"] as? String, state != "ended" else { return setCall(nil) }
        let name = (o["name"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? "Unknown caller"
        let s: Call.State = state == "active" ? .active : .ringing
        let isNew = call?.id != id
        let since = !isNew && call?.state == s ? call!.since : Date()
        setCall(Call(id: id, name: name, app: o["app"] as? String ?? "Phone", state: s, since: since))
        if isNew, s == .ringing, AppSettings.shared.playSounds { NSSound(named: "Submarine")?.play() }
    }

    private func setCall(_ c: Call?) {
        guard c != call else { return }
        withAnimation(.spring(response: 0.42, dampingFraction: 0.8)) { call = c }
    }

    // MARK: What you can do from the notch

    func answer() { act("answer", "Answering…") }
    func declineOrHangUp() { act(call?.state == .active ? "hangup" : "decline", call?.state == .active ? "Ending…" : "Declining…") }

    private func act(_ cmd: String, _ label: String) {
        guard var c = call, c.pending == nil else { return }
        send(["c": cmd, "id": c.id], ttl: 15)
        c.pending = label
        setCall(c)
        let id = c.id
        DispatchQueue.main.asyncAfter(deadline: .now() + 6) { [weak self] in      // phone didn't confirm: give the buttons back
            guard let self, var now = self.call, now.id == id, now.pending == label else { return }
            now.pending = nil
            self.setCall(now)
        }
    }

    func dismiss(_ n: Note) {
        send(["c": "dismiss", "key": n.id])
        withAnimation(.easeInOut(duration: 0.2)) { notes.removeAll { $0.id == n.id } }
    }

    func dismissAll() {
        for n in notes { send(["c": "dismiss", "key": n.id]) }
        withAnimation(.easeInOut(duration: 0.2)) { notes = [] }
    }

    func perform(_ a: Note.Action, on n: Note) { send(["c": "action", "key": n.id, "i": a.index]) }

    func reply(_ text: String, to n: Note) {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !t.isEmpty, let a = n.actions.first(where: \.isReply) else { return }
        send(["c": "reply", "key": n.id, "i": a.index, "text": String(t.prefix(4000))])
    }

    func rule(_ pkg: String) -> Rule { rules[pkg] ?? .auto }

    func setRule(_ r: Rule, for pkg: String) {
        let wasOff = rules[pkg] == .off
        rules[pkg] = r == .auto ? nil : r
        store(rules, "phoneRules")
        if r == .off { withAnimation { notes.removeAll { $0.pkg == pkg } } }
        if r == .off || wasOff {        // enforced on the phone, so a silenced app's text never leaves it
            send(["c": "off", "pkgs": rules.filter { $0.value == .off }.map(\.key)])
            if wasOff { send(["c": "hello"]) }
        }
    }

    // MARK: App icons (sent once per app, kept on disk)

    private static func iconFile(_ pkg: String) -> URL? {
        guard !pkg.isEmpty, pkg.count < 200, !pkg.hasPrefix("."),
              pkg.unicodeScalars.allSatisfy({ $0.isASCII && (CharacterSet.alphanumerics.contains($0) || $0 == "." || $0 == "_") }) else { return nil }
        return iconDir.appendingPathComponent(pkg + ".png")
    }

    private func saveIcons(_ list: [String: String]) {
        for (pkg, b64) in list {
            guard let f = Self.iconFile(pkg), let d = Data(base64Encoded: b64), d.count < 200_000, let img = NSImage(data: d) else { continue }
            try? d.write(to: f, options: .atomic)
            icons[pkg] = img
        }
    }

    func icon(_ pkg: String) -> NSImage? {
        if let i = icons[pkg] { return i }
        guard let f = Self.iconFile(pkg), let i = NSImage(contentsOf: f) else { return nil }
        icons[pkg] = i
        return i
    }
}
