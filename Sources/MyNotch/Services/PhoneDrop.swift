import AppKit
import UniformTypeIdentifiers
import CoreImage.CIFilterBuiltins
import Network
import SystemConfiguration
import CryptoKit

/// Files and text between phone and Mac: a tiny HTTP server on the local network. Files land on the
/// Shelf, text goes straight to the clipboard. The Android app seals everything (POST /l and /x, see
/// PhoneSeal). Browsers can't do that over plain http, so their page (/d/<token>) is off until asked for.
@Observable
final class PhoneDrop {
    static let shared = PhoneDrop()

    private(set) var running = false
    var starting: Bool { listener != nil && !running }
    private(set) var error: String?
    private(set) var port: UInt16 = 0
    private(set) var receiving = 0             // uploads in flight, for the UI
    private(set) var lastSeen: Date?           // last time the phone page talked to us
    /// The page for phones without the app. Whatever goes through it can be read by anyone who knows the Wi-Fi password.
    private(set) var browser = UserDefaults.standard.bool(forKey: "phoneBrowser")

    /// Files the user chose to send to the phone; the phone page lists them for download.
    /// Something waiting on the phone page: a file to download, or text to copy.
    struct Outgoing: Identifiable, Equatable {
        let id: String
        var url: URL? = nil
        var text: String? = nil
        var sending = false                    // the Android app has been told to fetch it
        var name: String { url?.lastPathComponent ?? String((text ?? "").prefix(80)) }
    }
    private(set) var outbox: [Outgoing] = [] { didSet {
        let o = outbox
        lock.withLock { outboxSnapshot = o }
        // Files outlive a restart. Text doesn't: it may be private, and it isn't on the disk yet.
        UserDefaults.standard.set(o.compactMap { f in f.url.map { [f.id, $0.path] } }, forKey: "phoneOutbox")
        for gone in oldValue where !o.contains(where: { $0.id == gone.id }) { thumbs[gone.id] = nil; Self.tidy(gone.url) }
    } }
    @ObservationIgnored private var thumbs: [String: NSImage] = [:]
    @ObservationIgnored private var arrived = 0            // files in the batch that's under way
    @ObservationIgnored private let lock = NSLock()
    @ObservationIgnored private var outboxSnapshot: [Outgoing] = []

    static let maxFileBytes = 2_000_000_000    // 2 GB per file
    static let maxTextBytes = 1_000_000

    @ObservationIgnored private var listener: NWListener?
    @ObservationIgnored private let queue = DispatchQueue(label: "mynotch.phonedrop")
    // These three are touched on `queue` only.
    @ObservationIgnored private var connections: [ObjectIdentifier: Client] = [:]
    @ObservationIgnored fileprivate var known: String?          // address the phone last proved itself from
    @ObservationIgnored fileprivate var held = 0                // bytes of unproven messages being received
    @ObservationIgnored private(set) var token: String       // written on main, under `lock`
    @ObservationIgnored let incoming = Paths.dir("Shelf").appendingPathComponent(".incoming", isDirectory: true)     // half-received files

    /// Permanent phone link (see link/worker.js): the Worker keeps this Mac's current IP + port so a
    /// Home Screen bookmark survives the address changing every time a phone hotspot restarts.
    static let linkBase = "https://mynotch-link.cachetray-vinay.workers.dev"
    @ObservationIgnored private let linkKey: String       // secret that lets only this Mac update its address
    @ObservationIgnored let linkID: String                 // public: first 32 hex of sha256(linkKey)
    private(set) var linkReady = UserDefaults.standard.bool(forKey: "phoneLinkReady")   // address reported at least once
    @ObservationIgnored private var published: (ip: String, port: UInt16, at: Date)?
    @ObservationIgnored private var publishing = false
    @ObservationIgnored private var linkTimer: Timer?
    @ObservationIgnored private var network: NWPathMonitor?

    private init() {
        let d = UserDefaults.standard
        // Before 1.4 the page was always on, so its address has been over the air: start with a new one.
        if d.object(forKey: "phoneBrowser") != nil, let t = d.string(forKey: "phoneDropToken"), t.count >= 20 { token = t } else { token = Self.newToken() }
        if let k = d.string(forKey: "phoneLinkKey"), k.count >= 32 { linkKey = k } else {
            var bytes = [UInt8](repeating: 0, count: 24)
            _ = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
            linkKey = bytes.map { String(format: "%02x", $0) }.joined()
            d.set(linkKey, forKey: "phoneLinkKey")
        }
        linkID = SHA256.hash(data: Data(linkKey.utf8)).prefix(16).map { String(format: "%02x", $0) }.joined()
        // Whatever is in there was cut off by a quit or crash.
        try? FileManager.default.removeItem(at: incoming)
        try? FileManager.default.createDirectory(at: incoming, withIntermediateDirectories: true)
        let waiting = (d.array(forKey: "phoneOutbox") as? [[String]] ?? []).filter { $0.count == 2 && FileManager.default.fileExists(atPath: $0[1]) }
        outbox = waiting.map { Outgoing(id: $0[0], url: URL(fileURLWithPath: $0[1])) }
        outboxSnapshot = outbox
        if d.bool(forKey: "phoneDropEnabled") { start() }
    }

    private static func newToken() -> String {
        var bytes = [UInt8](repeating: 0, count: 18)
        _ = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        let t = Data(bytes).base64EncodedString().replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        UserDefaults.standard.set(t, forKey: "phoneDropToken")
        return t
    }

    /// Switching it off also makes every page saved on a phone useless, for good.
    func allowBrowser(_ on: Bool) {
        browser = on
        UserDefaults.standard.set(on, forKey: "phoneBrowser")
        if !on { changeToken() }
    }

    /// Locks out every saved page.
    func changeToken() {
        let t = Self.newToken()
        lock.withLock { token = t }
        clearOutbox()
    }

    // MARK: Lifecycle

    /// Fixed port first so a saved phone bookmark keeps working; later ones only if it's taken.
    private static let ports: [UInt16] = [51515, 51516, 51517, 51518]

    func start() {
        guard listener == nil else { return }
        UserDefaults.standard.set(true, forKey: "phoneDropEnabled")
        error = nil
        listen(at: 0)
    }

    private func listen(at index: Int) {
        guard index < Self.ports.count else {
            error = "Ports 51515–51518 are all busy. Trying again every 30 seconds."
            DispatchQueue.main.asyncAfter(deadline: .now() + 30) { [weak self] in
                guard let self, self.listener == nil, UserDefaults.standard.bool(forKey: "phoneDropEnabled") else { return }
                self.listen(at: 0)
            }
            return
        }
        // No allowLocalEndpointReuse: with SO_REUSEPORT a second process could share the port
        // and silently take half the uploads.
        guard let l = try? NWListener(using: .tcp, on: NWEndpoint.Port(rawValue: Self.ports[index])!) else { return listen(at: index + 1) }
        l.newConnectionHandler = { [weak self] c in self?.accept(c) }
        l.stateUpdateHandler = { [weak self, weak l] state in
            DispatchQueue.main.async {
                guard let self, let l, self.listener === l else { return }
                switch state {
                case .ready:
                    self.port = l.port?.rawValue ?? 0
                    self.error = nil
                    self.running = true
                    self.startLinkTimer()
                case .failed(let err):
                    l.cancel()
                    self.listener = nil
                    self.running = false
                    // Only a taken port moves us on; anything else (sleep, Wi-Fi drop) retries the
                    // same port, or the saved phone link would point at a port we no longer use.
                    if case .posix(.EADDRINUSE) = err { return self.listen(at: index + 1) }
                    DispatchQueue.main.asyncAfter(deadline: .now() + 2) { [weak self] in
                        guard let self, self.listener == nil, UserDefaults.standard.bool(forKey: "phoneDropEnabled") else { return }
                        self.listen(at: index)
                    }
                default: break   // .waiting (no network yet) recovers by itself once Wi-Fi is back
                }
            }
        }
        listener = l
        l.start(queue: queue)
    }

    func stop(keepEnabled: Bool = false) {
        if !keepEnabled { UserDefaults.standard.set(false, forKey: "phoneDropEnabled") }
        listener?.cancel()
        listener = nil
        running = false
        linkTimer?.invalidate(); linkTimer = nil
        network?.cancel(); network = nil
        queue.async { [weak self] in
            self?.connections.values.forEach { $0.close() }
            self?.connections.removeAll()
        }
    }

    // MARK: Address + QR

    /// Direct page on the local network. Raw IP: Android Chrome can't resolve Bonjour `.local` names,
    /// and on an Android hotspot nothing answers them. Dies when the IP changes.
    var lanURL: URL? {
        guard running, port > 0, let ip = Self.lanIPv4() else { return nil }
        return URL(string: "http://\(ip):\(port)/d/\(token)")
    }

    /// The link in the QR code: the permanent one once the Worker knows our address, else the direct one.
    /// The token rides in the #fragment, which browsers never send to the Worker.
    var url: URL? {
        guard let lan = lanURL else { return nil }
        return linkReady ? URL(string: "\(Self.linkBase)/m/\(linkID)#\(token)") : lan
    }

    private func startLinkTimer() {
        linkTimer?.invalidate()
        published = nil
        publishLink()
        // Cheap local check; it only goes online when the address changed or every 30 minutes.
        // …and right after the network changes: a phone that is ringing needs the new address now.
        network?.cancel()
        let m = NWPathMonitor()
        m.pathUpdateHandler = { [weak self] _ in for s in [0.3, 2.0] { DispatchQueue.main.asyncAfter(deadline: .now() + s) { self?.publishLink() } } }
        m.start(queue: queue)
        network = m
        linkTimer = Timer.scheduledTimer(withTimeInterval: 10, repeats: true) { [weak self] _ in self?.publishLink() }
    }

    private func publishLink() {
        guard running, port > 0, !publishing, let ip = Self.lanIPv4() else { return }
        if let p = published, p.ip == ip, p.port == port, Date().timeIntervalSince(p.at) < 30 * 60 { return }
        let port = self.port
        var req = URLRequest(url: URL(string: Self.linkBase + "/set")!, timeoutInterval: 10)
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try? JSONSerialization.data(withJSONObject: ["key": linkKey, "ip": ip, "port": Int(port)])
        publishing = true
        URLSession.shared.dataTask(with: req) { [weak self] _, resp, _ in
            let ok = (resp as? HTTPURLResponse)?.statusCode == 200
            DispatchQueue.main.async {
                guard let self else { return }
                self.publishing = false
                guard ok else { return }   // no internet yet: the timer tries again
                self.published = (ip, port, Date())
                if !self.linkReady { self.linkReady = true; UserDefaults.standard.set(true, forKey: "phoneLinkReady") }
            }
        }.resume()
    }

    static func lanIPv4() -> String? {
        var head: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&head) == 0, let first = head else { return nil }
        defer { freeifaddrs(head) }
        var fallback: String?
        for p in sequence(first: first, next: { $0.pointee.ifa_next }) {
            let ifa = p.pointee
            guard let addr = ifa.ifa_addr, addr.pointee.sa_family == UInt8(AF_INET),
                  ifa.ifa_flags & UInt32(IFF_UP) != 0, ifa.ifa_flags & UInt32(IFF_LOOPBACK) == 0 else { continue }
            var buf = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            guard getnameinfo(addr, socklen_t(addr.pointee.sa_len), &buf, socklen_t(buf.count), nil, 0, NI_NUMERICHOST) == 0 else { continue }
            let ip = String(cString: buf)
            if ip.hasPrefix("169.254.") { continue }
            if String(cString: ifa.ifa_name) == "en0" { return ip }
            fallback = fallback ?? ip
        }
        return fallback
    }

    static func qrImage(for string: String, size: CGFloat) -> NSImage? {
        let f = CIFilter.qrCodeGenerator()
        f.message = Data(string.utf8)
        f.correctionLevel = "M"
        guard let out = f.outputImage else { return nil }
        let scale = max(1, floor(size / out.extent.width))
        let scaled = out.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
        guard let cg = CIContext(options: [.useSoftwareRenderer: false]).createCGImage(scaled, from: scaled.extent) else { return nil }
        return NSImage(cgImage: cg, size: NSSize(width: cg.width, height: cg.height))
    }

    // MARK: Connections (all on `queue`)

    private func accept(_ c: NWConnection) {
        // A hostile device may try to use up every place. The phone's own address always gets in.
        let host = if case .hostPort(let h, _) = c.endpoint { "\(h)" } else { "" }
        guard connections.values.filter({ $0.host == host }).count < 16, connections.count < 64 || host == known else { return c.cancel() }
        let client = Client(connection: c, owner: self, host: host)
        connections[ObjectIdentifier(client)] = client
        client.start(on: queue)
    }

    fileprivate func finished(_ client: Client) {
        connections[ObjectIdentifier(client)] = nil
    }

    fileprivate func uploadBegan() { DispatchQueue.main.async { self.receiving += 1 } }
    fileprivate func uploadEnded() { DispatchQueue.main.async { self.receiving = max(0, self.receiving - 1) } }

    fileprivate func deliver(file: URL) {
        DispatchQueue.main.async { ShelfStore.shared.add(urls: [file], fromPhone: true) }
    }

    // MARK: Mac → phone

    /// Files download on the phone page; texts show there with a Copy button.
    /// With the Android app connected, both go straight there: files to Downloads, text to its clipboard.
    func send(_ urls: [URL], texts: [String] = []) {
        let folders = urls.filter(\.hasDirectoryPath)
        if !folders.isEmpty {          // phones can't take a folder: send it zipped
            let rest = urls.filter { !$0.hasDirectoryPath }
            DispatchQueue.global(qos: .userInitiated).async {
                let zips = folders.compactMap(Self.zipped)
                DispatchQueue.main.async { self.send(rest + zips, texts: texts) }
            }
            return
        }
        let phone = PhoneLink.shared
        let texts = texts.filter { t in
            guard !t.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, phone.copyToPhone(t) else { return true }
            PeekCenter.shared.post(Peek(symbol: "doc.on.clipboard.fill", tint: .accentColor, title: "Copied to your phone", subtitle: String(t.prefix(80)),
                                        tool: .phone, duration: 2.5, lead: "Phone", short: "Copied", tag: "phone-clip"))
            return false
        }
        if urls.isEmpty && texts.isEmpty { return }
        let newID = { String(UUID().uuidString.prefix(12).lowercased()) }
        let tooLong = texts.contains { $0.utf8.count > PhoneDrop.maxTextBytes }
        var fresh = urls.filter { u in u.isFileURL && !outbox.contains { $0.url == u } }.map { Outgoing(id: newID(), url: $0) }
        var seenTexts = Set(outbox.compactMap(\.text))
        for t in texts where !t.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && t.utf8.count <= PhoneDrop.maxTextBytes && seenTexts.insert(t).inserted {
            fresh.append(Outgoing(id: newID(), text: t))
        }
        guard !fresh.isEmpty else {
            if tooLong { PeekCenter.shared.post(Peek(symbol: "exclamationmark.triangle.fill", tint: .orange, title: "Text too long for the phone page",
                                                     subtitle: "1 MB max", tool: .clipboard, duration: 3, short: "Too long")) }
            return
        }
        outbox.append(contentsOf: fresh)
        if !running { start() }
        if phone.connected, fresh.contains(where: { $0.url != nil }) {
            resend()
            return
        }
        if phone.isPaired, fresh.allSatisfy({ $0.url != nil }) {
            PeekCenter.shared.post(Peek(symbol: "clock.fill", tint: .orange, title: "Will send when your phone connects", subtitle: fresh[0].name,
                                        tool: .phone, duration: 3, lead: "Phone", short: "Waiting", tag: "phone-files"))
            return
        }
        PeekCenter.shared.post(Peek(symbol: "arrow.up.forward.app.fill", tint: .accentColor,
                                    title: fresh.count == 1 ? "Ready on your phone" : "\(fresh.count) items ready on your phone",
                                    subtitle: "Open the MyNotch page on your phone", tool: .shelf, duration: 3, short: "On phone"))
    }

    /// Tells the Android app to fetch every file still waiting. Also runs after each reconnect; the app ignores repeats.
    func resend() {
        let waiting = outbox.filter { $0.url != nil }
        guard PhoneLink.shared.connected, !waiting.isEmpty else { return }
        let news = waiting.contains { !$0.sending }
        for i in outbox.indices where outbox[i].url != nil { outbox[i].sending = true }
        for o in waiting {
            let size = (try? o.url!.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0
            PhoneLink.shared.send(["c": "get", "id": o.id, "name": o.name.precomposedStringWithCanonicalMapping, "size": size], ttl: 60)
        }
        guard news else { return }
        for o in waiting where thumbs[o.id] == nil { ShelfStore.picture(of: o.url!) { i in if let i, self.outbox.contains(where: { $0.id == o.id }) { self.thumbs[o.id] = i } } }
        PeekCenter.shared.post(.toPhone(waiting[0].name, count: waiting.count, thumb: nil, arrived: false))
    }

    func delivered(_ id: String, ok: Bool, why: String?) {
        guard let o = outbox.first(where: { $0.id == id }) else { return }
        let thumb = thumbs[id]
        outbox.removeAll { $0.id == id }
        let more = outbox.contains { $0.sending }
        if ok { arrived += 1 }
        if ok, more { return }                 // one alert for the lot
        defer { if !more { arrived = 0 } }
        PeekCenter.shared.post(ok ? .toPhone(o.name, count: arrived, thumb: thumb, arrived: true)
                                  : Peek(symbol: "exclamationmark.triangle.fill", tint: .orange, title: "Couldn't send \(o.name)", subtitle: why ?? "Try again", tool: .phone,
                                         duration: 5, lead: "Phone", short: "Not sent", tag: "phone-files"))
    }

    /// Zips made for sending a folder are ours to throw away.
    private static func tidy(_ u: URL?) {
        guard let dir = u?.deletingLastPathComponent(), dir.lastPathComponent.hasPrefix("mynotch-"),
              dir.deletingLastPathComponent().standardizedFileURL == FileManager.default.temporaryDirectory.standardizedFileURL else { return }
        try? FileManager.default.removeItem(at: dir)
    }

    private static func zipped(_ folder: URL) -> URL? {
        var out: URL?
        NSFileCoordinator().coordinate(readingItemAt: folder, options: .forUploading, error: nil) { tmp in
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent("mynotch-\(UUID().uuidString.prefix(8))", isDirectory: true)
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            let dest = dir.appendingPathComponent(folder.lastPathComponent + ".zip")
            if (try? FileManager.default.copyItem(at: tmp, to: dest)) != nil { out = dest }
        }
        return out
    }

    func unsend(_ id: String) { outbox.removeAll { $0.id == id } }
    func clearOutbox() { outbox.removeAll() }

    fileprivate func outgoing() -> [Outgoing] {
        lock.withLock { outboxSnapshot }.filter { o in o.url.map { FileManager.default.fileExists(atPath: $0.path) } ?? true }
    }

    fileprivate var linkQueue: DispatchQueue { queue }

    fileprivate func seen() { DispatchQueue.main.async { self.lastSeen = Date() } }

    /// App icon as PNG on a black square (home-screen icons can't be transparent), cached per size.
    @ObservationIgnored private var iconCache: [Int: Data] = [:]
    fileprivate func iconPNG(_ px: Int) -> Data? {
        DispatchQueue.main.sync {
            if let d = iconCache[px] { return d }
            guard let rep = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: px, pixelsHigh: px, bitsPerSample: 8,
                                             samplesPerPixel: 4, hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB,
                                             bytesPerRow: 0, bitsPerPixel: 0) else { return nil }
            NSGraphicsContext.saveGraphicsState()
            NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: rep)
            NSColor.black.setFill()
            NSRect(x: 0, y: 0, width: px, height: px).fill()
            let inset = CGFloat(px) * 0.06
            NSApp.applicationIconImage.draw(in: NSRect(x: inset, y: inset, width: CGFloat(px) - 2 * inset, height: CGFloat(px) - 2 * inset))
            NSGraphicsContext.restoreGraphicsState()
            let d = rep.representation(using: .png, properties: [:])
            iconCache[px] = d
            return d
        }
    }

    /// The Shelf, newest first, so the app can fetch from it while you're away from the Mac.
    fileprivate func shelf() -> [[String: Any]] {
        DispatchQueue.main.sync { ShelfStore.shared.items }.reversed().compactMap { i in
            guard let v = try? i.url.resourceValues(forKeys: [.fileSizeKey, .isDirectoryKey]), v.isDirectory != true, let size = v.fileSize else { return nil }
            return ["id": i.id.uuidString, "name": i.name.precomposedStringWithCanonicalMapping, "size": size, "time": i.added.timeIntervalSince1970 * 1000]
        }
    }
    fileprivate func shelfFile(_ id: String) -> URL? {
        guard let u = UUID(uuidString: id) else { return nil }
        return DispatchQueue.main.sync { ShelfStore.shared.items.first { $0.id == u }?.url }
    }

    /// Nil for something a password manager put there.
    fileprivate func macClipboard() -> String? {
        DispatchQueue.main.sync { ClipboardService.isSecret(NSPasteboard.general) ? nil : NSPasteboard.general.string(forType: .string) ?? "" }
    }

    fileprivate func deliver(text: String) {
        DispatchQueue.main.async {
            let pb = NSPasteboard.general
            pb.clearContents()
            pb.setString(text, forType: .string)
            PeekCenter.shared.post(Peek(symbol: "iphone.and.arrow.forward", tint: .accentColor, title: "Text from your phone — ready to paste",
                                        subtitle: String(text.prefix(80)), tool: .clipboard, duration: 3, short: "Text copied"))
        }
    }

    fileprivate func isValid(token t: Substring) -> Bool {
        // Constant-time compare so the token can't be guessed byte by byte.
        let a = Array(t.utf8), b = Array(lock.withLock { token }.utf8)
        guard a.count == b.count else { return false }
        return zip(a, b).reduce(0) { $0 | ($1.0 ^ $1.1) } == 0
    }

    /// Strips paths and characters Finder dislikes; never returns an empty or hidden name.
    static func sanitize(_ raw: String) -> String {
        var name = raw.components(separatedBy: CharacterSet(charactersIn: "/\\:\0\r\n")).last ?? ""
        // Invisible characters can make "gnp.command" read as "dnammoc.png".
        name.unicodeScalars.removeAll { $0.properties.generalCategory == .control || $0.properties.isBidiControl }
        name = name.trimmingCharacters(in: .whitespacesAndNewlines)
        while name.hasPrefix(".") { name.removeFirst() }
        if name.count > 120 {
            let ext = (name as NSString).pathExtension
            name = String(name.prefix(110)) + (ext.isEmpty ? "" : "." + ext.prefix(8))
        }
        return name.isEmpty ? "From phone" : name
    }
}

/// One HTTP/1.1 request per connection (`Connection: close`).
private final class Client {
    let host: String
    private let c: NWConnection
    private weak var owner: PhoneDrop?
    private var header = Data()
    private var remaining = 0
    private var sink: FileHandle?
    private var sinkURL: URL?
    private var finalName = ""
    private var textBody: Data?
    private var isLink = false          // body is a sealed PhoneLink message, not clipboard text
    private var sealed: Sealed?         // body is a sealed transfer
    private var held = 0
    private var timer: DispatchSourceTimer?
    private var done = false
    private var counted = false

    init(connection: NWConnection, owner: PhoneDrop, host: String) { c = connection; self.owner = owner; self.host = host }

    func start(on q: DispatchQueue) {
        c.stateUpdateHandler = { [weak self] s in
            if case .failed = s { self?.close() } else if case .cancelled = s { self?.close() }
        }
        c.start(queue: q)
        let t = DispatchSource.makeTimerSource(queue: q)
        t.setEventHandler { [weak self] in self?.close() }
        timer = t
        allow(10)              // to say what it wants; dribbling bytes doesn't buy more time
        t.resume()
        readHeader()
    }

    private func allow(_ seconds: Double) { timer?.schedule(deadline: .now() + seconds) }
    private func touch() { allow(60) }

    private func readHeader() {
        c.receive(minimumIncompleteLength: 1, maximumLength: 64 * 1024) { [weak self] data, _, eof, err in
            guard let self, !self.done else { return }
            if let data { self.header.append(data) }
            if let r = self.header.range(of: Data("\r\n\r\n".utf8)) {
                let rest = self.header.subdata(in: r.upperBound..<self.header.count)
                self.header = self.header.subdata(in: 0..<r.lowerBound)
                self.route(leftover: rest)
            } else if self.header.count > 16 * 1024 {
                self.respond(431, "Header too large")
            } else if eof || err != nil {
                self.close()
            } else {
                self.readHeader()
            }
        }
    }

    private func route(leftover: Data) {
        guard let owner, let head = String(data: header, encoding: .utf8) else { return respond(400, "Bad request") }
        let lines = head.components(separatedBy: "\r\n")
        let parts = lines[0].split(separator: " ")
        guard parts.count >= 2 else { return respond(400, "Bad request") }
        let method = parts[0], target = parts[1]
        var headers: [String: String] = [:]
        for l in lines.dropFirst() {
            guard let i = l.firstIndex(of: ":") else { continue }
            headers[l[..<i].lowercased()] = l[l.index(after: i)...].trimmingCharacters(in: .whitespaces)
        }
        let pathAndQuery = target.split(separator: "?", maxSplits: 1)
        let path = (pathAndQuery.first ?? "").split(separator: "/")        // "?" alone splits into nothing
        let query = pathAndQuery.count > 1 ? String(pathAndQuery[1]) : ""

        // /l – the Android app. The body authenticates itself (see PhoneLink), so no token here.
        if path.count == 1, path[0] == "l" {
            guard method == "POST", let len = headers["content-length"].flatMap(Int.init), len > 0 else { return respond(400, "Bad request") }
            guard len <= PhoneLink.maxBody else { return respond(413, "Too long") }
            guard hold(len) else { return respond(503, "Busy") }
            isLink = true
            textBody = Data()
            remaining = len
            allow(30)
            return consume(leftover)
        }
        // /x – a file or text from or for the Android app, sealed too.
        if path.count == 1, path[0] == "x" {
            guard method == "POST", let len = headers["content-length"].flatMap(Int.init), len > 4 else { return respond(400, "Bad request") }
            sealed = Sealed()
            remaining = len
            return unseal(leftover)
        }

        // /d/<token>[/file|/text] – the browser page
        guard path.count >= 2, path[0] == "d" else { return respond(404, "Not found") }
        guard owner.browser else { return respond(403, PhonePage.off, type: "text/html; charset=utf-8") }
        guard owner.isValid(token: path[1]) else { return respond(404, "Not found") }
        let action = path.count >= 3 ? path[2] : ""

        touch()
        owner.seen()
        if method == "GET" {
            switch action {
            case "": return respond(200, PhonePage.html, type: "text/html; charset=utf-8")
            case "icon-180.png", "icon-192.png", "icon-512.png":
                let px = Int(action.dropFirst(5).prefix(3)) ?? 192
                guard let d = owner.iconPNG(px) else { return respond(404, "Not found") }
                return respondData(d, type: "image/png")
            case "manifest.json":
                let base = "/d/\(path[1])"
                let m: [String: Any] = ["name": "MyNotch", "short_name": "MyNotch", "start_url": base, "scope": base + "/",
                         "display": "standalone", "background_color": "#000000", "theme_color": "#000000",
                         "icons": [["src": base + "/icon-192.png", "sizes": "192x192", "type": "image/png", "purpose": "any"],
                                   ["src": base + "/icon-512.png", "sizes": "512x512", "type": "image/png", "purpose": "any maskable"]]]
                let d = (try? JSONSerialization.data(withJSONObject: m)).flatMap { String(data: $0, encoding: .utf8) } ?? "{}"
                return respond(200, d, type: "application/manifest+json")
            case "inbox":
                let list = owner.outgoing().map { o -> [String: Any] in
                    guard let url = o.url else { return ["id": o.id, "text": o.text ?? ""] }
                    let size = (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
                    return ["id": o.id, "name": o.name, "size": size]
                }
                let d = (try? JSONSerialization.data(withJSONObject: list)).flatMap { String(data: $0, encoding: .utf8) } ?? "[]"
                return respond(200, d, type: "application/json")
            case "shelf":
                let d = (try? JSONSerialization.data(withJSONObject: owner.shelf())).flatMap { String(data: $0, encoding: .utf8) } ?? "[]"
                return respond(200, d, type: "application/json")
            case "clipboard":
                return respond(200, owner.macClipboard() ?? "")
            case "get":
                guard path.count >= 4, let url = owner.outgoing().first(where: { $0.id == path[3] })?.url ?? owner.shelfFile(String(path[3]))
                else { return respond(404, "Not found") }
                return respondFile(url)
            default: return respond(404, "Not found")
            }
        }
        guard method == "POST" else { return respond(405, "Method not allowed") }
        if headers["transfer-encoding"] != nil { return respond(411, "Length required") }
        guard let len = headers["content-length"].flatMap(Int.init), len >= 0 else { return respond(411, "Length required") }

        switch action {
        case "text":
            guard len <= PhoneDrop.maxTextBytes else { return respond(413, "Text too long") }
            textBody = Data()
            remaining = len
            consume(leftover)
        case "file":
            var name = "From phone"
            for kv in query.split(separator: "&") where kv.hasPrefix("name=") { name = String(kv.dropFirst(5)) }
            name = name.replacingOccurrences(of: "+", with: " ")
            guard receive(name.removingPercentEncoding ?? name, len) else { return }
            remaining = len
            consume(leftover)
        default:
            respond(404, "Not found")
        }
    }

    /// Unproven messages may use 32 MB together, whoever sends them.
    private func hold(_ n: Int) -> Bool {
        guard let owner, owner.held + n <= 32_000_000 || host == owner.known else { return false }
        owner.held += n; held = n
        return true
    }

    /// Opens a place for a file. Says no by itself if it can't.
    private func receive(_ name: String, _ size: Int) -> Bool {
        guard let owner else { return false }
        guard size > 0 else { respond(400, "Empty file"); return false }
        guard size <= PhoneDrop.maxFileBytes else { respond(413, "File too large (2 GB max)"); return false }
        if let free = (try? owner.incoming.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]))?.volumeAvailableCapacityForImportantUsage,
           free > 0, free < Int64(size) + 500_000_000 { respond(507, "Disk full"); return false }
        finalName = PhoneDrop.sanitize(name)
        let url = owner.incoming.appendingPathComponent(UUID().uuidString)
        guard FileManager.default.createFile(atPath: url.path, contents: nil),
              let h = try? FileHandle(forWritingTo: url) else { respond(500, "Can't write file"); return false }
        sink = h; sinkURL = url
        counted = true; owner.uploadBegan()
        return true
    }

    /// Puts what was received where it belongs. False if the disk wouldn't have it.
    private func keep() -> Bool {
        if let sink, let url = sinkURL {
            try? sink.close(); self.sink = nil
            // What macOS does to every download: an app or script in disguise gets checked before it can run.
            var u = url, mark = URLResourceValues()
            mark.quarantineProperties = [kLSQuarantineAgentNameKey as String: "MyNotch", kLSQuarantineTypeKey as String: kLSQuarantineTypeOtherDownload as String]
            try? u.setResourceValues(mark)
            let dest = ShelfStore.shared.uniqueURL(for: finalName)
            guard (try? FileManager.default.moveItem(at: url, to: dest)) != nil else { return false }
            sinkURL = nil
            owner?.deliver(file: dest)
        } else if let textBody { owner?.deliver(text: String(decoding: textBody, as: UTF8.self)) }
        return true
    }

    private func consume(_ data: Data) {
        let chunk = data.prefix(remaining)
        if !chunk.isEmpty {
            if let sink {
                do { try sink.write(contentsOf: chunk) } catch { return fail(507, "Disk full") }
            } else { textBody?.append(chunk) }
            remaining -= chunk.count
        }
        if remaining == 0 { return complete() }
        c.receive(minimumIncompleteLength: 1, maximumLength: 1 << 20) { [weak self] data, _, eof, err in
            guard let self, !self.done else { return }
            if let data, !data.isEmpty { if !self.isLink { self.touch() }; self.consume(data) }
            else if eof || err != nil { self.fail(nil, nil) }   // phone went away mid-upload
            else { self.consume(Data()) }
        }
    }

    private func complete() {
        if isLink, let body = textBody {
            textBody = nil
            let q = owner?.linkQueue
            touch()
            DispatchQueue.main.async {
                PhoneLink.shared.handle(body) { [self] answer in        // a poll is answered up to 25 s later
                    q?.async {
                        if let answer { self.owner?.known = self.host; self.respondData(answer, type: "application/octet-stream") } else { self.respond(403, "Not paired") }
                    }
                }
            }
            return
        }
        if let textBody, String(data: textBody, encoding: .utf8)?.contains(where: { !$0.isWhitespace }) != true { return respond(400, "Empty text") }
        if keep() { respond(200, "ok") } else { fail(500, "Can't write file") }
    }

    // MARK: Sealed transfers
    //
    // Request:  4-byte length, a sealed message {n, t, dev, op, …}, then the content in sealed pieces.
    // Answer:   16 bytes of salt, 4-byte length, a sealed {n, ok, …}, then content the same way.

    private struct Sealed {
        var buf = Data()
        var o: PhoneLink.Opened?
        var pieces: PhoneSeal.Pieces?
        var left = 0                            // content still to come, unsealed size
    }

    private func unseal(_ data: Data) {
        guard var x = sealed, let owner else { return close() }
        guard data.count <= remaining else { return respond(400, "Bad request") }
        remaining -= data.count
        x.buf.append(data)
        if x.o == nil {
            if x.buf.count >= 4 {
                let n = x.buf.prefix(4).reduce(0) { $0 << 8 | Int($1) }
                guard n >= 28, n <= 64 * 1024, n <= x.buf.count - 4 + remaining else { return respond(400, "Bad request") }
                if x.buf.count >= 4 + n {
                    let box = Data(x.buf.dropFirst(4).prefix(n))
                    x.buf = Data(x.buf.dropFirst(4 + n))
                    sealed = x
                    let q = owner.linkQueue
                    DispatchQueue.main.async {
                        let v = PhoneLink.shared.open(box)
                        q.async { [self] in admit(v) }
                    }
                    return
                }
            }
        } else {
            var at = x.buf.startIndex
            while x.left > 0 {
                let n = min(x.left, PhoneSeal.piece)
                guard x.buf.endIndex - at >= n + PhoneSeal.tag else { break }
                guard let plain = try? x.pieces?.open(x.buf[at..<at + n + PhoneSeal.tag]) else { return fail(400, "Damaged") }
                if let sink { do { try sink.write(contentsOf: plain) } catch { return fail(507, "Disk full") } } else { textBody?.append(plain) }
                at += n + PhoneSeal.tag
                x.left -= n
            }
            x.buf = Data(x.buf[at...])
            if x.left == 0 { sealed = x; return finishUnsealing() }
        }
        sealed = x
        guard remaining > 0 else { return fail(400, "Cut short") }
        c.receive(minimumIncompleteLength: 1, maximumLength: 1 << 20) { [weak self] data, _, eof, err in
            guard let self, !self.done else { return }
            if let data, !data.isEmpty { if self.sealed?.o != nil { self.touch() }; self.unseal(data) }
            else if eof || err != nil { self.fail(nil, nil) }
            else { self.unseal(Data()) }
        }
    }

    private func admit(_ v: PhoneLink.Verdict) {
        guard !done, let owner, var x = sealed else { return }
        let o: PhoneLink.Opened
        switch v {
        case .stranger: return respond(403, "Not paired")
        case .late(let l): sealed?.o = l; return answer(["ok": false, "late": true])
        case .fine(let f): o = f
        }
        owner.known = host
        touch()
        x.o = o
        let size = o.msg["size"] as? Int ?? 0
        switch o.msg["op"] as? String {
        case "file":
            guard receive(o.msg["name"] as? String ?? "", size) else { return }
        case "text":
            guard size > 0, size <= PhoneDrop.maxTextBytes else { return respond(413, "Text too long") }
            textBody = Data()
        default:
            sealed = x
            guard remaining == 0, x.buf.isEmpty else { return respond(400, "Bad request") }
            return give(o)
        }
        guard remaining + x.buf.count == size + PhoneSeal.tag * ((size + PhoneSeal.piece - 1) / PhoneSeal.piece) else { return fail(400, "Bad request") }
        x.left = size
        x.pieces = o.seal.incoming(o.id)
        sealed = x
        unseal(Data())
    }

    private func finishUnsealing() {
        if keep() { answer(["ok": true]) } else { fail(500, "Can't write file") }
    }

    private func give(_ o: PhoneLink.Opened) {
        guard let owner else { return }
        switch o.msg["op"] as? String {
        case "may":         // asked before every upload, because an answer halfway through one tends to get lost
            let free = (try? owner.incoming.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]))?.volumeAvailableCapacityForImportantUsage ?? 0
            answer(free > 0 && free < Int64(o.msg["for"] as? Int ?? 0) + 500_000_000 ? ["ok": false, "why": "full"] : ["ok": true])
        case "shelf":
            answer(["ok": true], (try? JSONSerialization.data(withJSONObject: owner.shelf())) ?? Data("[]".utf8))
        case "clipboard":
            if let t = owner.macClipboard() { answer(["ok": true], Data(t.utf8.prefix(8_000_000))) } else { answer(["ok": false, "why": "secret"]) }
        case "get":
            let id = o.msg["id"] as? String ?? ""
            guard let url = owner.outgoing().first(where: { $0.id == id })?.url ?? owner.shelfFile(id), let h = try? FileHandle(forReadingFrom: url),
                  let size = (try? url.resourceValues(forKeys: [.fileSizeKey]))?.fileSize else { return answer(["ok": false, "why": "gone"]) }
            answer(["ok": true], size: size) { n in try h.read(upToCount: n) }
        default: respond(400, "Bad request")
        }
    }

    private func answer(_ head: [String: Any], _ body: Data = Data()) {
        var rest = body
        answer(head, size: body.count) { n in defer { rest = Data(rest.dropFirst(n)) }; return Data(rest.prefix(n)) }
    }

    /// Reads and seals 256 KB at a time, so a big video never sits in memory.
    private func answer(_ head: [String: Any], size: Int, _ read: @escaping (Int) throws -> Data?) {
        guard !done, let o = sealed?.o else { return }
        let salt = PhoneSeal.random(16)
        var pieces = o.seal.outgoing(o.id, salt), left = size
        let h = head.merging(["n": o.id, "t": (Date().timeIntervalSince1970 * 1000).rounded(), "size": size]) { $1 }
        guard let d = try? JSONSerialization.data(withJSONObject: h), let first = try? pieces.seal(d) else { return close() }
        let total = 16 + 4 + first.count + size + PhoneSeal.tag * ((size + PhoneSeal.piece - 1) / PhoneSeal.piece)
        let http = "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: \(total)\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        func pump() {
            guard !done, left > 0 else { return close() }
            let n = min(left, PhoneSeal.piece)
            // Shorter than it was when we started: the phone sees that it's incomplete.
            guard let chunk = try? read(n), chunk.count == n, let box = try? pieces.seal(chunk) else { return close() }
            left -= n
            c.send(content: box, completion: .contentProcessed { [self] err in if err != nil { close() } else { touch(); pump() } })
        }
        c.send(content: Data(http.utf8) + salt + PhoneSeal.length(first.count) + first, completion: .contentProcessed { [self] err in if err != nil { close() } else { pump() } })
    }

    /// Drops a half-written file so a cancelled upload never leaves junk on the Shelf folder.
    private func fail(_ code: Int?, _ msg: String?) {
        try? sink?.close(); sink = nil
        if let u = sinkURL { try? FileManager.default.removeItem(at: u); sinkURL = nil }
        if let code, let msg { respond(code, msg) } else { close() }
    }

    /// Streams a file in 1 MB chunks so a big video never sits in memory.
    private func respondFile(_ url: URL) {
        guard let h = try? FileHandle(forReadingFrom: url),
              let size = (try? url.resourceValues(forKeys: [.fileSizeKey]))?.fileSize else { return respond(404, "Not found") }
        let name = url.lastPathComponent
        let ascii = name.unicodeScalars.map { $0.isASCII && $0 != "\"" && $0.value >= 32 ? String($0) : "_" }.joined()
        let utf = name.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ascii
        let type = (UTType(filenameExtension: url.pathExtension)?.preferredMIMEType) ?? "application/octet-stream"
        let head = "HTTP/1.1 200 OK\r\nContent-Type: \(type)\r\nContent-Length: \(size)\r\n"
            + "Content-Disposition: attachment; filename=\"\(ascii)\"; filename*=UTF-8''\(utf)\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        // Idle timer (touched per chunk) or a failed send ends the stream via close().
        func pump() {
            guard !done, let chunk = try? h.read(upToCount: 1 << 20), !chunk.isEmpty else {
                try? h.close(); close(); return
            }
            c.send(content: chunk, completion: .contentProcessed { [self] err in
                if err != nil { try? h.close(); close() } else { touch(); pump() }
            })
        }
        c.send(content: Data(head.utf8), completion: .contentProcessed { [self] err in
            if err != nil { try? h.close(); close() } else { pump() }
        })
    }

    private func respondData(_ b: Data, type: String) {
        guard !done else { return }
        let head = "HTTP/1.1 200 OK\r\nContent-Type: \(type)\r\nContent-Length: \(b.count)\r\nCache-Control: max-age=86400\r\nConnection: close\r\n\r\n"
        c.send(content: Data(head.utf8) + b, completion: .contentProcessed { [weak self] _ in self?.close() })
    }

    private func respond(_ code: Int, _ body: String, type: String = "text/plain; charset=utf-8") {
        guard !done else { return }
        if code >= 400, sinkURL != nil { try? sink?.close(); sink = nil; try? FileManager.default.removeItem(at: sinkURL!); sinkURL = nil }
        let b = Data(body.utf8)
        let reason = [200: "OK", 400: "Bad Request", 403: "Forbidden", 404: "Not Found", 405: "Method Not Allowed", 411: "Length Required",
                      413: "Payload Too Large", 431: "Request Header Fields Too Large", 500: "Internal Server Error", 503: "Service Unavailable", 507: "Insufficient Storage"][code] ?? "Error"
        let head = "HTTP/1.1 \(code) \(reason)\r\nContent-Type: \(type)\r\nContent-Length: \(b.count)\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n"
        c.send(content: Data(head.utf8) + b, completion: .contentProcessed { [weak self] _ in self?.close() })
    }

    func close() {
        guard !done else { return }
        done = true
        timer?.cancel(); timer = nil
        if sinkURL != nil { try? sink?.close(); sink = nil; try? FileManager.default.removeItem(at: sinkURL!); sinkURL = nil }
        if counted { owner?.uploadEnded(); counted = false }
        owner?.held -= held; held = 0
        c.stateUpdateHandler = nil
        c.cancel()
        owner?.finished(self)
    }
}

private enum PhonePage {
    static let off = """
    <!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>MyNotch</title>
    <style>body{margin:0;background:#000;color:#f5f5f7;font:17px/1.45 -apple-system,system-ui,sans-serif}main{max-width:420px;margin:0 auto;padding:64px 24px}h1{font-size:24px;margin:0 0 10px}p{color:#a1a1a6;margin:0 0 14px}</style></head>
    <body><main><h1>The browser page is off</h1><p>On your Mac, open MyNotch Settings, choose Phone, and turn on "Page for phones without the app". Then scan the code again.</p><p>On Android, the MyNotch app does more and encrypts everything.</p></main></body></html>
    """
    static let html = """
    <!doctype html><html><head><meta charset="utf-8">
    <meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
    <meta name="apple-mobile-web-app-capable" content="yes"><meta name="theme-color" content="#000">
    <title>MyNotch</title><meta name="apple-mobile-web-app-title" content="MyNotch"><meta name="apple-mobile-web-app-status-bar-style" content="black">
    <script>{const b=location.pathname.replace(/\\/$/,'');document.write('<link rel="apple-touch-icon" href="'+b+'/icon-180.png"><link rel="icon" type="image/png" href="'+b+'/icon-192.png">')}</script>
    <style>
    :root{color-scheme:dark}*{box-sizing:border-box}
    body{margin:0;font:17px -apple-system,system-ui;background:#000;color:#f5f5f7;padding:max(24px,env(safe-area-inset-top)) 20px 40px}
    h1{font-size:28px;margin:8px 0 4px}p.sub{color:#8e8e93;margin:0 0 24px}
    .card{background:#1c1c1e;border-radius:18px;padding:18px;margin-bottom:16px}
    label.btn,button{display:block;width:100%;border:0;border-radius:14px;padding:16px;font:600 17px -apple-system;text-align:center;color:#fff;background:#0a84ff}
    button.alt{background:#2c2c2e}button:disabled{opacity:.4}
    input[type=file]{display:none}
    textarea{width:100%;min-height:110px;border:0;border-radius:12px;background:#2c2c2e;color:#fff;font:16px -apple-system;padding:12px;margin-bottom:12px;resize:vertical}
    .row{display:flex;justify-content:space-between;gap:10px;font-size:14px;padding:8px 0;border-top:1px solid #2c2c2e}
    .row span:first-child{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
    .ok{color:#30d158}.err{color:#ff453a}.mute{color:#8e8e93}
    .item{border-top:1px solid #2c2c2e;padding:12px 0}.item:first-child{border-top:0;padding-top:4px}
    .txt{font-size:15px;white-space:pre-wrap;word-break:break-word;display:-webkit-box;-webkit-line-clamp:4;-webkit-box-orient:vertical;overflow:hidden}
    .dom{font-weight:600;font-size:16px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
    .url{color:#8e8e93;font-size:13px;margin-top:2px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
    .acts{display:flex;gap:8px;margin-top:10px}
    .pill{flex:1;text-align:center;padding:11px;border-radius:12px;font:600 15px -apple-system;text-decoration:none;color:#fff;background:#2c2c2e}
    .pill.go{background:#0a84ff}
    </style></head><body>
    <div style="display:flex;align-items:center;gap:14px;margin:4px 0 22px"><img id="logo" width="56" height="56" style="border-radius:13px" alt="">
    <div><h1 style="margin:0">MyNotch</h1><p class="sub" style="margin:2px 0 0">Phone ⇄ Mac over your Wi-Fi</p></div></div>
    <script>document.getElementById('logo').src=location.pathname.replace(/\\/$/,'')+'/icon-180.png'</script>
    <div id="tip" class="card mute" style="font-size:14px;display:none">Tip: don't save this page, its address changes. Scan the QR code in MyNotch and save the page that opens first: that link always works.
    <a href="#" id="tipx" style="color:#0a84ff;margin-left:6px">Got it</a></div>
    <div id="off" class="card err" style="display:none;font-size:14px">Can't reach your Mac. Is it awake, on the same Wi-Fi, with From phone turned on?</div>
    <div class="card"><b>From your Mac</b><div id="inbox" class="mute" style="font-size:14px;margin-top:8px">Nothing yet — on the Mac, right-click a Shelf or Clipboard item → Send to phone.</div>
    <button class="alt" id="gc" style="margin-top:12px">Get Mac clipboard</button></div>
    <h2 style="font-size:20px;margin:22px 0 10px">Send to Mac</h2>
    <div class="card"><label class="btn" for="f">Choose photos or files</label>
    <input id="f" type="file" multiple><div id="list"></div></div>
    <div class="card"><textarea id="t" placeholder="Text or a link — it'll be on your Mac's clipboard"></textarea>
    <button id="s" class="alt">Send text</button><div id="ts" class="mute" style="margin-top:8px;font-size:14px"></div></div>
    <script>
    const base=location.pathname.replace(/\\/$/,'');
    const list=document.getElementById('list');
    const empty='Nothing yet — on the Mac, right-click a Shelf or Clipboard item → Send to phone.';
    // http page: no async clipboard API, so copy via a selected textarea (fills the text box as a fallback).
    function copyText(t){const ta=document.getElementById('t');ta.value=t;ta.focus();ta.select();
      try{if(navigator.clipboard&&window.isSecureContext){navigator.clipboard.writeText(t);return true}return document.execCommand('copy')}catch(_){return false}}
    function row(name){const r=document.createElement('div');r.className='row';
      const a=document.createElement('span');a.textContent=name;const b=document.createElement('span');b.className='mute';b.textContent='Waiting';
      r.append(a,b);list.prepend(r);return b}
    let queue=Promise.resolve();
    document.getElementById('f').onchange=e=>{for(const f of e.target.files){const st=row(f.name);
      queue=queue.then(()=>new Promise(done=>{const x=new XMLHttpRequest();
        x.open('POST',base+'/file?name='+encodeURIComponent(f.name));
        x.upload.onprogress=p=>{if(p.lengthComputable)st.textContent=Math.round(p.loaded/p.total*100)+'%'};
        x.onload=()=>{st.textContent=x.status==200?'Sent':(x.responseText||'Failed');st.className=x.status==200?'ok':'err';done()};
        x.onerror=()=>{st.textContent='Mac unreachable';st.className='err';done()};x.send(f)}))}
      e.target.value=''};
    document.getElementById('s').onclick=async()=>{const t=document.getElementById('t'),ts=document.getElementById('ts');
      if(!t.value.trim())return;ts.textContent='Sending…';ts.className='mute';
      try{const r=await fetch(base+'/text',{method:'POST',headers:{'Content-Type':'text/plain;charset=utf-8'},body:t.value});
        if(r.ok){ts.textContent='On your clipboard ✓';ts.className='ok';t.value=''}else{ts.textContent=await r.text();ts.className='err'}}
      catch(_){ts.textContent='Mac unreachable — same Wi-Fi?';ts.className='err'}};
    // First http(s) link in the text, or null. Only http(s) so a pasted javascript: link can't run.
    function findLink(t){const m=t.match(/https?:\\/\\/[^\\s<>"']+/i);if(!m)return null;
      try{const u=new URL(m[0].replace(/[).,;:!?\\]]+$/,''));return /^https?:$/.test(u.protocol)?u:null}catch(_){return null}}
    function pill(label,go){const a=document.createElement('a');a.className='pill'+(go?' go':'');a.textContent=label;a.href='#';return a}
    function textItem(t){const it=document.createElement('div');it.className='item';
      const u=findLink(t),onlyLink=u&&t.trim().split(/\\s+/).length===1,acts=document.createElement('div');acts.className='acts';
      if(onlyLink){const d=document.createElement('div');d.className='dom';d.textContent=u.hostname.replace(/^www\\./,'');
        const l=document.createElement('div');l.className='url';l.textContent=u.href;it.append(d,l)}
      else{const x=document.createElement('div');x.className='txt';x.textContent=t;it.append(x)}
      if(u){const o=pill(onlyLink?'Open':'Open '+u.hostname.replace(/^www\\./,''),true);o.href=u.href;o.target='_blank';o.rel='noopener noreferrer';acts.append(o)}
      const c=pill('Copy',!u);c.onclick=e=>{e.preventDefault();c.textContent=copyText(t)?'Copied ✓':'Selected — tap Copy';
        setTimeout(()=>c.textContent='Copy',2500)};acts.append(c);it.append(acts);return it}
    function fmt(n){return n>1e9?(n/1e9).toFixed(1)+' GB':n>1e6?(n/1e6).toFixed(1)+' MB':Math.max(1,Math.round(n/1e3))+' KB'}
    let last='';
    async function poll(){if(document.visibilityState!=='visible')return;
      try{const r=await fetch(base+'/inbox',{cache:'no-store'});const l=await r.json();document.getElementById('off').style.display='none';
        const k=JSON.stringify(l);if(k===last)return;last=k;const box=document.getElementById('inbox');
        if(!l.length){box.className='mute';box.textContent=empty;return}
        box.className='';box.textContent='';for(const f of l){const r=document.createElement('div');r.className='row';
          if(f.text!==undefined){box.append(textItem(f.text));continue}
          const a=document.createElement('a');a.href=base+'/get/'+f.id;a.download=f.name;a.textContent=f.name;a.style.color='#0a84ff';
          a.style.overflow='hidden';a.style.textOverflow='ellipsis';a.style.whiteSpace='nowrap';
          const s=document.createElement('span');s.className='mute';s.textContent=fmt(f.size);r.append(a,s);box.append(r)}}
      catch(_){document.getElementById('off').style.display='block'}}
    poll();setInterval(poll,3000);document.addEventListener('visibilitychange',poll);
    document.getElementById('gc').onclick=async()=>{const b=document.getElementById('gc');
      try{const t=await (await fetch(base+'/clipboard',{cache:'no-store'})).text();
        if(!t){b.textContent='Mac clipboard is empty';return}
        const ta=document.getElementById('t');ta.value=t;ta.focus();ta.select();
        let ok=false;try{if(navigator.clipboard&&window.isSecureContext){await navigator.clipboard.writeText(t);ok=true}else{ok=document.execCommand('copy')}}catch(_){}
        b.textContent=ok?'Copied to phone ✓':'Selected below — tap Copy';}catch(_){b.textContent='Mac unreachable'}
      setTimeout(()=>b.textContent='Get Mac clipboard',2500)};
    const standalone=window.matchMedia('(display-mode: standalone)').matches||navigator.standalone;
    if(!standalone&&!localStorage.tipDone&&location.hash!=='#via-link')document.getElementById('tip').style.display='block';
    document.getElementById('tipx').onclick=e=>{e.preventDefault();localStorage.tipDone=1;document.getElementById('tip').style.display='none'};
    </script></body></html>
    """
}
