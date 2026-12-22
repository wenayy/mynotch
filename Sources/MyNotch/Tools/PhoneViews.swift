import SwiftUI
import AppKit

// MARK: - Call, in the closed notch

/// Same slim row as an alert: caller left of the camera, buttons right of it.
/// The closed notch can't take key focus, so `NotchViewModel` hit-tests the buttons with `button(at:)`.
struct CallRow: View {
    enum Hit { case accept, decline }
    static let wing: CGFloat = 150
    static let button: CGFloat = 24
    static let gap: CGFloat = 12
    static let edge: CGFloat = 13

    /// `x` = distance in from the notch's right edge. Targets run past the circles so they're easy to hit.
    static func button(at x: CGFloat, ringing: Bool) -> Hit? {
        let split = edge + button + gap / 2
        if x < 0 { return nil }
        if !ringing { return x <= split ? .decline : nil }
        if x <= split { return .accept }
        return x <= split + button + gap ? .decline : nil
    }

    var body: some View {
        if let c = PhoneLink.shared.call {
            HStack(spacing: 0) {
                HStack(spacing: 7) {
                    Image(systemName: "phone.fill")
                        .font(.system(size: 12, weight: .bold)).foregroundStyle(Color.callGreen)
                        .symbolEffect(.pulse, options: .repeating, isActive: c.state == .ringing)
                    Text(c.name).font(.system(size: 12.5, weight: .semibold)).foregroundStyle(.white).lineLimit(1)
                }
                .padding(.leading, Self.edge + 1)
                .frame(width: Self.wing - 4, alignment: .leading)      // a long name must stop before the camera
                Spacer(minLength: 0)
                CallControls(call: c).padding(.trailing, Self.edge)
            }
            .accessibilityElement(children: .contain)
        }
    }
}

extension Color {
    static let callGreen = Color(hex: 0x34D35F)
    static let callRed = Color(hex: 0xFF453A)
}

struct CallControls: View {
    var call: PhoneLink.Call
    var canText = false             // the closed notch has no room for a third button
    private var link: PhoneLink { .shared }

    var body: some View {
        HStack(spacing: CallRow.gap) {
            if let p = call.pending {
                Text(p).font(.system(size: 11.5, weight: .medium)).foregroundStyle(Theme.secondary)
            } else {
                if call.state == .active {
                    TimelineView(.periodic(from: .now, by: 1)) { ctx in
                        Text(Fmt.clock(max(0, ctx.date.timeIntervalSince(call.since).rounded(.down))))
                            .font(.system(size: 12, weight: .medium)).monospacedDigit().foregroundStyle(Color.callGreen)
                    }
                }
                if canText, call.state == .ringing, link.canText, call.app == "Phone" {
                    Menu {
                        ForEach(AppSettings.shared.declineTexts.filter { !$0.isEmpty }, id: \.self) { t in Button(t) { link.decline(saying: t) } }
                    } label: {
                        Image(systemName: "message.fill").font(.system(size: 10.5, weight: .bold)).foregroundStyle(.white)
                            .frame(width: CallRow.button, height: CallRow.button).background(Circle().fill(Color.white.opacity(0.18))).contentShape(Circle())
                    }
                    .menuStyle(.button).buttonStyle(.plain).clickable().menuIndicator(.hidden).fixedSize().help("Decline with a text").accessibilityLabel("Decline with a text")
                }
                circle("phone.down.fill", .callRed, call.state == .active ? "Hang up" : "Decline") { link.declineOrHangUp() }
                if call.state == .ringing { circle("phone.fill", .callGreen, "Answer") { link.answer() } }
            }
        }
    }

    private func circle(_ symbol: String, _ color: Color, _ label: String, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol).font(.system(size: 11, weight: .bold)).foregroundStyle(.white)
                .frame(width: CallRow.button, height: CallRow.button)
                .background(Circle().fill(color)).contentShape(Circle())
        }
        .buttonStyle(.tap).help(label).accessibilityLabel(label)
    }
}

// MARK: - Phone tool

struct PhoneView: View {
    let vm: NotchViewModel
    private var link: PhoneLink { .shared }
    enum Page { case list, apps, write, forget, pair }
    @State var page = Page.list

    var body: some View {
        if !link.isPaired || page == .pair {
            PhonePairing(canCancel: link.isPaired) { page = .list }
                .onChange(of: link.pairings) { _, _ in page = .list }
        } else if !PhoneDrop.shared.running && !PhoneDrop.shared.starting {
            EmptyState(symbol: "iphone.slash", title: "The phone link is off", subtitle: PhoneDrop.shared.error ?? "Calls, notifications and files from your phone can't reach this Mac.",
                       actionTitle: "Turn on") { PhoneDrop.shared.start() }
        } else if page == .forget {
            VStack(spacing: 10) {
                EmptyState(symbol: "iphone.slash", title: "Forget \(link.deviceName ?? "this phone")?",
                           subtitle: "It can't connect again until you scan a new code. The MyNotch page saved on any phone stops working too.")
                HStack(spacing: 8) {
                    PillButton(title: "Keep it") { page = .list }
                    PillButton(title: "Forget phone", prominent: true, tint: .callRed) { page = .list; link.unpair() }
                }
            }
            .padding(.bottom, 14)
        } else {
            VStack(spacing: 8) {
                header
                switch page {
                case .apps: PhoneAppRules()
                case .write: TextComposer(vm: vm) { page = .list }
                default: list
                }
            }
        }
    }

    private var header: some View {
        HStack(spacing: 8) {
            Circle().fill(link.connected ? Color.callGreen : Theme.tertiary).frame(width: 7, height: 7)
            Text(link.deviceName ?? "Phone").font(.system(size: 13, weight: .semibold)).lineLimit(1)
            Text(status).font(.system(size: 11)).foregroundStyle(Theme.secondary).lineLimit(1)
            Spacer()
            if page == .list {
                PillButton(title: "Text", symbol: "square.and.pencil") { page = .write }.help("Write a text message. Your phone sends it.")
                PillButton(title: link.ringingPhone ? "Stop" : "Find phone", symbol: link.ringingPhone ? "stop.fill" : "bell.fill", prominent: link.ringingPhone) { link.toggleFinding() }
                    .disabled(!link.connected && !link.ringingPhone).help("Makes the phone ring out loud, even on silent, so you can find it")
                Menu {
                    Button("Files…") { sendFiles() }
                    Button("What I copied") { sendClipboard() }
                } label: {
                    HStack(spacing: 5) { Image(systemName: "arrow.up").font(.system(size: 10, weight: .bold)); Text("Send").font(.system(size: 11, weight: .semibold)) }
                        .padding(.horizontal, 10).padding(.vertical, 5).background(Capsule().fill(Color.white.opacity(0.09))).contentShape(Capsule())
                }
                .menuStyle(.button).buttonStyle(.plain).clickable().menuIndicator(.hidden).fixedSize().help("Send files or copied text to the phone").accessibilityLabel("Send to phone")
            }
            if page == .list, !link.notes.isEmpty { PillButton(title: "Clear all") { link.dismissAll() }.help("Clears them on the phone too") }
            if page != .list { PillButton(title: page == .write ? "Cancel" : "Done") { page = .list } }
            Menu {
                Button("Choose which apps pop up…") { page = .apps }
                Divider()
                Toggle("Alert me in the notch", isOn: Binding(get: { link.alertsOn }, set: { link.alertsOn = $0 }))
                Toggle("Show message text in alerts", isOn: Binding(get: { link.showText }, set: { link.showText = $0 }))
                Menu("Pause alerts") {
                    if link.paused { Button("Resume now") { link.pause(until: nil) } }
                    Button("For 1 hour") { link.pause(until: Date().addingTimeInterval(3600)) }
                    Button("Until tomorrow morning") { link.pause(until: Calendar.current.nextDate(after: Date(), matching: DateComponents(hour: 8), matchingPolicy: .nextTime)) }
                }
                Button("Ringtone and more…") { SettingsRootView.open(.phone) }
                Divider()
                Button("Show pairing code") { page = .pair }
                Button("Forget this phone…") { page = .forget }
            } label: { Image(systemName: "ellipsis").font(.system(size: 12, weight: .bold)).frame(width: 26, height: 24).contentShape(Rectangle()) }
            .menuStyle(.button).buttonStyle(.plain).clickable().menuIndicator(.hidden).fixedSize().help("Phone options").accessibilityLabel("Phone options")
        }
        .frame(height: 26)
    }

    private func sendFiles() {
        NotchManager.shared?.presentDialog(reopen: .phone) {
            let p = NSOpenPanel()
            p.allowsMultipleSelection = true; p.canChooseDirectories = true
            p.prompt = "Send"; p.message = "They land in Downloads › MyNotch on your phone."
            if p.runModal() == .OK { PhoneDrop.shared.send(p.urls) }
        }
    }

    private func sendClipboard() {
        let pb = NSPasteboard.general
        if let u = pb.readObjects(forClasses: [NSURL.self], options: [.urlReadingFileURLsOnly: true]) as? [URL], !u.isEmpty { PhoneDrop.shared.send(u) }
        else if let t = pb.string(forType: .string) { PhoneDrop.shared.send([], texts: [t]) }
    }

    private var status: String {
        let sending = PhoneDrop.shared.outbox.filter(\.sending).count
        if link.connected, sending > 0 { return sending == 1 ? "Sending 1 file…" : "Sending \(sending) files…" }
        guard link.connected else { return "Last heard from \(Fmt.ago(link.lastContact))" }
        if link.paused, let d = link.pausedUntil { return "Alerts paused until \(d.formatted(date: .omitted, time: .shortened))" }
        return link.battery.map { "\($0)%" + (link.charging ? ", charging" : "") } ?? "Connected"
    }

    @ViewBuilder private var list: some View {
        if link.notes.isEmpty {
            EmptyState(symbol: "bell.slash", title: "Nothing waiting on your phone",
                       subtitle: "Messages and calls show up here, even while the phone is on Do Not Disturb.")
        } else {
            ScrollView(.vertical, showsIndicators: false) {
                LazyVStack(spacing: 1) { ForEach(link.notes) { NoteRow(note: $0, vm: vm) } }
            }
        }
    }
}

private struct NoteRow: View {
    var note: PhoneLink.Note
    let vm: NotchViewModel
    private var link: PhoneLink { .shared }
    @State private var hover = false
    @State private var replying = false
    @State private var text = ""
    @FocusState private var focused: Bool

    private var canReply: Bool { note.actions.contains(where: \.isReply) }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .top, spacing: 10) {
                PhoneAppIcon(pkg: note.pkg, size: 26)
                VStack(alignment: .leading, spacing: 1) {
                    HStack(spacing: 5) {
                        Text(note.title).font(.system(size: 12.5, weight: .semibold)).lineLimit(1)
                        if note.title != note.app { Text(note.app).font(.system(size: 11)).foregroundStyle(Theme.tertiary).lineLimit(1) }
                    }
                    if !note.text.isEmpty {
                        Text(note.text).font(.system(size: 11.5)).foregroundStyle(Theme.secondary).lineLimit(hover || replying ? 4 : 1)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                Spacer(minLength: 8)
                if hover && !replying { controls } else {
                    outcome.font(.system(size: 11)).monospacedDigit()
                }
            }
            if replying {
                HStack(spacing: 6) {
                    TextField("Reply to \(note.title)", text: $text).textFieldStyle(.plain).font(.system(size: 12)).focused($focused)
                        .onSubmit(sendReply).onExitCommand { stop() }
                        .padding(.horizontal, 10).padding(.vertical, 6)
                        .background(RoundedRectangle(cornerRadius: 9, style: .continuous).fill(Color.white.opacity(0.09)))
                    PillButton(title: "Send", prominent: true, action: sendReply)
                    PillButton(title: "Cancel") { stop() }
                }
                .padding(.leading, 36)
            }
        }
        .padding(.horizontal, 8).padding(.vertical, 6)
        .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(hover || replying ? Color.white.opacity(0.06) : .clear))
        .contentShape(Rectangle())
        .onHover { hover = $0 }
        .contextMenu { rulePicker }
        .onDisappear { if replying { vm.holdOpen = false } }       // another tab, or read on the phone: don't leave the notch stuck open
        .onChange(of: focused) { _, on in if !on && replying && text.isEmpty { stop() } }
    }

    /// Where a reply got to; otherwise when the message came.
    @ViewBuilder private var outcome: some View {
        switch link.replies[note.id] {
        case .sending: Text("Sending…").foregroundStyle(Theme.secondary)
        case .sent: Text("Sent").foregroundStyle(Color.callGreen)
        case .failed(let t): Button("Not sent, try again") { text = t; start() }.buttonStyle(.tap).foregroundStyle(Color.callRed)
        case nil: Text(Fmt.ago(note.time)).foregroundStyle(Theme.tertiary)
        }
    }

    private var controls: some View {
        HStack(spacing: 0) {
            if canReply { IconButton(symbol: "arrowshape.turn.up.left.fill", size: 11, help: "Reply") { start() } }
            Menu {
                if note.actions.contains(where: { !$0.isReply }) {
                    Section("\(note.app)'s own buttons") { ForEach(note.actions.filter { !$0.isReply }, id: \.index) { a in Button(a.title) { link.perform(a, on: note) } } }
                }
                rulePicker
            } label: { Image(systemName: "ellipsis").font(.system(size: 11, weight: .bold)).foregroundStyle(Theme.secondary).frame(width: 26, height: 24).contentShape(Rectangle()) }
            .menuStyle(.button).buttonStyle(.plain).clickable().menuIndicator(.hidden).fixedSize().accessibilityLabel("More")
            IconButton(symbol: "xmark", size: 11, help: "Dismiss here and on the phone") { link.dismiss(note) }
        }
    }

    private var rulePicker: some View {
        Picker("Which \(note.app) notifications pop up?", selection: Binding(get: { link.rule(note.pkg) }, set: { link.setRule($0, for: note.pkg) })) {
            ForEach(PhoneLink.Rule.allCases) { Text($0.answer(note.app)).tag($0) }
        }
        .pickerStyle(.inline)
    }

    private func start() {
        replying = true
        vm.holdOpen = true
        vm.takeKeyboard()
        DispatchQueue.main.async { focused = true }
    }
    private func stop() { replying = false; text = ""; vm.holdOpen = false }
    private func sendReply() {
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        link.reply(text, to: note)
        stop()
    }
}

private struct PhoneAppIcon: View {
    var pkg: String
    var size: CGFloat
    var body: some View {
        Group {
            if let i = PhoneLink.shared.icon(pkg) { Image(nsImage: i).resizable().interpolation(.high) }
            else { Image(systemName: "app.fill").resizable().foregroundStyle(Theme.tertiary) }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: size * 0.24, style: .continuous))
    }
}

/// Per-app control: alert, just list, or never leave the phone.
private struct PhoneAppRules: View {
    private var link: PhoneLink { .shared }
    var body: some View {
        if link.apps.isEmpty {
            EmptyState(symbol: "square.grid.2x2", title: "No apps yet", subtitle: "Each app appears here after its first notification.")
        } else {
            VStack(alignment: .leading, spacing: 6) {
                Text("Which notifications pop up in the notch? Important ones are messages, missed calls and reminders. The rest waits in the list. Blocked apps stay on the phone.")
                    .font(.system(size: 11)).foregroundStyle(Theme.secondary)
                ScrollView(.vertical, showsIndicators: false) {
                    LazyVGrid(columns: [GridItem(.flexible(), spacing: 14), GridItem(.flexible())], spacing: 4) {
                        ForEach(link.apps.sorted { $0.value.localizedCaseInsensitiveCompare($1.value) == .orderedAscending }, id: \.key) { pkg, name in
                            HStack(spacing: 8) {
                                PhoneAppIcon(pkg: pkg, size: 22)
                                Text(name).font(.system(size: 12, weight: .medium)).lineLimit(1)
                                Spacer(minLength: 4)
                                Picker("", selection: Binding(get: { link.rule(pkg) }, set: { link.setRule($0, for: pkg) })) {
                                    ForEach(PhoneLink.Rule.allCases) { Text($0.title).tag($0) }
                                }
                                .labelsHidden().controlSize(.small).fixedSize().accessibilityLabel("Which \(name) notifications pop up")
                            }
                            .frame(height: 28)
                        }
                    }
                }
            }
        }
    }
}

/// A text message sent by the phone: pick someone by name, or type a number.
private struct TextComposer: View {
    let vm: NotchViewModel
    var done: () -> Void
    private enum Field { case to, message }
    private var link: PhoneLink { .shared }
    @State private var query = ""
    @State private var to: PhoneLink.Contact?
    @State private var message = ""
    @FocusState private var field: Field?

    private var typedNumber: PhoneLink.Contact? {
        let n = query.filter { $0.isNumber || $0 == "+" }
        guard n.count >= 3, query.allSatisfy({ $0.isNumber || "+-() ".contains($0) }) else { return nil }
        return .init(name: query, number: n, label: "")
    }
    private var matches: [PhoneLink.Contact] { (typedNumber.map { [$0] } ?? []) + (query.isEmpty || link.contacts.query != query ? [] : Array(link.contacts.list.prefix(5))) }

    var body: some View {
        if !link.connected {
            EmptyState(symbol: "iphone.slash", title: "Your phone isn't connected", subtitle: "Texts are sent by the phone, so it has to be reachable.")
        } else if !link.canText {
            EmptyState(symbol: "message.fill", title: "Allow texting on your phone first", subtitle: "Open MyNotch on the phone, then Settings, Permissions, Text messages.")
        } else {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 8) {
                    Text("To").font(.system(size: 12)).foregroundStyle(Theme.secondary)
                    if let c = to {
                        Button { to = nil; field = .to } label: {
                            HStack(spacing: 5) { Text(c.name).font(.system(size: 12, weight: .semibold)); Image(systemName: "xmark").font(.system(size: 8, weight: .bold)).foregroundStyle(Theme.secondary) }
                                .padding(.horizontal, 9).padding(.vertical, 4).background(Capsule().fill(Color.white.opacity(0.12)))
                        }
                        .buttonStyle(.tap).accessibilityLabel("\(c.name), change")
                        Text(c.name == c.number ? "" : c.number).font(.system(size: 11)).foregroundStyle(Theme.tertiary)
                    } else {
                        TextField(link.canSearch ? "Name or number" : "Phone number", text: $query).textFieldStyle(.plain).font(.system(size: 13)).focused($field, equals: .to)
                            .onSubmit { if let m = matches.first { choose(m) } }
                    }
                    Spacer(minLength: 0)
                }
                .padding(.horizontal, 12).frame(height: 34)
                .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(Color.white.opacity(0.07)))
                if to == nil { suggestions } else { writer }
            }
            .onAppear { vm.holdOpen = true; vm.takeKeyboard(); link.clearText(); DispatchQueue.main.async { field = .to } }
            .onDisappear { vm.holdOpen = false }
            .onExitCommand(perform: done)
            .task(id: query) {
                guard link.canSearch, !query.trimmingCharacters(in: .whitespaces).isEmpty, typedNumber == nil else { return }
                try? await Task.sleep(for: .milliseconds(150))
                if !Task.isCancelled { link.findContacts(query) }
            }
            .onChange(of: link.texting?.state) { _, s in if s == .sent { done() } }
        }
    }

    @ViewBuilder private var suggestions: some View {
        if matches.isEmpty, !query.isEmpty, link.contacts.query == query, typedNumber == nil {
            Text(link.canSearch ? "No one with a number matches \"\(query)\"." : "Type the full number. To search by name, allow Contacts in MyNotch on your phone.")
                .font(.system(size: 11.5)).foregroundStyle(Theme.secondary).padding(.horizontal, 12)
        }
        ScrollView(.vertical, showsIndicators: false) {
            VStack(spacing: 1) {
                ForEach(matches) { c in
                    Button { choose(c) } label: {
                        HStack(spacing: 8) {
                            Text(c == typedNumber ? "Text \(c.name)" : c.name).font(.system(size: 12.5, weight: .medium)).lineLimit(1)
                            Spacer()
                            if c != typedNumber { Text([c.label, c.number].filter { !$0.isEmpty }.joined(separator: "  ")).font(.system(size: 11)).foregroundStyle(Theme.secondary) }
                        }
                        .padding(.horizontal, 12).frame(height: 28).contentShape(Rectangle())
                    }
                    .buttonStyle(.tap)
                }
            }
        }
    }

    private var writer: some View {
        let asked = link.texting?.state == .confirm, sending = asked || link.texting?.state == .sending
        return VStack(alignment: .leading, spacing: 8) {
            TextField("Message", text: $message, axis: .vertical).textFieldStyle(.plain).font(.system(size: 13)).lineLimit(3...5).focused($field, equals: .message)
                .onSubmit(send)
                .padding(12).background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(Color.white.opacity(0.07)))
            HStack(spacing: 8) {
                if case .failed(let why) = link.texting?.state { Text(why).font(.system(size: 11)).foregroundStyle(Color.callRed).lineLimit(2) }
                else if asked { Text("Not one of your contacts, so your phone asks first. Tap Send there.").font(.system(size: 11)).foregroundStyle(Color.orange) }
                else { Text("Sent from your phone's number, at your plan's rates.").font(.system(size: 11)).foregroundStyle(Theme.tertiary) }
                Spacer()
                PillButton(title: asked ? "Waiting…" : sending ? "Sending…" : "Send", prominent: true, action: send).disabled(sending || message.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
        }
    }

    private func choose(_ c: PhoneLink.Contact) { to = c; link.clearText(); DispatchQueue.main.async { field = .message } }
    private func send() {
        let t = message.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let c = to, !t.isEmpty, link.texting?.state != .sending, link.texting?.state != .confirm else { return }
        link.text(t, to: c)
    }
}

/// One code for every phone. The page behind it offers the app on Android and plain file sharing on an iPhone.
private struct PhonePairing: View {
    var canCancel: Bool
    var cancel: () -> Void
    private var drop: PhoneDrop { .shared }

    var body: some View {
        HStack(spacing: 22) {
            ZStack {
                RoundedRectangle(cornerRadius: 14, style: .continuous).fill(Color.white)
                if let u = PhoneLink.shared.pairURL, let img = PhoneDrop.qrImage(for: u.absoluteString, size: 320) {
                    Image(nsImage: img).interpolation(.none).resizable().padding(9)
                } else { ProgressView().controlSize(.small).colorScheme(.light) }
            }
            .frame(width: 168, height: 168)
            VStack(alignment: .leading, spacing: 7) {
                Text("Connect your phone").font(.system(size: 14, weight: .semibold))
                Text("Scan with its camera and tap Connect. The code works once, then stops.").font(.system(size: 12)).foregroundStyle(.white.opacity(0.9))
                row("Android", "Calls, messages, files and text in the MyNotch app. All of it encrypted.")
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    row("iPhone", drop.browser ? "Files and text in the browser, without encryption." : "Files and text in the browser. Off, because browsers can't encrypt it.")
                    if !drop.browser { Button("Turn on") { drop.allowBrowser(true) }.buttonStyle(.tap).font(.system(size: 11.5, weight: .semibold)).fixedSize() }
                }
                if !drop.outbox.isEmpty {
                    HStack(spacing: 8) {
                        Text("\(drop.outbox.count) waiting for your phone").font(.system(size: 11, weight: .semibold))
                        Button("Clear") { drop.clearOutbox() }.buttonStyle(.tap).font(.system(size: 11)).foregroundStyle(Theme.secondary)
                    }
                }
                if let e = drop.error { Text(e).font(.system(size: 11)).foregroundStyle(Color.callRed) }
                HStack(spacing: 6) {
                    if canCancel { PillButton(title: "Done", action: cancel) }
                    else if drop.running { PillButton(title: "Turn off", symbol: "power") { drop.stop() } }
                    else { PillButton(title: "Turn on", symbol: "power") { drop.start() } }
                }
                .padding(.top, 2)
            }
            .frame(width: 400, alignment: .leading)        // fixed: squeezed, the text would wrap letter by letter and grow taller than the notch
            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .task {
            if !drop.running { drop.start() }
            while !Task.isCancelled { PhoneLink.shared.showCode(); try? await Task.sleep(for: .seconds(60)) }
        }
        .onChange(of: PhoneLink.shared.code) { _, c in if c == nil { PhoneLink.shared.showCode() } }       // used up: the next phone gets its own
    }

    private func row(_ who: String, _ what: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Text(who).font(.system(size: 11.5, weight: .semibold)).frame(width: 50, alignment: .leading)
            Text(what).font(.system(size: 11.5)).foregroundStyle(Theme.secondary).fixedSize(horizontal: false, vertical: true)
        }
    }
}
