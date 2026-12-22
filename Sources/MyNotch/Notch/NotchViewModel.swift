import AppKit
import SwiftUI
import Observation

/// What the closed notch shows in its "wings".
enum LiveActivity: Equatable {
    case none, media, agent, timer, charging, hud, ticker, usage, call

    var wing: CGFloat {
        switch self {
        case .none: 0
        case .media: 20
        case .agent: 36
        case .timer: 48
        case .charging: 38
        case .hud: 60
        case .ticker: 130
        case .usage: 34
        case .call: CallRow.wing
        }
    }
}

@Observable
final class NotchViewModel {
    enum State { case closed, open }

    var geometry: NotchGeometry
    var state: State = .closed
    var hovering = false
    var pinned = false
    var dropTargeted = false
    var fileDragging = false
    /// Which drop zone (0 Shelf, 1 Convert, 2 AirDrop) the pointer is over while dragging files.
    var dragZone: Int?
    /// Shelf, Convert, AirDrop, and Phone once one is paired.
    static var dropZones: Int { PhoneLink.shared.isPaired ? 4 : 3 }
    /// Set while another app is full screen. A phone call still shows: missing it is worse.
    var hiddenByFullscreen = false
    var hidden: Bool { hiddenByFullscreen && PhoneLink.shared.call == nil }
    /// Keeps the notch open while typing (quick jot) even if the pointer wanders off.
    var holdOpen = false
    var currentTool: ToolKind

    @ObservationIgnored weak var panel: NotchPanel?
    @ObservationIgnored private var openWork: DispatchWorkItem?
    @ObservationIgnored private var closeWork: DispatchWorkItem?
    @ObservationIgnored weak var mouse: MouseMonitor?
    @ObservationIgnored private var openedByDrag = false
    @ObservationIgnored private var dragStartedInside = false
    @ObservationIgnored private var pointerInside = false

    private var settings: AppSettings { .shared }

    init(geometry: NotchGeometry) {
        self.geometry = geometry
        let s = AppSettings.shared
        currentTool = s.rememberLastTool ? s.lastTool : s.defaultTool
        if !s.visibleTools.contains(currentTool) { currentTool = s.visibleTools.first ?? .home }
    }

    var isOpen: Bool { state == .open }
    var isDragging: Bool { mouse?.contentDragActive ?? false }

    // MARK: Sizes

    var notchSize: CGSize { geometry.notchSize }
    var headerHeight: CGFloat { max(geometry.notchSize.height, 30) }

    var openSize: CGSize {
        CGSize(width: settings.panelSize.width,
               height: headerHeight + settings.panelSize.contentHeight + (PreviewCenter.shared.active || InlineSearch.shared.url != nil ? PreviewCenter.extraHeight : 0))
    }

    var activity: LiveActivity {
        if PhoneLink.shared.call != nil { return .call }
        if HUDService.shared.current != nil { return .hud }
        if settings.liveCharging, SystemStats.shared.chargingBanner { return .charging }
        if settings.liveTimer, TimerEngine.shared.primary != nil { return .timer }
        if settings.liveAI, let a = AIUsageCenter.shared.agentActivity, a.isWaiting || settings.liveAIWorking { return .agent }
        if settings.liveMedia, NowPlayingService.shared.isPlaying { return .media }
        if settings.tickerEnabled, !settings.tickerText.isEmpty { return .ticker }
        if settings.alwaysShowUsage, AIUsageCenter.shared.claude.limits?.session != nil { return .usage }
        return .none
    }

    var closedSize: CGSize {
        let a = activity
        var w = notchSize.width + a.wing * 2
        var h = notchSize.height
        if hovering && a == .none {
            w += 14
            h += 3
        } else if hovering {
            w += 8
        }
        return CGSize(width: w, height: h)
    }

    var peek: Peek? {
        guard !isOpen, !hidden, PhoneLink.shared.call?.state != .ringing else { return nil }   // nothing covers a ringing call
        return PeekCenter.shared.current
    }

    /// Alerts stay in the notch's own row and only grow sideways; hovering adds one line of detail.
    var peekSize: CGSize {
        guard let peek = PeekCenter.shared.current else { return closedSize }
        return PeekMetrics.size(peek, notch: notchSize, expanded: hovering)
    }

    var shapeSize: CGSize {
        if isOpen { return openSize }
        if peek != nil { return peekSize }
        return closedSize
    }

    var topRadius: CGFloat { isOpen ? 12 : 6 }
    var bottomRadius: CGFloat { isOpen ? 26 : (peek != nil ? (hovering ? 18 : 12) : (activity == .none ? 10 : 12)) }

    // MARK: Screen-space hit testing

    private func rect(for size: CGSize) -> CGRect {
        CGRect(x: geometry.screenFrame.midX - size.width / 2,
               y: geometry.screenFrame.maxY - size.height,
               width: size.width, height: size.height)
    }

    var closedHotRect: CGRect {
        let r = rect(for: peek != nil ? peekSize : closedSize)
        // Generous above (pointer can't go higher anyway) and a little below/aside.
        return CGRect(x: r.minX - 6, y: r.minY - 6, width: r.width + 12, height: r.height + 12)
    }

    var openRect: CGRect { rect(for: openSize).insetBy(dx: -2, dy: -2) }

    var dragCaptureRect: CGRect {
        let r = rect(for: closedSize)
        return CGRect(x: r.minX - 90, y: r.minY - 70, width: r.width + 180, height: r.height + 80)
    }

    // MARK: Mouse

    func handle(_ kind: MouseKind, at p: CGPoint) {
        if hidden {             // full screen, and a call just ended: get out of the way of the clicks
            if isOpen { close() }
            hovering = false
            return updateMouseCapture(p)
        }
        guard geometry.screenFrame.insetBy(dx: -1, dy: -1).contains(p) || isOpen || hovering else {
            return
        }
        let inClosed = closedHotRect.contains(p)
        let inOpen = isOpen && openRect.contains(p)

        switch kind {
        case .moved:
            updateHover(inClosed: inClosed, inOpen: inOpen)
            // After AppKit has had its say about this move.
            if inOpen { DispatchQueue.main.async { [weak self] in if self?.isOpen == true { Pointer.moved(in: self?.panel) } } }
            else if pointerInside { Pointer.left() }
            pointerInside = inOpen
        case .dragged:
            if isDragging && !dragStartedInside {
                if !fileDragging && (isOpen || dragCaptureRect.contains(p)) { fileDragging = true }
                let zone: Int? = (isOpen && openRect.contains(p)) ? min(Self.dropZones - 1, max(0, Int((p.x - openRect.minX) / (openRect.width / CGFloat(Self.dropZones))))) : nil
                if zone != dragZone { withAnimation(.spring(response: 0.25, dampingFraction: 0.75)) { dragZone = zone } }
                if !isOpen && dragCaptureRect.contains(p) {
                    openedByDrag = true
                    open(animated: true)
                } else if isOpen && !inOpen && openedByDrag {
                    scheduleClose(after: 0.2)
                } else if inOpen {
                    cancelClose()
                }
            }
        case .down:
            dragStartedInside = isOpen ? inOpen : inClosed
            if isOpen && !inOpen && !pinned {
                close()
            } else if !isOpen && inClosed {
                if peek == nil, let call = PhoneLink.shared.call {
                    // The buttons only just appeared (or Hang up replaced Answer): this click was meant for something else.
                    if -call.since.timeIntervalSinceNow < 0.8 { break }
                    switch CallRow.button(at: closedHotRect.maxX - 6 - p.x, ringing: call.state == .ringing) {
                    case .accept: PhoneLink.shared.answer()
                    case .decline: PhoneLink.shared.declineOrHangUp()
                    case nil: open(tool: .phone)
                    }
                    break
                }
                // Clicking always opens (in hover mode it just skips the delay).
                if let peek, let tool = peek.tool {
                    PeekCenter.shared.dismiss()
                    open(tool: tool)
                } else {
                    open()
                }
            }
        case .up:
            if fileDragging {
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { [weak self] in self?.fileDragging = false; self?.dragZone = nil }
            }
            if openedByDrag {
                openedByDrag = false
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) { [weak self] in
                    guard let self, self.isOpen, !self.pinned else { return }
                    if !self.openRect.contains(NSEvent.mouseLocation) { self.close() }
                }
            }
        case let .scroll(dy, inverted):
            guard settings.scrollToOpen, abs(dy) > 3 else { break }
            let fingersDown = inverted ? dy > 0 : dy < 0
            if !isOpen && inClosed && fingersDown {
                open()
            } else if isOpen && !fingersDown {
                // Swipe up on the header row closes.
                let header = CGRect(x: openRect.minX, y: openRect.maxY - headerHeight - 4,
                                    width: openRect.width, height: headerHeight + 4)
                if header.contains(p) { close() }
            }
        }
        updateMouseCapture(p)
    }

    private func updateHover(inClosed: Bool, inOpen: Bool) {
        if isOpen {
            if inOpen { cancelClose() }
            else if !pinned && !holdOpen && !isDragging { scheduleClose(after: settings.closeDelay) }
            return
        }
        if inClosed != hovering {
            withAnimation(.spring(response: 0.3, dampingFraction: 0.7)) { hovering = inClosed }
        }
        if inClosed && settings.openTrigger == .hover && peek == nil && activity != .call {   // hovering an alert expands it; a call keeps its buttons
            scheduleOpen()
        } else if !inClosed {
            cancelOpen()
        }
    }

    func callChanged() {
        if hidden, isOpen { close() }
        updateMouseCapture()
    }

    func updateMouseCapture(_ p: CGPoint = NSEvent.mouseLocation) {
        guard let panel else { return }
        let capture = !hidden && (closedHotRect.contains(p) || (isOpen && openRect.contains(p)) || (isOpen && isDragging))
        if panel.ignoresMouseEvents == capture { panel.ignoresMouseEvents = !capture }
    }

    // MARK: Open / close

    private func scheduleOpen() {
        guard openWork == nil else { return }
        let w = DispatchWorkItem { [weak self] in
            guard let self else { return }
            self.openWork = nil
            if self.closedHotRect.contains(NSEvent.mouseLocation) { self.open() }
        }
        openWork = w
        DispatchQueue.main.asyncAfter(deadline: .now() + max(0.01, settings.hoverDelay), execute: w)
    }

    private func cancelOpen() {
        openWork?.cancel()
        openWork = nil
    }

    private func scheduleClose(after delay: TimeInterval) {
        guard closeWork == nil else { return }
        let w = DispatchWorkItem { [weak self] in
            guard let self else { return }
            self.closeWork = nil
            let p = NSEvent.mouseLocation
            if !self.openRect.contains(p) && !self.pinned && !self.holdOpen { self.close() }
        }
        closeWork = w
        DispatchQueue.main.asyncAfter(deadline: .now() + delay, execute: w)
    }

    private func cancelClose() {
        closeWork?.cancel()
        closeWork = nil
    }

    func open(tool: ToolKind? = nil, animated: Bool = true) {
        cancelOpen()
        cancelClose()
        if let tool, settings.visibleTools.contains(tool) || tool == .shelf { select(tool) }
        guard !isOpen else { return }
        Haptics.tap()
        panel?.allowsKey = true
        withAnimation(animated ? .spring(response: 0.42, dampingFraction: 0.8) : nil) {
            state = .open
            hovering = false
        }
        updateMouseCapture()
    }

    func close() {
        cancelOpen()
        cancelClose()
        guard isOpen else { return }
        let wasKey = panel?.isKeyWindow ?? false
        if pointerInside { pointerInside = false; Pointer.left() }
        holdOpen = false
        pinned = false
        if PreviewCenter.shared.active { PreviewCenter.shared.close() }
        InlineSearch.shared.close()
        withAnimation(.spring(response: 0.36, dampingFraction: 0.95)) {
            state = .closed
            hovering = false
            dropTargeted = false
        }
        panel?.allowsKey = false
        if wasKey, let panel {
            // Hand keyboard focus back to whatever the user was working in.
            panel.resignKey()
            NSWorkspace.shared.frontmostApplication?.activate()
        }
        if !settings.rememberLastTool { currentTool = settings.defaultTool }
        updateMouseCapture()
    }

    func toggle() { isOpen ? close() : open() }

    /// Gives the (non-activating) panel keyboard focus without activating MyNotch,
    /// so typing goes to the notch while the app you were in stays frontmost.
    func takeKeyboard() {
        guard let panel else { return }
        panel.allowsKey = true
        panel.makeKey()
    }

    func select(_ tool: ToolKind) {
        guard tool != currentTool else { return }
        if PreviewCenter.shared.active { PreviewCenter.shared.close() }
        InlineSearch.shared.close()
        withAnimation(.easeInOut(duration: 0.18)) { currentTool = tool }
        settings.lastTool = tool
    }
}
