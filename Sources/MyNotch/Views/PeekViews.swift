import SwiftUI
import AppKit

// Alerts live in the notch's own row: glyph and name left of the camera, outcome right of it.
// The notch never gets taller on its own; hovering adds one line of detail.

/// Shared by the view and `NotchViewModel.peekSize`, which has to size the notch before layout.
enum PeekMetrics {
    static let glyph: CGFloat = 18
    static let edge: CGFloat = 14          // outer padding of each wing
    static let camera: CGFloat = 8         // breathing room next to the camera housing
    static let gap: CGFloat = 7
    static let detailHeight: CGFloat = 26
    static let maxWing: CGFloat = 176

    static let leadFont = NSFont.systemFont(ofSize: 12.5, weight: .semibold)
    static let trailFont = NSFont.monospacedDigitSystemFont(ofSize: 12, weight: .medium)
    static let detailFont = NSFont.systemFont(ofSize: 11.5, weight: .medium)

    static func width(_ s: String?, _ font: NSFont) -> CGFloat {
        guard let s, !s.isEmpty else { return 0 }
        return ceil((s as NSString).size(withAttributes: [.font: font]).width) + 1
    }

    /// The camera is centred, so both wings take the width of the wider one.
    static func size(_ p: Peek, notch: CGSize, expanded: Bool) -> CGSize {
        let lead = p.lead.map { gap + width($0, leadFont) } ?? 0
        let left = edge + glyph + lead + camera
        let right = camera + width(p.label, trailFont) + edge
        var w = notch.width + 2 * min(maxWing, max(left, right))
        guard expanded, let d = p.detail else { return CGSize(width: w, height: notch.height) }
        w = min(max(w, width(d, detailFont) + 2 * edge + 8), 520)
        return CGSize(width: w, height: notch.height + detailHeight)
    }
}

struct PeekView: View {
    var peek: Peek
    var notch: CGSize
    var expanded: Bool

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 0) {
                HStack(spacing: PeekMetrics.gap) {
                    PeekGlyph(peek: peek, size: PeekMetrics.glyph)
                    if let lead = peek.lead { Text(lead).font(Font(PeekMetrics.leadFont)).foregroundStyle(.white) }
                }
                .padding(.leading, PeekMetrics.edge)
                .frame(maxWidth: .infinity, alignment: .leading)
                Color.clear.frame(width: notch.width + 2 * PeekMetrics.camera)
                Text(peek.label)
                    .font(Font(PeekMetrics.trailFont))
                    .foregroundStyle(peek.style == .warning ? Color(hex: 0xFFCC1A) : peek.style == .error ? Color(hex: 0xFF6A5F) : .white.opacity(0.7))
                    .padding(.trailing, PeekMetrics.edge)
                    .frame(maxWidth: .infinity, alignment: .trailing)
            }
            .lineLimit(1)
            .frame(height: notch.height)
            if expanded, let d = peek.detail {
                Text(d).font(Font(PeekMetrics.detailFont)).foregroundStyle(Theme.secondary)
                    .lineLimit(1).truncationMode(.tail)
                    .padding(.horizontal, PeekMetrics.edge)
                    .padding(.bottom, 6)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .frame(height: PeekMetrics.detailHeight)
                    .transition(.opacity)
            }
        }
        .contentShape(Rectangle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel([peek.title, peek.subtitle].compactMap { $0 }.joined(separator: ", "))
        .animation(.spring(response: 0.35, dampingFraction: 0.85), value: expanded)
    }
}

// MARK: - Glyphs

/// Draws the alert's picture and plays its one-shot animation. With Reduce Motion it starts finished.
struct PeekGlyph: View {
    var peek: Peek
    var size: CGFloat
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var drawn = false

    var body: some View {
        picture
            .frame(width: size, height: size)
            .id(peek.id)
            .onAppear {
                if reduceMotion { drawn = true; return }
                withAnimation(.spring(response: 0.55, dampingFraction: 0.68).delay(0.16)) { drawn = true }
            }
    }

    @ViewBuilder private var picture: some View {
        switch peek.art {
        case .spark: SparkGlyph(color: peek.tint, on: drawn)
        case .prompt: PromptGlyph(color: peek.tint, on: drawn)
        case .toPhone, .onPhone: PhoneGlyph(picture: peek.image, color: peek.tint, arrived: peek.art == .onPhone, on: drawn, line: size * 0.075)
        case .water: WaterGlyph(on: drawn, still: reduceMotion, line: size * 0.075)
        case .symbol:
            if let img = peek.image {
                Image(nsImage: img).resizable().aspectRatio(contentMode: .fill)
                    .frame(width: size, height: size)
                    .clipShape(RoundedRectangle(cornerRadius: size * 0.25, style: .continuous))
            } else {
                Image(systemName: peek.symbol)
                    .font(.system(size: size * 0.78, weight: .semibold))
                    .foregroundStyle(peek.tint)
                    .scaleEffect(drawn ? 1 : 0.6)
                    .opacity(drawn ? 1 : 0)
            }
        }
    }
}

/// Claude: eight tapered rays that shoot out from the centre.
private struct SparkGlyph: View {
    var color: Color
    var on: Bool

    var body: some View {
        GeometryReader { g in
            let s = min(g.size.width, g.size.height)
            ZStack {
                ForEach(0..<8, id: \.self) { i in
                    let long = i.isMultiple(of: 2)
                    let len = s * (long ? 0.47 : 0.36)
                    Ray().fill(color)
                        .frame(width: s * 0.115, height: len)
                        .scaleEffect(x: 1, y: on ? 1 : 0.05, anchor: .bottom)
                        .offset(y: -len / 2)
                        .rotationEffect(.degrees(Double(i) * 45 + (on ? 0 : -50)))
                }
            }
            .frame(width: g.size.width, height: g.size.height)
        }
    }

    private struct Ray: Shape {
        func path(in r: CGRect) -> Path {
            // Narrow at the centre, round and full at the tip.
            var p = Path()
            let tip = r.width / 2
            p.move(to: CGPoint(x: r.midX - r.width * 0.2, y: r.maxY))
            p.addLine(to: CGPoint(x: r.minX, y: r.minY + tip))
            p.addArc(center: CGPoint(x: r.midX, y: r.minY + tip), radius: tip, startAngle: .degrees(180), endAngle: .degrees(0), clockwise: false)
            p.addLine(to: CGPoint(x: r.midX + r.width * 0.2, y: r.maxY))
            p.closeSubpath()
            return p
        }
    }
}

/// Codex: a terminal prompt that types itself.
private struct PromptGlyph: View {
    var color: Color
    var on: Bool

    var body: some View {
        GeometryReader { g in
            let s = min(g.size.width, g.size.height), line = s * 0.115
            ZStack(alignment: .topLeading) {
                Path { p in
                    p.move(to: CGPoint(x: s * 0.12, y: s * 0.22))
                    p.addLine(to: CGPoint(x: s * 0.42, y: s * 0.48))
                    p.addLine(to: CGPoint(x: s * 0.12, y: s * 0.74))
                }
                .trim(from: 0, to: on ? 1 : 0)
                .stroke(color, style: StrokeStyle(lineWidth: line, lineCap: .round, lineJoin: .round))
                Path { p in
                    p.move(to: CGPoint(x: s * 0.52, y: s * 0.74))
                    p.addLine(to: CGPoint(x: s * 0.9, y: s * 0.74))
                }
                .trim(from: 0, to: on ? 1 : 0)
                .stroke(Color.white.opacity(0.9), style: StrokeStyle(lineWidth: line, lineCap: .round))
                .opacity(on ? 1 : 0)
            }
        }
    }
}

/// A phone whose screen fills with what was sent: halfway while it's on its way, all of it once it's there.
private struct PhoneGlyph: View {
    var picture: NSImage?
    var color: Color
    var arrived: Bool
    var on: Bool
    var line: CGFloat

    var body: some View {
        GeometryReader { g in
            let h = g.size.height - line, w = (h * 0.6).rounded(), r = h * 0.17
            ZStack(alignment: .bottom) {
                Group {
                    if let picture { Image(nsImage: picture).resizable().aspectRatio(contentMode: .fill) }
                    else { LinearGradient(colors: [color.opacity(0.75), color], startPoint: .top, endPoint: .bottom) }
                }
                .frame(width: w, height: h)
                .clipped()
                .offset(y: arrived ? (on ? 0 : h * 0.5) : (on ? h * 0.5 : h))
            }
            .frame(width: w, height: h)
            .clipShape(RoundedRectangle(cornerRadius: r, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: r, style: .continuous).stroke(Color.white.opacity(0.9), lineWidth: line))
            .overlay(alignment: .top) { Capsule().fill(Color.white.opacity(0.9)).frame(width: w * 0.32, height: line).padding(.top, line * 1.3) }
            .position(x: g.size.width / 2, y: g.size.height / 2)
        }
    }
}

/// Water: a tumbler that fills up, sloshes, and settles.
private struct WaterGlyph: View {
    var on: Bool
    var still: Bool
    var line: CGFloat
    @State private var start = Date()
    private static let settle: TimeInterval = 2.4

    var body: some View {
        ZStack {
            TimelineView(.animation(minimumInterval: 1 / 60, paused: still)) { ctx in
                let t = ctx.date.timeIntervalSince(start)
                let calm = still ? 0 : max(0, 1 - t / Self.settle)
                ZStack {
                    WaveShape(level: on ? 0.70 : 0, phase: t * 5 + 1.8, swell: 0.075 * calm).fill(Color(hex: 0x2F7FE0))
                    WaveShape(level: on ? 0.66 : 0, phase: t * 6.5, swell: 0.06 * calm)
                        .fill(LinearGradient(colors: [Color(hex: 0x7FD4FF), Color(hex: 0x3FA2F7)], startPoint: .top, endPoint: .bottom))
                }
            }
            .clipShape(Tumbler(inset: 0.075))
            Tumbler(inset: 0).stroke(Color.white.opacity(0.88), style: StrokeStyle(lineWidth: line, lineCap: .round, lineJoin: .round))
        }
        .padding(.vertical, line / 2)
        .onAppear { start = Date() }
    }

    private struct Tumbler: Shape {
        var inset: CGFloat       // fraction of the width: the gap between glass and water
        func path(in r: CGRect) -> Path {
            let i = r.width * inset
            let top = r.width * 0.13 + i, foot = r.width * 0.23 + i, c = r.width * 0.09
            let bottom = r.maxY - i, y0 = r.minY
            var p = Path()
            p.move(to: CGPoint(x: r.minX + top, y: y0))
            p.addLine(to: CGPoint(x: r.minX + foot - c * 0.2, y: bottom - c))
            p.addQuadCurve(to: CGPoint(x: r.minX + foot + c, y: bottom), control: CGPoint(x: r.minX + foot, y: bottom))
            p.addLine(to: CGPoint(x: r.maxX - foot - c, y: bottom))
            p.addQuadCurve(to: CGPoint(x: r.maxX - foot + c * 0.2, y: bottom - c), control: CGPoint(x: r.maxX - foot, y: bottom))
            p.addLine(to: CGPoint(x: r.maxX - top, y: y0))
            return p
        }
    }

    private struct WaveShape: Shape {
        var level: CGFloat
        var phase: Double
        var swell: CGFloat
        var animatableData: CGFloat { get { level } set { level = newValue } }
        func path(in r: CGRect) -> Path {
            var p = Path()
            let y = r.maxY - r.height * level
            p.move(to: CGPoint(x: r.minX, y: r.maxY))
            for step in 0...20 {
                let x = CGFloat(step) / 20
                p.addLine(to: CGPoint(x: r.minX + r.width * x, y: y + r.height * swell * CGFloat(sin(Double(x) * .pi * 2 + phase))))
            }
            p.addLine(to: CGPoint(x: r.maxX, y: r.maxY))
            p.closeSubpath()
            return p
        }
    }
}
