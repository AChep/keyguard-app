//! macOS: the latest Network.framework path, from a monitor the shim keeps for the process.
//! Each path update refreshes every live [`Monitor`](crate::Monitor).
use crate::{Cost, Shared, apple_cost};
use std::sync::{Arc, Mutex, MutexGuard, Once, PoisonError, Weak};

unsafe extern "C" {
    fn kg_nc_macos_path() -> i32;
    fn kg_nc_macos_listen(listener: extern "C" fn());
}

pub(crate) fn query() -> Cost {
    // SAFETY: The shim takes no arguments, keeps its own state and waits at most a second.
    let bits = unsafe { kg_nc_macos_path() };
    if bits < 0 {
        return Cost::Unknown;
    }
    apple_cost(bits & 1 != 0, bits & 2 != 0, bits & 4 != 0)
}

/// The monitors that path updates refresh.
static LISTENERS: Mutex<Vec<Weak<Shared>>> = Mutex::new(Vec::new());

fn listeners() -> MutexGuard<'static, Vec<Weak<Shared>>> {
    LISTENERS.lock().unwrap_or_else(PoisonError::into_inner)
}

/// Runs on the shim's serial queue after it stores a new path.
extern "C" fn changed() {
    let monitors: Vec<_> = listeners().iter().filter_map(Weak::upgrade).collect();
    for monitor in monitors {
        monitor.refresh();
    }
}

/// Stops refreshing its monitor when dropped.
pub(crate) struct Events(Weak<Shared>);

impl Drop for Events {
    fn drop(&mut self) {
        listeners().retain(|monitor| monitor.strong_count() > 0 && !monitor.ptr_eq(&self.0));
    }
}

pub(crate) fn listen(shared: &Arc<Shared>) -> Option<Events> {
    static LISTEN: Once = Once::new();
    // SAFETY: `changed` is a plain function that lives as long as the process.
    LISTEN.call_once(|| unsafe { kg_nc_macos_listen(changed) });
    let monitor = Arc::downgrade(shared);
    listeners().push(monitor.clone());
    Some(Events(monitor))
}
