import SwiftUI

/// Only the countdown reads the clock, so a tick leaves the current prompt and its rows alone.
@MainActor
@Observable
final class ShareClock {
    var seconds = 0
}

struct LiveShareCountdown: View {
    let clock: ShareClock

    var body: some View {
        ShareCountdown(seconds: clock.seconds)
    }
}
