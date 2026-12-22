import SwiftUI

/// The words, line by line with the song. Click a line to jump to it; scroll and it lets you read.
struct LyricsPane: View {
    var state: LyricsService.State

    var body: some View {
        Group {
            switch state {
            case .synced(let lines): SyncedLyrics(lines: lines)
            case .plain(let text):
                ScrollView(.vertical, showsIndicators: false) {
                    Text(text).font(.system(size: 13, weight: .medium)).lineSpacing(5).foregroundStyle(.white.opacity(0.8)).textSelection(.enabled)
                        .frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, 18)
                }
            default: EmptyView()
            }
        }
        .mask(LinearGradient(stops: [.init(color: .clear, location: 0), .init(color: .black, location: 0.2), .init(color: .black, location: 0.8), .init(color: .clear, location: 1)],
                             startPoint: .top, endPoint: .bottom))
    }
}

private struct SyncedLyrics: View {
    var lines: [LyricsService.Line]
    private var np: NowPlayingService { .shared }
    @State private var current = -1
    @State private var placed = false
    /// You scrolled somewhere else; it comes back when you stop.
    @State private var away = false
    @Environment(\.accessibilityReduceMotion) private var still
    /// Light up a touch early: the eye needs a moment to find the line.
    private static let lead = 0.2
    /// Whatever can move the song's position. Any change starts the follower afresh.
    private struct Clock: Equatable { var at: Date, elapsed: Double, playing: Bool, lines: [LyricsService.Line] }

    var body: some View {
        GeometryReader { g in
            ScrollViewReader { scroll in
                ScrollView(.vertical, showsIndicators: false) {
                    VStack(alignment: .leading, spacing: 2) { ForEach(lines) { row($0) } }
                        .padding(.vertical, g.size.height / 2 - 14)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .scrollDisabled(!placed)
                .task(id: Clock(at: np.timestamp, elapsed: np.elapsed, playing: np.isPlaying, lines: lines)) { await follow(scroll) }
            }
        }
    }

    /// Sleeps until the next line is due instead of checking the clock all the time.
    private func follow(_ scroll: ScrollViewProxy) async {
        if !placed { await place(scroll) }
        while !Task.isCancelled {
            let (i, now) = line()
            let reading = Date().timeIntervalSince(MouseMonitor.lastScroll) < 3
            if i != current || (away && !reading) {
                withAnimation(still ? nil : .spring(response: 0.5, dampingFraction: 0.86)) {
                    current = i
                    if !reading { scroll.scrollTo(max(0, i), anchor: .center) }
                }
            }
            away = reading
            let next = np.isPlaying && i + 1 < lines.count ? (lines[i + 1].at - now) / max(np.rate, 1) : .infinity
            guard next.isFinite || away else { return }
            try? await Task.sleep(for: .seconds(min(away ? 1 : 5, max(0.05, next))))
        }
    }

    /// Opens at the line being sung, whatever happened just before. The swipe that opened the notch
    /// keeps rolling for a moment, so scrolling waits until it's over.
    private func place(_ scroll: ScrollViewProxy) async {
        let start = Date()
        repeat {
            current = line().index
            scroll.scrollTo(max(0, current), anchor: .center)
            try? await Task.sleep(for: .milliseconds(100))
            if Task.isCancelled { return }
        } while -start.timeIntervalSinceNow < 0.5 || (-MouseMonitor.lastScroll.timeIntervalSinceNow < 0.15 && -start.timeIntervalSinceNow < 2.5)
        MouseMonitor.lastScroll = .distantPast
        placed = true
    }

    private func line() -> (index: Int, now: Double) {
        let now = np.position() + Self.lead
        return (lines.lastIndex { $0.at <= now } ?? -1, now)
    }

    private func row(_ l: LyricsService.Line) -> some View {
        let on = l.id == current
        return Button { np.seek(to: l.at) } label: {
            Group {
                if l.text.isEmpty { Gap(from: l.at, to: l.id + 1 < lines.count ? lines[l.id + 1].at : np.duration, on: on) }
                else {
                    Text(l.text).font(.system(size: 16, weight: .bold)).multilineTextAlignment(.leading).fixedSize(horizontal: false, vertical: true)
                        .foregroundStyle(.white.opacity(on ? 1 : l.id < current ? 0.26 : 0.4))
                }
            }
            .scaleEffect(on ? 1 : 0.94, anchor: .leading)
            .padding(.vertical, 4).frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
        }
        .buttonStyle(.tap).id(l.id)
        .accessibilityLabel(l.text.isEmpty ? "Instrumental" : l.text).accessibilityHint("Jumps to this line").accessibilityAddTraits(on ? .isSelected : [])
    }

    /// Nobody sings: three dots fill up until the words come back.
    private struct Gap: View {
        var from: Double, to: Double, on: Bool
        var body: some View {
            TimelineView(.animation(minimumInterval: 0.2, paused: !on || !NowPlayingService.shared.isPlaying)) { c in
                let done = on ? (NowPlayingService.shared.position(at: c.date) - from) / max(0.1, to - from) * 3 : 0
                HStack(spacing: 6) {
                    ForEach(0..<3, id: \.self) { i in Circle().fill(.white.opacity(0.22 + 0.78 * min(1, max(0, done - Double(i))))).frame(width: 7, height: 7) }
                }
                .frame(height: 19)
            }
        }
    }
}
