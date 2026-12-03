//! Whether the default network is metered, as the operating system reports it.
//!
//! A [`Monitor`] re-queries on each change notification of the operating system and wakes
//! its waiters. There is no recurring timer: a wait that times out queries once more, in
//! case a notification was missed.

#[cfg(any(target_os = "linux", all(unix, test)))]
mod linux;
#[cfg(target_os = "macos")]
mod macos;
#[cfg(windows)]
mod windows;

// `self::`: a bare `windows` would also name the `windows` crate.
#[cfg(target_os = "linux")]
use self::linux as platform;
#[cfg(target_os = "macos")]
use self::macos as platform;
#[cfg(windows)]
use self::windows as platform;

use std::sync::{Arc, Condvar, Mutex, MutexGuard, PoisonError};
use std::time::{Duration, Instant};

#[cfg(not(any(target_os = "linux", target_os = "macos", windows)))]
mod platform {
    use crate::{Cost, Shared};
    use std::sync::Arc;

    pub(crate) fn query() -> Cost {
        Cost::Unknown
    }

    /// No change notifications here; waits time out and query again.
    pub(crate) struct Events;

    pub(crate) fn listen(_shared: &Arc<Shared>) -> Option<Events> {
        None
    }
}

/// Stable native bridge version.
pub const ABI_VERSION: u32 = 1;

/// The cost of the default network. The values are part of the bridge.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(i32)]
pub enum Cost {
    /// The operating system can't tell, or there is no network.
    Unknown = 0,
    /// Data is free to use.
    Unmetered = 1,
    /// Data is limited or charged.
    Metered = 2,
}

impl Cost {
    /// The cost of a bridge value; `None` for any other value.
    #[must_use]
    pub fn from_code(code: i32) -> Option<Self> {
        [Self::Unknown, Self::Unmetered, Self::Metered]
            .into_iter()
            .find(|cost| *cost as i32 == code)
    }
}

/// Queries the operating system. Blocks for a few seconds at most.
fn query() -> Cost {
    platform::query()
}

type Query = Box<dyn Fn() -> Cost + Send + Sync>;

#[derive(Default)]
struct State {
    /// `None` until the first query.
    cost: Option<Cost>,
    stopped: bool,
}

/// The latest cost, shared by a monitor, its waiters and its event source.
pub(crate) struct Shared {
    query: Query,
    /// Serializes query-and-publish, so an older answer never replaces a newer one.
    refresh: Mutex<()>,
    state: Mutex<State>,
    changed: Condvar,
}

impl Shared {
    fn new(query: Query) -> Self {
        Self {
            query,
            refresh: Mutex::new(()),
            state: Mutex::new(State::default()),
            changed: Condvar::new(),
        }
    }

    fn state(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(PoisonError::into_inner)
    }

    /// Queries the operating system and wakes the waiters if the cost changed.
    pub(crate) fn refresh(&self) -> Cost {
        let _refresh = self.refresh.lock().unwrap_or_else(PoisonError::into_inner);
        let cost = (self.query)();
        let mut state = self.state();
        if state.cost != Some(cost) {
            state.cost = Some(cost);
            self.changed.notify_all();
        }
        cost
    }

    fn stop(&self) {
        self.state().stopped = true;
        self.changed.notify_all();
    }

    fn wait(&self, last: Option<Cost>, timeout: Duration) -> Option<Cost> {
        // An overflowing deadline waits for a change or a stop only.
        let deadline = Instant::now().checked_add(timeout);
        let mut state = self.state();
        loop {
            if state.stopped {
                return None;
            }
            if let Some(cost) = state.cost
                && Some(cost) != last
            {
                return Some(cost);
            }
            state = match deadline {
                Some(deadline) => {
                    let remaining = deadline.saturating_duration_since(Instant::now());
                    if remaining.is_zero() {
                        break;
                    }
                    self.changed
                        .wait_timeout(state, remaining)
                        .unwrap_or_else(PoisonError::into_inner)
                        .0
                }
                None => self
                    .changed
                    .wait(state)
                    .unwrap_or_else(PoisonError::into_inner),
            };
        }
        drop(state);
        // Nothing changed in time: ask again, in case a notification was missed.
        let cost = self.refresh();
        (!self.state().stopped).then_some(cost)
    }
}

/// Watches the cost of the default network.
///
/// Each operating system notification queries again and wakes the waiters. Where the
/// platform can't subscribe, waits time out and query again.
pub struct Monitor {
    shared: Arc<Shared>,
    /// The platform's event source; dropping it ends its thread or subscription.
    events: Mutex<Option<platform::Events>>,
}

impl Monitor {
    /// Subscribes to change notifications, then queries the current cost.
    /// Blocks for a few seconds at most.
    #[must_use]
    pub fn start() -> Self {
        Self::with(Box::new(query), platform::listen)
    }

    fn with(query: Query, listen: fn(&Arc<Shared>) -> Option<platform::Events>) -> Self {
        let shared = Arc::new(Shared::new(query));
        // No change before the subscription is lost: macOS subscribes before this query,
        // and the event threads query again once they have subscribed.
        let events = listen(&shared);
        shared.refresh();
        Self {
            shared,
            events: Mutex::new(events),
        }
    }

    /// Returns the cost as soon as it differs from `last`, or at once when `last` is `None`.
    ///
    /// After `timeout` without a change, queries once more and returns that answer, even if
    /// it equals `last`. Returns `None` once the monitor is stopped.
    #[must_use]
    pub fn wait(&self, last: Option<Cost>, timeout: Duration) -> Option<Cost> {
        self.shared.wait(last, timeout)
    }

    /// Wakes every waiter and ends the event source, without waiting for it. Idempotent.
    pub fn stop(&self) {
        self.shared.stop();
        let events = self
            .events
            .lock()
            .unwrap_or_else(PoisonError::into_inner)
            .take();
        drop(events);
    }
}

impl Drop for Monitor {
    fn drop(&mut self) {
        self.stop();
    }
}

/// Maps the `GetMetered` answer of the XDG network monitor portal.
#[cfg(any(target_os = "linux", test))]
fn portal_cost(metered: bool) -> Cost {
    if metered {
        Cost::Metered
    } else {
        Cost::Unmetered
    }
}

/// Maps NetworkManager's `NMMetered`: 1 yes, 2 no, 3 guessed yes, 4 guessed no.
#[cfg(any(target_os = "linux", test))]
fn network_manager_cost(metered: u32) -> Cost {
    match metered {
        1 | 3 => Cost::Metered,
        2 | 4 => Cost::Unmetered,
        _ => Cost::Unknown,
    }
}

/// Network List Manager `NLM_CONNECTION_COST` flags.
#[cfg(any(windows, test))]
mod connection_cost {
    pub(crate) const UNRESTRICTED: u32 = 0x1;
    pub(crate) const FIXED: u32 = 0x2;
    pub(crate) const VARIABLE: u32 = 0x4;
    pub(crate) const OVER_DATA_LIMIT: u32 = 0x1_0000;
    pub(crate) const ROAMING: u32 = 0x4_0000;
}

/// Maps a Network List Manager `NLM_CONNECTION_COST`. Roaming or a passed data limit costs
/// money whatever the plan type says.
#[cfg(any(windows, test))]
fn windows_cost(cost: u32) -> Cost {
    use connection_cost::{FIXED, OVER_DATA_LIMIT, ROAMING, UNRESTRICTED, VARIABLE};
    if cost & (FIXED | VARIABLE | OVER_DATA_LIMIT | ROAMING) != 0 {
        Cost::Metered
    } else if cost & UNRESTRICTED != 0 {
        Cost::Unmetered
    } else {
        Cost::Unknown
    }
}

/// Maps a Network.framework path. A path that can't carry traffic says nothing about cost.
#[cfg(any(target_os = "macos", test))]
fn apple_cost(satisfied: bool, expensive: bool, constrained: bool) -> Cost {
    if !satisfied {
        Cost::Unknown
    } else if expensive || constrained {
        Cost::Metered
    } else {
        Cost::Unmetered
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicI32, AtomicUsize, Ordering};
    use std::thread;

    const LONG: Duration = Duration::from_secs(30);

    /// A monitor without events whose query answers `cost` and counts the calls.
    fn fake(cost: Cost) -> (Monitor, Arc<AtomicI32>, Arc<AtomicUsize>) {
        let answer = Arc::new(AtomicI32::new(cost as i32));
        let queries = Arc::new(AtomicUsize::new(0));
        let query = {
            let answer = answer.clone();
            let queries = queries.clone();
            Box::new(move || {
                queries.fetch_add(1, Ordering::SeqCst);
                Cost::from_code(answer.load(Ordering::SeqCst)).unwrap_or(Cost::Unknown)
            })
        };
        (Monitor::with(query, |_| None), answer, queries)
    }

    #[test]
    fn bridge_values_are_stable() {
        assert_eq!(Cost::Unknown as i32, 0);
        assert_eq!(Cost::Unmetered as i32, 1);
        assert_eq!(Cost::Metered as i32, 2);
        for code in 0..=2 {
            assert_eq!(Cost::from_code(code).map(|cost| cost as i32), Some(code));
        }
        assert_eq!(Cost::from_code(-1), None);
        assert_eq!(Cost::from_code(3), None);
    }

    #[test]
    fn a_new_monitor_answers_at_once() {
        let (monitor, _, queries) = fake(Cost::Metered);
        assert_eq!(queries.load(Ordering::SeqCst), 1);
        assert_eq!(monitor.wait(None, LONG), Some(Cost::Metered));
        assert_eq!(monitor.wait(Some(Cost::Unknown), LONG), Some(Cost::Metered));
        assert_eq!(queries.load(Ordering::SeqCst), 1);
    }

    #[test]
    fn a_change_wakes_a_waiter() {
        let (monitor, answer, _) = fake(Cost::Unmetered);
        thread::scope(|scope| {
            let waiter = scope.spawn(|| {
                let started = Instant::now();
                (monitor.wait(Some(Cost::Unmetered), LONG), started.elapsed())
            });
            thread::sleep(Duration::from_millis(50));
            answer.store(Cost::Metered as i32, Ordering::SeqCst);
            // What an event source does on a notification.
            monitor.shared.refresh();
            let (cost, elapsed) = waiter.join().unwrap();
            assert_eq!(cost, Some(Cost::Metered));
            assert!(elapsed < LONG / 2, "{elapsed:?}");
        });
    }

    #[test]
    fn stop_wakes_every_waiter() {
        let (monitor, _, _) = fake(Cost::Unmetered);
        thread::scope(|scope| {
            let waiters: Vec<_> = (0..2)
                .map(|_| scope.spawn(|| monitor.wait(Some(Cost::Unmetered), LONG)))
                .collect();
            thread::sleep(Duration::from_millis(50));
            let stopped = Instant::now();
            monitor.stop();
            for waiter in waiters {
                assert_eq!(waiter.join().unwrap(), None);
            }
            assert!(stopped.elapsed() < Duration::from_secs(1));
        });
        assert_eq!(monitor.wait(None, LONG), None);
        monitor.stop();
    }

    #[test]
    fn a_timeout_queries_again() {
        let (monitor, answer, queries) = fake(Cost::Unmetered);
        let timeout = Duration::from_millis(20);
        assert_eq!(
            monitor.wait(Some(Cost::Unmetered), timeout),
            Some(Cost::Unmetered)
        );
        assert_eq!(queries.load(Ordering::SeqCst), 2);
        // A missed notification shows up on the next timeout.
        answer.store(Cost::Metered as i32, Ordering::SeqCst);
        assert_eq!(
            monitor.wait(Some(Cost::Unmetered), timeout),
            Some(Cost::Metered)
        );
        assert_eq!(
            monitor.wait(Some(Cost::Unmetered), LONG),
            Some(Cost::Metered)
        );
    }

    #[test]
    fn an_endless_timeout_still_wakes() {
        let (monitor, _, _) = fake(Cost::Unmetered);
        thread::scope(|scope| {
            let waiter = scope.spawn(|| monitor.wait(Some(Cost::Unmetered), Duration::MAX));
            thread::sleep(Duration::from_millis(50));
            monitor.stop();
            assert_eq!(waiter.join().unwrap(), None);
        });
    }

    #[test]
    fn the_real_monitor_answers_and_stops() {
        let monitor = Monitor::start();
        assert!(monitor.wait(None, Duration::ZERO).is_some());
        let stopped = Instant::now();
        monitor.stop();
        assert_eq!(monitor.wait(None, LONG), None);
        drop(monitor);
        assert!(stopped.elapsed() < Duration::from_secs(1));
    }

    #[test]
    fn portal_answer_is_the_cost() {
        assert_eq!(portal_cost(true), Cost::Metered);
        assert_eq!(portal_cost(false), Cost::Unmetered);
    }

    #[test]
    fn network_manager_guesses_count() {
        assert_eq!(network_manager_cost(0), Cost::Unknown);
        assert_eq!(network_manager_cost(1), Cost::Metered);
        assert_eq!(network_manager_cost(2), Cost::Unmetered);
        assert_eq!(network_manager_cost(3), Cost::Metered);
        assert_eq!(network_manager_cost(4), Cost::Unmetered);
        assert_eq!(network_manager_cost(5), Cost::Unknown);
    }

    #[test]
    fn windows_plan_type_decides_without_roaming_or_limit() {
        assert_eq!(windows_cost(0x0), Cost::Unknown);
        assert_eq!(windows_cost(0x1), Cost::Unmetered);
        assert_eq!(windows_cost(0x2), Cost::Metered);
        assert_eq!(windows_cost(0x4), Cost::Metered);
    }

    #[test]
    fn windows_roaming_or_passed_limit_is_metered() {
        for plan in [0x0, 0x1, 0x2, 0x4] {
            assert_eq!(windows_cost(plan | 0x4_0000), Cost::Metered);
            assert_eq!(windows_cost(plan | 0x1_0000), Cost::Metered);
        }
    }

    #[test]
    fn windows_congestion_or_an_approaching_limit_changes_nothing() {
        assert_eq!(windows_cost(0x1 | 0x2_0000 | 0x8_0000), Cost::Unmetered);
        assert_eq!(windows_cost(0x2_0000 | 0x8_0000), Cost::Unknown);
    }

    #[test]
    fn apple_unsatisfied_path_is_unknown() {
        assert_eq!(apple_cost(false, false, false), Cost::Unknown);
        assert_eq!(apple_cost(false, true, true), Cost::Unknown);
    }

    #[test]
    fn apple_expensive_or_constrained_path_is_metered() {
        assert_eq!(apple_cost(true, false, false), Cost::Unmetered);
        assert_eq!(apple_cost(true, true, false), Cost::Metered);
        assert_eq!(apple_cost(true, false, true), Cost::Metered);
        assert_eq!(apple_cost(true, true, true), Cost::Metered);
    }
}
