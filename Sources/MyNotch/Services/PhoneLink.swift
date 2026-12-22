import AppKit
import CryptoKit
import SwiftUI
import SystemConfiguration

/// The Android companion app: phone notifications and calls in the notch.
///
/// The phone always dials the Mac (POST /l on PhoneDrop's server). Bodies both ways are JSON sealed
/// with AES-256-GCM under a key only the two of them know (see PhoneSeal), so nobody else on the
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
            case .auto: "Important ones"
            case .alert: "All of them"
            case .quiet: "None, just list"
            case .off: "Blocked"
            }
        }
        /// As an answer to "Which Reddit notifications pop up?"
        func answer(_ app: String) -> String {
            switch self {
            case .auto: "Important ones: messages, missed calls, reminders"
            case .alert: "All of them"
            case .quiet: "None, just list them here"
            case .off: "Block \(app): nothing leaves the phone"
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
    private(set) var pairings = 0                  // goes up each time a phone finishes pairing
    private(set) var replies: [String: ReplyState] = [:]      // by note id
    private(set) var ringingPhone = false          // "Ring my phone" is on
    private(set) var apps: [String: String] = PhoneLink.stored("phoneApps", [:])     // package → name, everything seen so far
    private(set) var rules: [String: Rule] = PhoneLink.stored("phoneRules", [:])

    var alertsOn = UserDefaults.standard.object(forKey: "phoneAlerts") as? Bool ?? true { didSet { UserDefaults.standard.set(alertsOn, forKey: "phoneAlerts"); settingsChanged() } }
    var showText = UserDefaults.standard.object(forKey: "phoneShowText") as? Bool ?? true { didSet { UserDefaults.standard.set(showText, forKey: "phoneShowText"); settingsChanged() } }
    /// No message alerts until then. Calls still come through.
    private(set) var pausedUntil = UserDefaults.standard.object(forKey: "phonePause") as? Date
    var paused: Bool { pausedUntil.map { $0 > Date() } ?? false }

    struct Contact: Identifiable, Equatable { var name: String; var number: String; var label: String; var id: String { name + number } }
    private(set) var contacts: (query: String, list: [Contact]) = ("", [])
    private(set) var canText = false               // SMS allowed in the phone app
    private(set) var canSearch = false             // contacts allowed there
    struct Outgoing: Equatable { enum State: Equatable { case sending, confirm, sent, failed(String) }; var id: String; var name: String; var state: State }
    private(set) var texting: Outgoing?

    var isPaired: Bool { deviceName != nil }

    enum ReplyState: Equatable { case sending, sent, failed(String) }      // failed keeps the text so it isn't lost

    /// Commands stay here until the phone says it has them, so a dropped connection can't lose one.
    /// `q` only ever rises; the phone skips numbers it has already done.
    private struct Command { var q: Int; var body: [String: Any]; var expires: Date; var replyTo: String? }

    @ObservationIgnored private var seal: PhoneSeal?                               // the paired phone's key
    /// A phone that just proved it saw the code. It becomes the phone once it speaks with its new key.
    @ObservationIgnored private var newcomer: (seal: PhoneSeal, dev: String, name: String)?
    private(set) var code: Data?                                                   // the secret in the QR on screen: works once
    @ObservationIgnored private var codeUntil = Date.distantPast
    /// The never-changing key from before 1.4. Good for one thing: agreeing on a proper one.
    @ObservationIgnored private var oldKey = UserDefaults.standard.string(forKey: "phonePairKey").flatMap { Data(base64Encoded: $0) }
    @ObservationIgnored private let launched = Date()
    @ObservationIgnored private var seen: [String: Date] = [:]                     // request ids, against replays
    @ObservationIgnored private var parked: (id: String, reply: (Data?) -> Void, work: DispatchWorkItem, at: Date)?
    @ObservationIgnored private var commands: [Command] = []
    @ObservationIgnored private var nextQ = Int(Date().timeIntervalSince1970 * 1000)
    @ObservationIgnored private var sentReplies: [Int: (note: String, text: String)] = [:]
    @ObservationIgnored private var owner = UserDefaults.standard.string(forKey: "phoneDevice")     // the one phone we listen to
    @ObservationIgnored private var lastCallAt = 0.0                               // phone clock, ms
    @ObservationIgnored private var askedIcons = Set<String>()
    @ObservationIgnored private var ringTimer: Timer?
    @ObservationIgnored private var rung: String?                                  // the call that has already started ringing
    @ObservationIgnored private var pausedMusic = false
    @ObservationIgnored private var saidLow = false
    @ObservationIgnored private var saidFull = false
    @ObservationIgnored private var settingsWork: DispatchWorkItem?
    @ObservationIgnored private var findWork: DispatchWorkItem?
    @ObservationIgnored private let files = DispatchQueue(label: "mynotch.phoneicons", qos: .utility)
    @ObservationIgnored private var synced = false                                 // have we had a full snapshot since launch?
    @ObservationIgnored private var icons: [String: NSImage] = [:]
    @ObservationIgnored private var watchdog: Timer?

    private static let iconDir: URL = {
        let u = Paths.appSupport.appendingPathComponent("PhoneIcons", isDirectory: true)
        try? FileManager.default.createDirectory(at: u, withIntermediateDirectories: true)
        return u
    }()

    private init() {
        seal = UserDefaults.standard.string(forKey: "phoneKey").flatMap { Data(base64Encoded: $0) }.map(PhoneSeal.init)
    }

    private static func stored<T: Decodable>(_ key: String, _ fallback: T) -> T {
        UserDefaults.standard.data(forKey: key).flatMap { try? JSONDecoder().decode(T.self, from: $0) } ?? fallback
    }
    private func store<T: Encodable>(_ v: T, _ key: String) { UserDefaults.standard.set(try? JSONEncoder().encode(v), forKey: key) }

    // MARK: Pairing

    /// QR content. Everything secret sits after the `#`, which browsers never send to the server.
    var pairURL: URL? {
        let drop = PhoneDrop.shared
        guard drop.running, drop.linkReady, let code else { return nil }
        let k = code.base64EncodedString().replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        return URL(string: "\(PhoneDrop.linkBase)/p/\(drop.linkID)#\(drop.browser ? drop.token : "-").\(k)")
    }

    /// Call while the code is on screen. It keeps working for 20 minutes after: installing the app comes in between.
    func showCode() {
        if code == nil || codeUntil < Date() { code = PhoneSeal.random(32) }
        codeUntil = Date().addingTimeInterval(20 * 60)
    }

    /// Forgets the phone and every secret, so nothing it saved can connect again.
    func unpair() {
        seal = nil; newcomer = nil; code = nil; oldKey = nil
        PhoneDrop.shared.changeToken()
        deviceName = nil; battery = nil; lastContact = nil; connected = false; synced = false; owner = nil
        notes = []; commands = []; replies = [:]; sentReplies = [:]; lastCallAt = 0; askedIcons = []; apps = [:]; rules = [:]
        setCall(nil); stopFinding(); canText = false; canSearch = false; texting = nil; contacts = ("", [])
        for k in ["phoneName", "phoneDevice", "phoneApps", "phoneRules", "phoneKey", "phonePairKey"] { UserDefaults.standard.removeObject(forKey: k) }
        release([])
    }

    /// A phone scanned the code. Answers with our half of the new key; nothing changes until the phone uses it.
    private func meet(_ msg: [String: Any], _ secret: PhoneSeal, _ id: String) -> Data? {
        guard let dev = msg["dev"] as? String, let pub = (msg["pub"] as? String).flatMap({ Data(base64Encoded: $0) }),
              let key = PhoneSeal.agree(with: pub, secret: secret.root) else { return nil }
        newcomer = (PhoneSeal(root: key.root), dev, String((msg["device"] as? String ?? "Android phone").prefix(60)))
        return secret.seal(["n": id, "t": Self.clock, "mac": Self.macName, "pub": key.pub.base64EncodedString()])
    }

    private func welcome(_ n: (seal: PhoneSeal, dev: String, name: String)) {
        let same = owner == n.dev
        seal = n.seal; newcomer = nil; code = nil; oldKey = nil; owner = n.dev; deviceName = n.name
        let d = UserDefaults.standard
        d.set(n.seal.root.base64EncodedString(), forKey: "phoneKey"); d.set(n.dev, forKey: "phoneDevice"); d.set(n.name, forKey: "phoneName")
        d.removeObject(forKey: "phonePairKey")
        pairings += 1
        guard !same else { return }
        // Nothing meant for the last phone may reach this one.
        commands = []; replies = [:]; sentReplies = [:]; lastCallAt = 0; synced = false
        release([])
        PeekCenter.shared.post(Peek(symbol: "iphone", tint: .white, title: "\(n.name) is connected to this Mac", subtitle: "Not yours? Phone tab, ⋯, Forget this phone.", tool: .phone,
                                    duration: 6, lead: "Phone", short: "Connected", tag: "phone-paired"))
    }

    // MARK: Wire

    static let maxBody = 4_000_000
    private static var macName: String { SCDynamicStoreCopyComputerName(nil, nil) as String? ?? "Mac" }
    private static var clock: Double { (Date().timeIntervalSince1970 * 1000).rounded() }

    struct Opened { var msg: [String: Any]; var id: String; var seal: PhoneSeal; var ms: Double }
    enum Verdict { case fine(Opened), late(Opened), stranger }

    /// Who sent this, and is it new? Also the front door for file transfers.
    func open(_ body: Data) -> Verdict {
        let now = Date()
        var from: PhoneSeal?, msg: [String: Any]?, joining = false
        if let s = seal, let m = s.open(body), m["dev"] as? String == owner { from = s; msg = m }
        else if let n = newcomer, let m = n.seal.open(body), m["dev"] as? String == n.dev { from = n.seal; msg = m; joining = true }
        else if let c = code, codeUntil > now, case let s = PhoneSeal(root: c), let m = s.open(body), m["kind"] as? String == "pair" { from = s; msg = m }
        else if let k = oldKey, case let s = PhoneSeal(root: k), let m = s.open(body), m["kind"] as? String == "pair", owner == nil || m["dev"] as? String == owner { from = s; msg = m }
        guard let from, let msg, let id = msg["n"] as? String, id.count >= 16, id.count <= 64, let ms = (msg["t"] as? NSNumber)?.doubleValue else { return .stranger }
        let o = Opened(msg: msg, id: id, seal: from, ms: ms)
        // Too old, from before we were launched (a recording?), or the phone's clock is off. It gets our time and tries again.
        guard abs(ms / 1000 - now.timeIntervalSince1970) < 300, ms / 1000 > launched.timeIntervalSince1970 - 2 else { return .late(o) }
        seen = seen.filter { now.timeIntervalSince($0.value) < 700 }
        guard seen[id] == nil else { return .stranger }
        seen[id] = now
        if joining, let n = newcomer { welcome(n) }
        return .fine(o)
    }

    /// `reply(nil)` means "not our phone" (HTTP 403).
    func handle(_ body: Data, reply: @escaping (Data?) -> Void) {
        let o: Opened
        switch open(body) {
        case .stranger: return reply(nil)
        case .late(let l): return reply(l.seal.seal(["n": l.id, "t": Self.clock, "late": true]))
        case .fine(let f): o = f
        }
        let msg = o.msg, id = o.id, ms = o.ms, now = Date()
        if msg["kind"] as? String == "pair" { return reply(meet(msg, o.seal, id)) }
        acknowledge(msg["ack"] as? Int)

        let previousContact = lastContact
        lastContact = now
        if let b = msg["bat"] as? Int { battery = min(100, max(0, b)) }
        charging = msg["chg"] as? Bool ?? false
        checkBattery()
        if !connected { withAnimation { connected = true } }
        startWatchdog()
        saveIcons(msg["icons"] as? [String: String] ?? [:])

        switch msg["kind"] as? String {
        case "hello":
            let name = String((msg["device"] as? String ?? "Android phone").prefix(60))
            if name != deviceName { deviceName = name; UserDefaults.standard.set(name, forKey: "phoneName") }
            let known = Set(notes.map(\.id))
            let list = (msg["notes"] as? [[String: Any]] ?? []).prefix(100).compactMap(parse).sorted { $0.time > $1.time }
            withAnimation(.easeInOut(duration: 0.2)) { notes = list }
            if ms >= lastCallAt { apply(call: msg["call"] as? [String: Any]) }      // else a newer event already told us
            synced = true
            let caps = msg["caps"] as? [String: Bool] ?? [:]
            canText = caps["sms"] ?? false; canSearch = caps["contacts"] ?? false
            askedIcons = []             // an answer may have got lost
            askForIcons(list.map(\.pkg))
            PhoneDrop.shared.resend()
            // Anything that arrived while the phone couldn't reach us still deserves its alert.
            if let last = previousContact {
                for n in list.filter({ !known.contains($0.id) && $0.time > last && now.timeIntervalSince($0.time) < 600 }).prefix(3).reversed() { announce(n) }
            }
            reply(answer(id, [["c": "off", "pkgs": rules.filter { $0.value == .off }.map(\.key)], settings]))
        case "poll":
            release([])
            let work = DispatchWorkItem { [weak self] in self?.release([]) }
            parked = (id, reply, work, now)
            if !synced { return release([["c": "hello"]]) }
            flush()
            if parked != nil { DispatchQueue.main.asyncAfter(deadline: .now() + 25, execute: work) }
        case "event":
            for e in (msg["events"] as? [[String: Any]] ?? []).prefix(200) {
                if e["e"] as? String == "call" { if ms < lastCallAt { continue }; lastCallAt = ms }
                apply(event: e)
            }
            reply(answer(id, []))
        default:
            reply(answer(id, []))
        }
    }

    private func answer(_ id: String, _ cmds: [[String: Any]]) -> Data? {
        // Echoing the request id proves this answer is fresh, not a recording. Our clock corrects the phone's.
        seal?.seal(["n": id, "t": Self.clock, "mac": Self.macName, "cmds": cmds])
    }

    private func release(_ cmds: [[String: Any]]) {
        guard let p = parked else { return }
        parked = nil
        p.work.cancel()
        p.reply(answer(p.id, cmds))
    }

    /// Commands expire: nobody wants a call answered a minute after they clicked.
    @discardableResult
    func send(_ c: [String: Any], ttl: TimeInterval = 300, replyTo: String? = nil) -> Int {
        let q = max(nextQ, Int(Date().timeIntervalSince1970 * 1000))
        nextQ = q + 1
        var body = c
        body["q"] = q
        commands.append(Command(q: q, body: body, expires: Date().addingTimeInterval(ttl), replyTo: replyTo))
        flush()
        return q
    }

    private func flush() {
        let now = Date()
        for c in commands where c.expires < now { if let r = c.replyTo { fail(reply: c.q, on: r) } }
        commands.removeAll { $0.expires < now }
        // Parked before the Mac slept: that connection died long ago, even if writing to it seems to work.
        if let p = parked, now.timeIntervalSince(p.at) > 30 { p.work.cancel(); parked = nil }
        guard parked != nil, !commands.isEmpty else { return }
        release(commands.map(\.body))
    }

    /// The phone repeats the last command number it took with every message.
    private func acknowledge(_ ack: Int?) {
        guard let ack, ack >= 0, ack < 1 << 53 else { return }
        nextQ = max(nextQ, ack + 1)                                        // our clock went back
        for c in commands where c.q <= ack { if let r = c.replyTo, replies[r] == .sending { replies[r] = .sent } }
        // The phone says "fail" right away if at all, so older ones are done with.
        if sentReplies.count > 50 { for q in sentReplies.keys.sorted().dropLast(50) { sentReplies[q] = nil } }
        commands.removeAll { $0.q <= ack }
    }

    private func fail(reply q: Int, on note: String) {
        guard let r = sentReplies.removeValue(forKey: q) else { return }
        replies[note] = .failed(r.text)
    }

    private func startWatchdog() {
        guard watchdog == nil else { return }
        watchdog = Timer.scheduledTimer(withTimeInterval: 5, repeats: true) { [weak self] t in
            guard let self else { return t.invalidate() }
            let quiet = Date().timeIntervalSince(self.lastContact ?? .distantPast)
            if self.connected, quiet > 45 { withAnimation { self.connected = false } }
            self.flush()                         // lets expired commands say so
            if let c = self.call, c.state == .ringing, -c.since.timeIntervalSinceNow > 90 { self.setCall(nil) }     // no phone rings that long
            if quiet > 90 {                      // phone gone: a call we can't see the end of must not hang around
                if self.call != nil { self.setCall(nil) }
                guard self.commands.isEmpty else { return }          // someone is still waiting to hear "not sent"
                t.invalidate(); self.watchdog = nil
            }
        }
    }

    // MARK: Events from the phone

    private func parse(_ o: [String: Any]) -> Note? {
        guard let key = o["key"] as? String, let pkg = o["pkg"] as? String, rules[pkg] != .off else { return nil }
        let app = String((o["app"] as? String ?? pkg).prefix(80))
        if apps[pkg] != app, apps.count < 500 || apps[pkg] != nil { apps[pkg] = app; store(apps, "phoneApps"); settingsChanged() }
        let actions = (o["actions"] as? [[String: Any]] ?? []).prefix(8).compactMap { a -> Note.Action? in
            guard let i = a["i"] as? Int, let t = a["title"] as? String else { return nil }
            return .init(index: i, title: t, isReply: a["reply"] as? Bool ?? false)
        }
        let title = String((o["title"] as? String ?? "").prefix(300)).trimmingCharacters(in: .whitespacesAndNewlines)
        let time = min(Self.clock, max(0, (o["time"] as? NSNumber)?.doubleValue ?? 0))
        return Note(id: key, pkg: pkg, app: app, title: title.isEmpty ? app : title,
                    text: String((o["text"] as? String ?? "").prefix(3000)).trimmingCharacters(in: .whitespacesAndNewlines),
                    time: Date(timeIntervalSince1970: time / 1000),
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
            if icon(n.pkg) == nil { askForIcons([n.pkg]) }
            announce(n)
        case "got":
            PhoneDrop.shared.delivered(e["id"] as? String ?? "", ok: e["ok"] as? Bool ?? false, why: e["why"] as? String)
        case "fail":
            if let q = (e["q"] as? NSNumber)?.intValue, let r = sentReplies[q] { fail(reply: q, on: r.note) }
        case "ringstop":
            stopFinding()
        case "set":
            change(e)
        case "contacts":
            contacts = (e["query"] as? String ?? "", (e["list"] as? [[String: Any]] ?? []).prefix(20).compactMap {
                guard let n = $0["number"] as? String, !n.isEmpty else { return nil }
                return Contact(name: $0["name"] as? String ?? n, number: n, label: $0["label"] as? String ?? "")
            })
        case "sms" where e["ask"] as? Bool == true:
            confirm(e["id"] as? String ?? "")
        case "sms":
            texted(e["id"] as? String ?? "", e["ok"] as? Bool ?? false ? .sent : .failed(e["why"] as? String ?? "Your phone couldn't send it"))
        case "findmac":
            guard e["on"] as? Bool ?? true else { return Ringer.shared.found() }
            Ringer.shared.find()
            PeekCenter.shared.post(Peek(symbol: "laptopcomputer.and.iphone", tint: .accentColor, title: "Your phone is looking for this Mac", subtitle: "Move the mouse to stop the sound",
                                        tool: .phone, duration: 30, lead: "Phone", short: "Found it?", tag: "find-mac"))
        case "gone":
            guard let key = e["key"] as? String else { return }
            withAnimation(.easeInOut(duration: 0.2)) { notes.removeAll { $0.id == key } }
            if replies[key] == .sent { replies[key] = nil }
            PeekCenter.shared.withdraw(tag: key)       // read on the phone: no point alerting any more
        case "call":
            apply(call: e)
        default: break
        }
    }

    private func announce(_ n: Note) {
        let rule = rules[n.pkg] ?? .auto
        guard alertsOn, !paused, rule == .alert || (rule == .auto && n.important) else { return }
        PeekCenter.shared.post(Peek(symbol: "bell.fill", image: icon(n.pkg), tint: .white, title: n.title,
                                    subtitle: showText && !n.text.isEmpty ? n.text.replacingOccurrences(of: "\n", with: " ") : n.app,
                                    tool: .phone, duration: 6, sound: NSSound.Name("Pop"), lead: n.title,
                                    short: showText && !n.text.isEmpty ? n.text.replacingOccurrences(of: "\n", with: " ") : "New", tag: n.id))
    }

    private func apply(call o: [String: Any]?) {
        guard AppSettings.shared.phoneCalls, let o, let id = o["id"] as? String, let state = o["state"] as? String, state != "ended" else { return setCall(nil) }
        let name = (o["name"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? "Unknown caller"
        let s: Call.State = state == "active" ? .active : .ringing
        let isNew = call?.id != id
        let since = !isNew && call?.state == s ? call!.since : Date()
        setCall(Call(id: id, name: name, app: o["app"] as? String ?? "Phone", state: s, since: since))
    }

    /// Your ringtone, until it's answered, declined or you open the notch. Only this Mac rings; the call's sound stays on the phone.
    private func ring() {
        guard let c = call, c.state == .ringing, c.pending == nil else {
            if ringTimer != nil { ringTimer?.invalidate(); ringTimer = nil; Ringer.shared.stop() }
            if call == nil, pausedMusic {
                pausedMusic = false
                if !NowPlayingService.shared.isPlaying { NowPlayingService.shared.togglePlayPause() }
            }
            return
        }
        guard rung != c.id else { return }              // the name arriving late must not start it over
        rung = c.id
        let s = AppSettings.shared
        if s.callPauseMusic, NowPlayingService.shared.isPlaying { NowPlayingService.shared.togglePlayPause(); pausedMusic = true }
        guard s.playSounds, s.callSound else { return }
        Ringer.shared.ring()
        let wasOpen = NotchManager.shared?.activeVM?.isOpen == true
        ringTimer?.invalidate()
        ringTimer = Timer.scheduledTimer(withTimeInterval: 0.3, repeats: true) { [weak self] t in
            guard !wasOpen, NotchManager.shared?.activeVM?.isOpen == true else { return }
            t.invalidate(); self?.ringTimer = nil; Ringer.shared.stop()
        }
    }

    private func setCall(_ c: Call?) {
        guard c != call else { return }
        withAnimation(.spring(response: 0.42, dampingFraction: 0.8)) { call = c }
        ring()
        // The notch just changed size under a pointer that may not move: decide again who gets its clicks.
        DispatchQueue.main.async { NotchManager.shared?.controllers.values.forEach { $0.vm.callChanged() } }
    }

    // MARK: What you can do from the notch

    func answer() { if call?.state == .ringing { act("answer", "Answering…") } }
    /// Declines, then the phone texts whoever was calling.
    func decline(saying text: String) {
        guard let c = call, c.state == .ringing, c.pending == nil else { return }
        let id = newText(to: c.name)
        act("decline", "Declining…", ["text": text, "sms": id])
    }
    func declineOrHangUp() { act(call?.state == .active ? "hangup" : "decline", call?.state == .active ? "Ending…" : "Declining…") }

    private func act(_ cmd: String, _ label: String, _ extra: [String: Any] = [:]) {
        guard var c = call, c.pending == nil else { return }
        send(extra.merging(["c": cmd, "id": c.id]) { $1 }, ttl: 15)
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
        guard !t.isEmpty else { return }
        guard let a = n.actions.first(where: \.isReply) else { replies[n.id] = .failed(t); return }
        replies[n.id] = .sending
        let q = send(["c": "reply", "key": n.id, "i": a.index, "text": String(t.prefix(4000))], replyTo: n.id)
        sentReplies[q] = (n.id, t)
    }

    // MARK: Ring my phone, clipboard

    func toggleFinding() {
        if ringingPhone { send(["c": "ringstop"], ttl: 60); return stopFinding() }
        send(["c": "ring"], ttl: 20)
        ringingPhone = true
        let w = DispatchWorkItem { [weak self] in self?.stopFinding() }
        findWork = w
        DispatchQueue.main.asyncAfter(deadline: .now() + 50, execute: w)      // the phone gives up after 45 s
    }

    private func stopFinding() { findWork?.cancel(); findWork = nil; ringingPhone = false }

    // MARK: Text messages

    func findContacts(_ q: String) {
        commands.removeAll { $0.body["c"] as? String == "contacts" }      // only the latest letters matter
        send(["c": "contacts", "query": String(q.prefix(60))], ttl: 8)
    }

    func text(_ body: String, to c: Contact) {
        let id = newText(to: c.name)
        send(["c": "sms", "id": id, "to": c.number, "text": String(body.prefix(1500))], ttl: 20)
    }

    private func newText(to name: String) -> String {
        let id = UUID().uuidString
        texting = Outgoing(id: id, name: name, state: .sending)
        giveUp(on: id, .sending, after: 40)
        return id
    }

    /// Never resend by ourselves: a text that did go out would arrive twice.
    private func giveUp(on id: String, _ state: Outgoing.State, after s: Double) {
        DispatchQueue.main.asyncAfter(deadline: .now() + s) { [weak self] in
            if self?.texting?.id == id, self?.texting?.state == state { self?.texted(id, .failed("No answer from your phone. Check there before sending again.")) }
        }
    }

    /// Not a contact: the phone wants a tap first, so that nobody at this Mac can text banks in your name.
    private func confirm(_ id: String) {
        guard var t = texting, t.id == id, t.state == .sending else { return }
        t.state = .confirm
        texting = t
        giveUp(on: id, .confirm, after: 160)
        PeekCenter.shared.post(Peek(symbol: "hand.point.up.left.fill", tint: .orange, title: "Confirm the text on your phone", subtitle: "\(t.name) isn't in your contacts", tool: .phone, duration: 8, lead: "Text",
                                    short: "Confirm on phone", tag: "phone-sms"))
    }

    private func texted(_ id: String, _ s: Outgoing.State) {
        guard var t = texting, t.id == id else { return }
        t.state = s
        texting = t
        if case .failed(let why) = s {
            PeekCenter.shared.post(Peek(symbol: "exclamationmark.triangle.fill", tint: .orange, title: "Text to \(t.name) not sent", subtitle: why, tool: .phone, duration: 5, lead: "Text", short: "Not sent", tag: "phone-sms"))
        } else {
            PeekCenter.shared.post(Peek(symbol: "bubble.right.fill", tint: .accentColor, title: "Text sent to \(t.name)", subtitle: nil, tool: .phone, duration: 2.5, lead: "Text sent", short: Fmt.middle(t.name), tag: "phone-sms"))
        }
    }
    func clearText() { texting = nil }

    // MARK: Settings, shared with the phone app

    func pause(until d: Date?) {
        pausedUntil = d
        UserDefaults.standard.set(d, forKey: "phonePause")
        settingsChanged()
    }

    /// What the app's Controls page shows. This Mac owns it; the phone asks for changes with "set" events.
    private var settings: [String: Any] {
        let s = AppSettings.shared
        return ["c": "set", "alerts": alertsOn, "text": showText, "calls": s.phoneCalls, "sound": s.callSound, "tone": s.callTone, "tones": Ringer.names,
                "song": Ringer.shared.songName ?? "", "vol": Int((s.callVolume * 100).rounded()), "music": s.callPauseMusic, "battery": s.phoneBattery,
                "clip": s.phoneAutoClip, "pause": paused ? pausedUntil!.timeIntervalSince1970 * 1000 : 0, "rules": rules.mapValues(\.rawValue), "apps": apps]
    }

    func settingsChanged() {
        guard connected else { return }                 // the next hello carries them
        settingsWork?.cancel()
        let w = DispatchWorkItem { [weak self] in
            guard let self else { return }
            self.commands.removeAll { $0.body["c"] as? String == "set" }
            self.send(self.settings, ttl: 60)
        }
        settingsWork = w
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.25, execute: w)
    }

    private func change(_ e: [String: Any]) {
        let s = AppSettings.shared, on = e["v"] as? Bool
        switch e["k"] as? String {
        case "alerts": if let on { alertsOn = on }
        case "text": if let on { showText = on }
        case "calls": if let on { s.phoneCalls = on }
        case "sound": if let on { s.callSound = on }
        case "music": if let on { s.callPauseMusic = on }
        case "battery": if let on { s.phoneBattery = on }
        case "clip": if let on { s.phoneAutoClip = on }
        case "vol": if let v = (e["v"] as? NSNumber)?.doubleValue { s.callVolume = min(1, max(0, v / 100)) }
        case "tone": if let t = e["v"] as? String, Ringer.exists(t) { s.callTone = t; if s.playSounds { Ringer.shared.preview() } }
        case "pause": if let m = (e["v"] as? NSNumber)?.doubleValue { pause(until: m > 0 ? Date().addingTimeInterval(min(m, 10_080) * 60) : nil) }
        case "rule": if let p = e["pkg"] as? String, let r = (e["v"] as? String).flatMap(Rule.init) { setRule(r, for: p) }
        default: break
        }
        settingsChanged()       // also when refused, so the phone shows what is true
    }

    func macFound() { send(["c": "findmacstop"], ttl: 30) }

    private func checkBattery() {
        guard let b = battery else { return }
        if charging || b > 25 { saidLow = false }
        if !charging || b < 95 { saidFull = false }
        guard AppSettings.shared.phoneBattery else { return }
        if !charging, b <= 20, !saidLow {
            saidLow = true
            PeekCenter.shared.post(Peek(symbol: "battery.25percent", tint: .orange, title: "Your phone is at \(b)%", subtitle: "Time to charge it", tool: .phone, duration: 5, lead: "Phone", short: "\(b)% left", tag: "phone-battery"))
        } else if charging, b >= 100, !saidFull {
            saidFull = true
            PeekCenter.shared.post(Peek(symbol: "battery.100percent.bolt", tint: .callGreen, title: "Your phone is fully charged", subtitle: nil, tool: .phone, duration: 4, lead: "Phone", short: "Charged", tag: "phone-battery"))
        }
    }

    /// "Copy on the Mac, paste on the phone".
    func mirrorClipboard(_ t: String) {
        guard !t.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, t.utf8.count <= Self.maxClip, connected else { return }
        commands.removeAll { $0.body["auto"] as? Bool == true }
        send(["c": "clip", "text": t, "auto": true], ttl: 60)
    }

    static let maxClip = 200_000      // Android refuses clipboards much larger than this

    /// Puts text on the phone's clipboard. False if it has to go another way.
    func copyToPhone(_ text: String) -> Bool {
        guard connected, text.utf8.count <= Self.maxClip else { return false }
        send(["c": "clip", "text": text], ttl: 60)
        return true
    }

    func rule(_ pkg: String) -> Rule { rules[pkg] ?? .auto }

    func setRule(_ r: Rule, for pkg: String) {
        let wasOff = rules[pkg] == .off
        rules[pkg] = r == .auto ? nil : r
        store(rules, "phoneRules")
        settingsChanged()
        if r == .off { withAnimation { notes.removeAll { $0.pkg == pkg } } }
        if r == .off || wasOff {        // enforced on the phone, so a silenced app's text never leaves it
            send(["c": "off", "pkgs": rules.filter { $0.value == .off }.map(\.key)])
            if wasOff { send(["c": "hello"]) }
        }
    }

    // MARK: App icons (asked for once per app, kept on disk)

    private func askForIcons(_ pkgs: [String]) {
        let missing = Set(pkgs).filter { !askedIcons.contains($0) && icon($0) == nil }
        guard !missing.isEmpty else { return }
        askedIcons.formUnion(missing)
        send(["c": "icons", "pkgs": Array(missing)])
    }

    private static func iconFile(_ pkg: String) -> URL? {
        guard !pkg.isEmpty, pkg.count < 200, !pkg.hasPrefix("."),
              pkg.unicodeScalars.allSatisfy({ $0.isASCII && (CharacterSet.alphanumerics.contains($0) || $0 == "." || $0 == "_") }) else { return nil }
        return iconDir.appendingPathComponent(pkg + ".png")
    }

    private func saveIcons(_ list: [String: String]) {
        for (pkg, b64) in list {
            guard icons[pkg] == nil, let f = Self.iconFile(pkg), let d = Data(base64Encoded: b64), d.count < 200_000, let img = NSImage(data: d) else { continue }
            files.async { try? d.write(to: f, options: .atomic) }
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
