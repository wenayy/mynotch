import AppKit
import SwiftUI
import Network

/// "Ask me in the notch": Claude Code's PermissionRequest hook posts each permission prompt to
/// a loopback-only server here; the notch shows Allow / Always / Deny. If MyNotch isn't running,
/// the hook's curl fails instantly and Claude Code shows its normal prompt. If nobody answers
/// within `answerWindow`, we hand the prompt back to the terminal.
@Observable
final class AgentApprovals {
    static let shared = AgentApprovals()

    struct Request: Identifiable {
        let id = UUID()
        var tool: String
        var summary: String
        var project: String
        var canAlways: Bool
        var suggestions: Any?
        var arrived = Date()
    }

    enum Decision { case allow, always, deny, terminal }

    private(set) var pending: [Request] = []
    private(set) var installed = false
    private(set) var error: String?

    static let port: UInt16 = 51520
    static let answerWindow: TimeInterval = 170
    static let marker = "mynotch-approval"

    @ObservationIgnored private var listener: NWListener?
    @ObservationIgnored private let queue = DispatchQueue(label: "mynotch.approvals")
    @ObservationIgnored private var waiting: [UUID: HookClient] = [:]    // main thread
    @ObservationIgnored let token: String

    private static var settingsURL: URL { Paths.home.appendingPathComponent(".claude/settings.json") }

    private init() {
        let d = UserDefaults.standard
        if let t = d.string(forKey: "approvalToken"), t.count >= 20 { token = t } else {
            token = UUID().uuidString.replacingOccurrences(of: "-", with: "") + UUID().uuidString.prefix(8)
            d.set(token, forKey: "approvalToken")
        }
        installed = Self.hookInstalled()
        if installed { startListener() }
    }

    // MARK: Hook install (user-initiated from Settings)

    private var hookCommand: String {
        "/usr/bin/curl -sf --max-time \(Int(Self.answerWindow) + 10) -X POST -H 'Content-Type: application/json' --data-binary @- "
            + "http://127.0.0.1:\(Self.port)/\(Self.marker)/\(token) || true"
    }

    private static func readSettings() throws -> [String: Any] {
        guard let data = try? Data(contentsOf: settingsURL), !data.isEmpty else { return [:] }
        guard let obj = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw NSError(domain: "MyNotch", code: 1, userInfo: [NSLocalizedDescriptionKey: "~/.claude/settings.json isn't a JSON object"])
        }
        return obj
    }

    private static func writeSettings(_ obj: [String: Any]) throws {
        let fm = FileManager.default
        try fm.createDirectory(at: settingsURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        let backup = settingsURL.appendingPathExtension("mynotch-backup")
        if fm.fileExists(atPath: settingsURL.path), !fm.fileExists(atPath: backup.path) {
            try? fm.copyItem(at: settingsURL, to: backup)
        }
        let data = try JSONSerialization.data(withJSONObject: obj, options: [.prettyPrinted, .withoutEscapingSlashes])
        try data.write(to: settingsURL, options: .atomic)
    }

    /// Removes our entries, leaving every other hook (and the rest of the file) untouched.
    private static func strip(_ obj: inout [String: Any]) {
        guard var hooks = obj["hooks"] as? [String: Any], let list = hooks["PermissionRequest"] as? [[String: Any]] else { return }
        let kept = list.filter { group in
            !((group["hooks"] as? [[String: Any]]) ?? []).contains { ($0["command"] as? String)?.contains(marker) == true }
        }
        if kept.isEmpty { hooks["PermissionRequest"] = nil } else { hooks["PermissionRequest"] = kept }
        obj["hooks"] = hooks.isEmpty ? nil : hooks
    }

    static func hookInstalled() -> Bool {
        guard let data = try? Data(contentsOf: settingsURL), let s = String(data: data, encoding: .utf8) else { return false }
        return s.contains(marker)
    }

    func setEnabled(_ on: Bool) {
        error = nil
        do {
            var obj = try Self.readSettings()
            Self.strip(&obj)
            if on {
                var hooks = obj["hooks"] as? [String: Any] ?? [:]
                var list = hooks["PermissionRequest"] as? [[String: Any]] ?? []
                list.append(["hooks": [["type": "command", "command": hookCommand, "timeout": Int(Self.answerWindow) + 20]]])
                hooks["PermissionRequest"] = list
                obj["hooks"] = hooks
            }
            try Self.writeSettings(obj)
            installed = on
            if on { startListener() } else { stopListener() }
        } catch {
            self.error = error.localizedDescription
            installed = Self.hookInstalled()
        }
    }

    // MARK: Server

    private func startListener() {
        guard listener == nil else { return }
        let params = NWParameters.tcp
        params.allowLocalEndpointReuse = true
        params.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: NWEndpoint.Port(rawValue: Self.port)!)
        guard let l = try? NWListener(using: params) else { error = "Port \(Self.port) is busy"; return }
        l.newConnectionHandler = { [weak self] c in
            guard let self else { c.cancel(); return }
            HookClient(connection: c, owner: self).start(on: self.queue)
        }
        l.stateUpdateHandler = { [weak self] state in
            if case .failed(let e) = state {
                DispatchQueue.main.async { self?.error = "Approvals server: \(e.localizedDescription)"; self?.stopListener() }
            }
        }
        listener = l
        l.start(queue: queue)
    }

    private func stopListener() {
        listener?.cancel(); listener = nil
        for id in pending.map(\.id) { resolve(id, .terminal) }
    }

    fileprivate func isValid(token t: Substring) -> Bool {
        let a = Array(t.utf8), b = Array(token.utf8)
        guard a.count == b.count else { return false }
        return zip(a, b).reduce(0) { $0 | ($1.0 ^ $1.1) } == 0
    }

    /// Called on main with the parsed hook input.
    fileprivate func enqueue(_ json: [String: Any], client: HookClient) {
        let tool = json["tool_name"] as? String ?? "Tool"
        let input = json["tool_input"] as? [String: Any] ?? [:]
        let suggestions = json["permission_suggestions"] as? [Any]
        let req = Request(tool: tool, summary: Self.summarize(tool, input),
                          project: ((json["cwd"] as? String ?? "") as NSString).lastPathComponent,
                          canAlways: !(suggestions ?? []).isEmpty, suggestions: suggestions)
        waiting[req.id] = client
        client.requestID = req.id
        withAnimation(.spring(response: 0.35, dampingFraction: 0.85)) { pending.append(req) }
        if AppSettings.shared.playSounds { NSSound(named: "Tink")?.play() }
        NotchManager.shared?.open(tool: .ai, pinned: true)
        DispatchQueue.main.asyncAfter(deadline: .now() + Self.answerWindow) { [weak self] in self?.resolve(req.id, .terminal) }
    }

    func resolve(_ id: UUID, _ decision: Decision) {
        guard let i = pending.firstIndex(where: { $0.id == id }) else { return }
        let req = pending[i]
        withAnimation(.spring(response: 0.3, dampingFraction: 0.85)) { _ = pending.remove(at: i) }
        let client = waiting.removeValue(forKey: id)
        var body = ""
        if decision != .terminal {
            var d: [String: Any] = ["behavior": decision == .deny ? "deny" : "allow"]
            if decision == .deny { d["message"] = "The user denied this from the MyNotch notch." }
            if decision == .always, let s = req.suggestions { d["updatedPermissions"] = s }
            let out: [String: Any] = ["hookSpecificOutput": ["hookEventName": "PermissionRequest", "decision": d]]
            body = (try? JSONSerialization.data(withJSONObject: out)).flatMap { String(data: $0, encoding: .utf8) } ?? ""
        }
        queue.async { client?.reply(body) }
        if pending.isEmpty, let vm = NotchManager.shared?.activeVM, vm.pinned {
            vm.pinned = false
            if decision != .terminal { NotchManager.shared?.closeAll() }
        }
    }

    /// The hook gave up (Claude interrupted, timeout) — drop the card without answering.
    fileprivate func abandoned(_ id: UUID) {
        guard waiting.removeValue(forKey: id) != nil else { return }
        withAnimation { pending.removeAll { $0.id == id } }
    }

    static func summarize(_ tool: String, _ input: [String: Any]) -> String {
        for key in ["command", "file_path", "url", "pattern", "path", "query", "prompt", "description"] {
            if let v = input[key] as? String, !v.isEmpty { return v.replacingOccurrences(of: Paths.home.path, with: "~") }
        }
        guard !input.isEmpty, let d = try? JSONSerialization.data(withJSONObject: input, options: [.sortedKeys]),
              let s = String(data: d, encoding: .utf8) else { return tool }
        return String(s.prefix(300))
    }
}

/// Reads one POST from the hook, then holds the socket open until the user decides.
private final class HookClient {
    private let c: NWConnection
    private weak var owner: AgentApprovals?
    private var buf = Data()
    private var done = false
    var requestID: UUID?     // set on main

    init(connection: NWConnection, owner: AgentApprovals) { c = connection; self.owner = owner }

    func start(on q: DispatchQueue) {
        c.start(queue: q)
        q.asyncAfter(deadline: .now() + 10) { [weak self] in
            if self?.requestID == nil, self?.done == false { self?.reply(nil) }   // never sent a full request
        }
        read()
    }

    private func read() {
        c.receive(minimumIncompleteLength: 1, maximumLength: 256 * 1024) { [self] data, _, eof, err in
            guard !self.done else { return }
            if let data { self.buf.append(data) }
            if self.buf.count > 2_000_000 { return self.reply(nil) }
            if let r = self.buf.range(of: Data("\r\n\r\n".utf8)),
               let head = String(data: self.buf.subdata(in: 0..<r.lowerBound), encoding: .utf8) {
                let lines = head.components(separatedBy: "\r\n")
                let parts = lines[0].split(separator: " ")
                let path = parts.count > 1 ? parts[1].split(separator: "/") : []
                guard parts.first == "POST", path.count == 2, path[0] == AgentApprovals.marker,
                      self.owner?.isValid(token: path[1]) == true else { return self.reply(nil, code: 404) }
                let len = lines.dropFirst().first { $0.lowercased().hasPrefix("content-length:") }
                    .flatMap { Int($0.split(separator: ":")[1].trimmingCharacters(in: .whitespaces)) } ?? -1
                guard len >= 0, len <= 2_000_000 else { return self.reply(nil, code: 411) }
                let body = self.buf.subdata(in: r.upperBound..<self.buf.count)
                if body.count >= len {
                    guard let json = try? JSONSerialization.jsonObject(with: body.prefix(len)) as? [String: Any] else { return self.reply(nil, code: 400) }
                    DispatchQueue.main.async { self.owner?.enqueue(json, client: self) }
                    self.watchForHangup()
                    return
                }
            }
            if eof || err != nil { return self.reply(nil) }
            self.read()
        }
    }

    /// curl keeps the socket open while waiting; EOF means Claude Code cancelled the prompt.
    private func watchForHangup() {
        c.receive(minimumIncompleteLength: 1, maximumLength: 1024) { [self] _, _, eof, err in
            guard !self.done else { return }
            if eof || err != nil {
                self.done = true
                self.c.cancel()
                DispatchQueue.main.async { if let id = self.requestID { self.owner?.abandoned(id) } }
            } else { self.watchForHangup() }
        }
    }

    /// `body == nil` closes without a response; "" answers with no decision (terminal prompt shows).
    func reply(_ body: String?, code: Int = 200) {
        guard !done else { return }
        done = true
        guard let body else { c.cancel(); return }
        let b = Data(body.utf8)
        let head = "HTTP/1.1 \(code) \(code == 200 ? "OK" : "Error")\r\nContent-Type: application/json\r\nContent-Length: \(b.count)\r\nConnection: close\r\n\r\n"
        c.send(content: Data(head.utf8) + b, completion: .contentProcessed { [c] _ in c.cancel() })
    }
}
