import Foundation
import IOKit.pwr_mgt

/// Keep Mac Awake: holds a display-sleep assertion (which also keeps the system awake) until
/// switched off or the chosen duration runs out. macOS drops the assertion if MyNotch quits.
@Observable
final class KeepAwake {
    static let shared = KeepAwake()

    private(set) var until: Date?          // nil = off, .distantFuture = until turned off
    var isOn: Bool { until != nil }

    @ObservationIgnored private var assertion: IOPMAssertionID = 0
    @ObservationIgnored private var timer: Timer?

    func turnOn(for duration: TimeInterval?) {
        if assertion == 0 {
            let r = IOPMAssertionCreateWithName(kIOPMAssertionTypePreventUserIdleDisplaySleep as CFString,
                                                IOPMAssertionLevel(kIOPMAssertionLevelOn),
                                                "MyNotch: Keep Mac Awake" as CFString, &assertion)
            guard r == kIOReturnSuccess else { assertion = 0; return }
        }
        timer?.invalidate(); timer = nil
        if let duration {
            until = Date().addingTimeInterval(duration)
            timer = Timer.scheduledTimer(withTimeInterval: duration, repeats: false) { [weak self] _ in self?.turnOff() }
        } else {
            until = .distantFuture
        }
    }

    func turnOff() {
        timer?.invalidate(); timer = nil
        if assertion != 0 { IOPMAssertionRelease(assertion); assertion = 0 }
        until = nil
    }
}
