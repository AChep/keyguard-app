# Network cost

Independent KMP/Rust utility that reports whether the device's default network is
metered. `NetworkCostMonitor.cost` is a cold flow: the current cost first, then each
change. It never fails; a failure reads as `UNKNOWN`. What `UNKNOWN` means for a
download is the caller's choice.

| Target | Source | Changes from | `METERED` when | `UNKNOWN` when |
| --- | --- | --- | --- | --- |
| Android | `ConnectivityManager.registerDefaultNetworkCallback` | the callback | the capabilities have neither `NET_CAPABILITY_NOT_METERED` nor, on Android 11+, `NET_CAPABILITY_TEMPORARILY_NOT_METERED` | no default network; registration fails |
| iOS, native macOS | Network.framework `nw_path_monitor` | the update handler | the path is expensive or constrained (Low Data Mode) | the path is not satisfied |
| Windows | Network List Manager `INetworkCostManager.GetCost`, machine-wide | `INetworkCostManagerEvents` | the cost is fixed or variable, roaming, or over the data limit | no internet connectivity; the cost is unknown; any error |
| Linux | 1. XDG portal `org.freedesktop.portal.NetworkMonitor.GetMetered` on the session bus. 2. Outside Flatpak, if the portal fails: NetworkManager's `Metered` property on the system bus | the portal's `changed` signal; outside Flatpak, NetworkManager's `PropertiesChanged` | the portal answers `true`; NetworkManager reports yes or guessed yes | neither answers; NetworkManager reports unknown |
| macOS (JVM) | Network.framework `nw_path_monitor` in an Objective-C shim | the update handler | same as native macOS | same as native macOS; no update within a second of the first query |

The portal works inside Flatpak, so the manifest needs no extra permission. The
sandbox never asks NetworkManager. Each D-Bus step times out after 2 seconds. The
query's bus connections are kept between queries and opened again after a failure.

Android needs `ACCESS_NETWORK_STATE`, which the module's manifest declares.

On the desktop JVM, `DesktopNetworkCostMonitor` opens a native monitor while collected.
The bridge has three calls: `open` starts a monitor and returns a handle, `waitChange`
blocks until the cost changes, and `close` stops the monitor and releases the handle.
Handles are never reused, so a late `waitChange` or a repeated `close` finds nothing.
The monitor queries again on each change notification of the operating system; on
Windows, notifications that queue up while a query runs cause one more query. A daemon
thread blocks in `waitChange` and sends each cost, so the bridge needs no callbacks into
the JVM and there is no recurring timer. A wait that sees no change for 60 seconds queries
once more, in case a notification was missed or a bus restarted. Cancelling the flow
closes the handle, which wakes the thread at once. If the library can't load, the flow
emits `UNKNOWN` once and completes. The JVM macOS shim keeps one path monitor for the
process.

Tests cover the mapping of each platform's answer and the monitor's waits. The Rust tests
run the D-Bus calls and signals against fake services over a socket pair. The desktop JVM
tests use a fake bridge, then load the library built for the host and wait on it.
