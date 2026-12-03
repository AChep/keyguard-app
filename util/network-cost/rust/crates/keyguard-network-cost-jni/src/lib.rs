//! JNI adapter; the monitor and the operating system queries live in the shared core.
//!
//! Handles are never reused, so a stale or repeated close or wait finds nothing instead
//! of freed memory. A waiter holds its own reference while it blocks, so closing a handle
//! never frees a monitor that is still in use.
use jni::{
    EnvUnowned,
    objects::JObject,
    sys::{jint, jlong},
};
use keyguard_ffi::{PanicHook, SessionTag, SharedTable};
use keyguard_network_cost_core::{self as core, Cost, Monitor};
use std::sync::Arc;
use std::time::Duration;

/// Tests keep the default panic hook so CI logs show assertion details.
const PANIC_HOOK: PanicHook = if cfg!(test) {
    PanicHook::Keep
} else {
    PanicHook::Redact
};

/// `waitChange` returns this once the handle is closed. A caller passes it as `last` when
/// it has no cost yet.
const NONE: jint = -1;

/// Most monitors live at once; `open` answers zero beyond. The app opens one per collector.
const MAX_MONITORS: usize = 16;

/// The live monitors.
static MONITORS: SharedTable<Monitor> = SharedTable::new(SessionTag::new(1), MAX_MONITORS);

fn lookup(handle: jlong) -> Option<Arc<Monitor>> {
    MONITORS.get(u64::try_from(handle).ok()?).ok()
}

/// Starts a monitor and returns its positive handle, or zero.
fn open() -> jlong {
    // The first query runs before the table is locked. A full table drops the monitor,
    // which stops it.
    let monitor = Arc::new(Monitor::start());
    MONITORS
        .insert(monitor)
        .ok()
        .and_then(|handle| jlong::try_from(handle).ok())
        .unwrap_or(0)
}

/// Returns the cost code once it differs from `last`, or [`NONE`] once closed.
/// The table lock is released before waiting.
fn wait_change(handle: jlong, last: jint, timeout_millis: jlong) -> jint {
    let Some(monitor) = lookup(handle) else {
        return NONE;
    };
    let timeout = Duration::from_millis(u64::try_from(timeout_millis).unwrap_or(0));
    monitor
        .wait(Cost::from_code(last), timeout)
        .map_or(NONE, |cost| cost as jint)
}

/// Removes the handle and stops its monitor, which wakes its waiters. The monitor is freed
/// once its last waiter returns.
fn close(handle: jlong) {
    let Ok(handle) = u64::try_from(handle) else {
        return;
    };
    if let Ok(Some(monitor)) = MONITORS.remove(handle) {
        monitor.stop();
    }
}

/// Returns the stable bridge version.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_artemchep_keyguard_util_networkcost_NativeNetworkCostJni_abiVersion(
    _environment: EnvUnowned<'_>,
    _object: JObject<'_>,
) -> jint {
    core::ABI_VERSION as jint
}

/// Starts a monitor; returns its handle, or zero when it can't start. Blocks for a few
/// seconds at most.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_artemchep_keyguard_util_networkcost_NativeNetworkCostJni_open(
    _environment: EnvUnowned<'_>,
    _object: JObject<'_>,
) -> jlong {
    keyguard_ffi::contained(PANIC_HOOK, open).unwrap_or(0)
}

/// Blocks until the cost differs from `last` (-1 for none), the handle is closed, or the
/// timeout passes and a fresh query answers. A panic reads as closed, so the caller's
/// loop ends instead of spinning.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_artemchep_keyguard_util_networkcost_NativeNetworkCostJni_waitChange(
    _environment: EnvUnowned<'_>,
    _object: JObject<'_>,
    handle: jlong,
    last: jint,
    timeout_millis: jlong,
) -> jint {
    keyguard_ffi::contained(PANIC_HOOK, || wait_change(handle, last, timeout_millis))
        .unwrap_or(NONE)
}

/// Stops the monitor and releases the handle; its waiters return -1. Repeated calls do
/// nothing.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_artemchep_keyguard_util_networkcost_NativeNetworkCostJni_close(
    _environment: EnvUnowned<'_>,
    _object: JObject<'_>,
    handle: jlong,
) {
    let _ = keyguard_ffi::contained(PANIC_HOOK, || close(handle));
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Instant;

    const LONG: jlong = 60_000;

    #[test]
    fn the_first_wait_answers_at_once() {
        let handle = open();
        assert!(handle > 0, "{handle}");
        let started = Instant::now();
        let code = wait_change(handle, NONE, LONG);
        assert!((0..=2).contains(&code));
        assert!(started.elapsed() < Duration::from_secs(1));
        close(handle);
    }

    #[test]
    fn close_wakes_a_blocked_wait_and_invalidates_the_handle() {
        let handle = open();
        let current = wait_change(handle, NONE, 0);
        let waiter = std::thread::spawn(move || {
            let code = wait_change(handle, current, LONG);
            (code, Instant::now())
        });
        std::thread::sleep(Duration::from_millis(100));
        let closed = Instant::now();
        close(handle);
        let (code, woke) = waiter.join().unwrap();
        assert_eq!(code, NONE);
        assert!(woke.duration_since(closed) < Duration::from_secs(1));
        assert_eq!(wait_change(handle, NONE, 0), NONE);
        // A repeated close finds nothing.
        close(handle);
    }

    #[test]
    fn unknown_handles_find_nothing() {
        for handle in [0, -1, 1, jlong::MAX] {
            assert_eq!(wait_change(handle, NONE, 0), NONE);
            close(handle);
        }
    }
}
