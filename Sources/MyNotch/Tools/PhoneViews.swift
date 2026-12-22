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
        .buttonStyle(.plain).help(label).accessibilityLabel(label)
    }
}

// MARK: - Phone tool

struct PhoneView: View {
    let vm: NotchViewModel
    private var link: PhoneLink { .shared }
    @State var showApps = false
    @State private var showPairing = false

    var body: some View {
        if !link.isPaired || showPairing {
            PhonePairing(canCancel: link.isPaired) { showPairing = false }
                .onChange(of: link.lastContact) { _, _ in if link.isPaired { showPairing = false } }
        } else {
            VStack(spacing: 8) {
                header
                if showApps { PhoneAppRules() } else { list }
            }
        }
    }

    private var header: some View {
        HStack(spacing: 8) {
            Circle().fill(link.connected ? Color.callGreen : Theme.tertiary).frame(width: 7, height: 7)
            Text(link.deviceName ?? "Phone").font(.system(size: 13, weight: .semibold)).lineLimit(1)
            Text(status).font(.system(size: 11)).foregroundStyle(Theme.secondary).lineLimit(1)
            Spacer()
            if !showApps && !link.notes.isEmpty { PillButton(title: "Clear all") { link.dismissAll() }.help("Also clears them on the phone") }
            PillButton(title: showApps ? "Done" : "Apps", symbol: showApps ? nil : "slider.horizontal.3") { withAnimation(.easeInOut(duration: 0.15)) { showApps.toggle() } }
            Menu {
                Toggle("Alert me in the notch", isOn: Binding(get: { link.alertsOn }, set: { link.alertsOn = $0 }))
                Toggle("Show message text in alerts", isOn: Binding(get: { link.showText }, set: { link.showText = $0 }))
                Divider()
                Button("Show pairing code") { showPairing = true }
                Button("Forget this phone") { link.unpair() }
            } label: { Image(systemName: "ellipsis").font(.system(size: 12, weight: .bold)).frame(width: 26, height: 24).contentShape(Rectangle()) }
            .menuStyle(.button).buttonStyle(.plain).menuIndicator(.hidden).fixedSize().help("Phone options").accessibilityLabel("Phone options")
        }
        .frame(height: 26)
    }

    private var status: String {
        guard link.connected else { return "Last heard from \(Fmt.ago(link.lastContact))" }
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
    @State private var sent = false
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
                    Text(sent ? "Sent" : Fmt.ago(note.time)).font(.system(size: 11)).monospacedDigit()
                        .foregroundStyle(sent ? Color.callGreen : Theme.tertiary)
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
    }

    private var controls: some View {
        HStack(spacing: 0) {
            if canReply { IconButton(symbol: "arrowshape.turn.up.left.fill", size: 11, help: "Reply") { start() } }
            Menu {
                ForEach(note.actions.filter { !$0.isReply }, id: \.index) { a in Button(a.title) { link.perform(a, on: note) } }
                if note.actions.contains(where: { !$0.isReply }) { Divider() }
                rulePicker
            } label: { Image(systemName: "ellipsis").font(.system(size: 11, weight: .bold)).foregroundStyle(Theme.secondary).frame(width: 26, height: 24).contentShape(Rectangle()) }
            .menuStyle(.button).buttonStyle(.plain).menuIndicator(.hidden).fixedSize().accessibilityLabel("More")
            IconButton(symbol: "xmark", size: 11, help: "Dismiss here and on the phone") { link.dismiss(note) }
        }
    }

    private var rulePicker: some View {
        Picker(note.app, selection: Binding(get: { link.rule(note.pkg) }, set: { link.setRule($0, for: note.pkg) })) {
            ForEach(PhoneLink.Rule.allCases) { Text($0.title).tag($0) }
        }
        .pickerStyle(.inline)
    }

    private func start() {
        replying = true; sent = false
        vm.holdOpen = true
        vm.takeKeyboard()
        DispatchQueue.main.async { focused = true }
    }
    private func stop() { replying = false; text = ""; vm.holdOpen = false }
    private func sendReply() {
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        link.reply(text, to: note)
        stop(); sent = true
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
                Text("Automatic alerts you for messages, missed calls and reminders, and just lists the rest.")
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
                                .labelsHidden().controlSize(.small).fixedSize().accessibilityLabel("\(name) notifications")
                            }
                            .frame(height: 28)
                        }
                    }
                }
            }
        }
    }
}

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
            VStack(alignment: .leading, spacing: 8) {
                Text("See your phone's calls and messages here").font(.system(size: 14, weight: .semibold))
                step(1, "Scan with your Android phone's camera.")
                step(2, "Install MyNotch for Android from the page that opens.")
                step(3, "Go back to that page and tap Connect.")
                Text("Works while the phone is on Do Not Disturb. Calls and messages go straight from the phone to this Mac, encrypted.")
                    .font(.system(size: 11)).foregroundStyle(Theme.secondary).fixedSize(horizontal: false, vertical: true).padding(.top, 2)
                if let e = drop.error { Text(e).font(.system(size: 11)).foregroundStyle(Color.callRed) }
                if canCancel { PillButton(title: "Done", action: cancel) }
            }
            .frame(maxWidth: 380, alignment: .leading)
            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .onAppear { if !drop.running { drop.start() } }
    }

    private func step(_ n: Int, _ t: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Text("\(n)").font(.system(size: 12, weight: .bold)).monospacedDigit().foregroundStyle(Theme.secondary).frame(width: 10)
            Text(t).font(.system(size: 12)).foregroundStyle(.white.opacity(0.9))
        }
    }
}
