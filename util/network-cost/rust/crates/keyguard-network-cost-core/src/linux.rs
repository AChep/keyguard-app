//! Linux: the XDG network monitor portal, then NetworkManager outside Flatpak.
//! Their change signals make the monitor query again.
use crate::Shared;
use futures_util::{Stream, StreamExt};
use std::future::Future;
use std::time::Duration;
use tokio::runtime::Runtime;
use tokio::sync::oneshot;
use zbus::message::Type;
use zbus::{Connection, MatchRule, MessageStream, OwnedVariant};

/// The longest one D-Bus step may take, so a slow or missing bus never blocks for long.
const TIMEOUT: Duration = Duration::from_secs(2);

const PORTAL_PATH: &str = "/org/freedesktop/portal/desktop";
const PORTAL_INTERFACE: &str = "org.freedesktop.portal.NetworkMonitor";
const NETWORK_MANAGER_PATH: &str = "/org/freedesktop/NetworkManager";
const NETWORK_MANAGER_INTERFACE: &str = "org.freedesktop.NetworkManager";

#[cfg(target_os = "linux")]
const PORTAL: &str = "org.freedesktop.portal.Desktop";
#[cfg(target_os = "linux")]
const NETWORK_MANAGER: &str = "org.freedesktop.NetworkManager";

/// Only the sandbox has this file; it can't reach NetworkManager.
#[cfg(target_os = "linux")]
fn in_flatpak() -> bool {
    std::path::Path::new("/.flatpak-info").exists()
}

#[cfg(target_os = "linux")]
pub(crate) fn query() -> crate::Cost {
    use crate::{Cost, network_manager_cost, portal_cost};
    use std::sync::{Mutex, PoisonError};
    use zbus::connection::Builder;

    /// Connections kept between queries.
    struct Buses {
        runtime: Runtime,
        session: Option<Connection>,
        system: Option<Connection>,
    }
    static BUSES: Mutex<Option<Buses>> = Mutex::new(None);

    let mut guard = BUSES.lock().unwrap_or_else(PoisonError::into_inner);
    let buses = match &mut *guard {
        Some(buses) => buses,
        slot @ None => {
            let Ok(runtime) = runtime() else {
                return Cost::Unknown;
            };
            slot.insert(Buses {
                runtime,
                session: None,
                system: None,
            })
        }
    };
    let Buses {
        runtime,
        session,
        system,
    } = buses;
    runtime.block_on(async {
        // Works inside Flatpak without a manifest permission.
        let portal = read(session, connect(Builder::session()), |connection| {
            portal_metered(connection, PORTAL)
        })
        .await;
        if let Some(metered) = portal {
            return portal_cost(metered);
        }
        if in_flatpak() {
            return Cost::Unknown;
        }
        read(system, connect(Builder::system()), |connection| {
            network_manager_metered(connection, NETWORK_MANAGER)
        })
        .await
        .map_or(Cost::Unknown, network_manager_cost)
    })
}

fn runtime() -> std::io::Result<Runtime> {
    tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
}

#[cfg(target_os = "linux")]
fn connect(
    builder: zbus::connection::Builder<'static>,
) -> impl Future<Output = zbus::Result<Connection>> {
    builder.method_timeout(TIMEOUT).build()
}

/// Runs `call` on the kept connection, connecting first if there is none.
/// A failure other than an error reply drops the connection, so the next query connects again.
async fn read<T, C>(
    slot: &mut Option<Connection>,
    connect: impl Future<Output = zbus::Result<Connection>>,
    call: impl FnOnce(Connection) -> C,
) -> Option<T>
where
    C: Future<Output = zbus::Result<T>>,
{
    let connection = match slot {
        Some(connection) => connection.clone(),
        None => {
            let connection = tokio::time::timeout(TIMEOUT, connect).await.ok()?.ok()?;
            slot.insert(connection).clone()
        }
    };
    match tokio::time::timeout(TIMEOUT, call(connection)).await {
        Ok(Ok(value)) => Some(value),
        // The bus answered, so the connection works.
        Ok(Err(zbus::Error::MethodError(..) | zbus::Error::FDO(_))) => None,
        _ => {
            *slot = None;
            None
        }
    }
}

/// `org.freedesktop.portal.NetworkMonitor.GetMetered` on the session bus.
async fn portal_metered(connection: Connection, destination: &str) -> zbus::Result<bool> {
    connection
        .call_method(
            Some(destination),
            PORTAL_PATH,
            Some(PORTAL_INTERFACE),
            "GetMetered",
            &(),
        )
        .await?
        .body()
        .deserialize()
}

/// NetworkManager's `Metered` property on the system bus.
async fn network_manager_metered(connection: Connection, destination: &str) -> zbus::Result<u32> {
    let value: OwnedVariant = connection
        .call_method(
            Some(destination),
            NETWORK_MANAGER_PATH,
            Some("org.freedesktop.DBus.Properties"),
            "Get",
            &(NETWORK_MANAGER_INTERFACE, "Metered"),
        )
        .await?
        .body()
        .deserialize()?;
    u32::try_from(value)
}

/// The portal's `changed` signal. Its arguments differ between portal versions, so any
/// `changed` means "ask again".
async fn portal_changes(connection: &Connection, sender: &str) -> Option<MessageStream> {
    let rule = MatchRule::builder()
        .msg_type(Type::Signal)
        .sender(sender)
        .path(PORTAL_PATH)
        .interface(PORTAL_INTERFACE)
        .member("changed")
        .build();
    subscribe(connection, rule).await
}

/// `PropertiesChanged` of NetworkManager's root object.
async fn network_manager_changes(connection: &Connection, sender: &str) -> Option<MessageStream> {
    let rule = MatchRule::builder()
        .msg_type(Type::Signal)
        .sender(sender)
        .path(NETWORK_MANAGER_PATH)
        .interface("org.freedesktop.DBus.Properties")
        .member("PropertiesChanged")
        .arg(0, NETWORK_MANAGER_INTERFACE)
        .build();
    subscribe(connection, rule).await
}

async fn subscribe(
    connection: &Connection,
    rule: zbus::Result<MatchRule<'_>>,
) -> Option<MessageStream> {
    let stream = MessageStream::for_match_rule(rule.ok()?, connection, None);
    tokio::time::timeout(TIMEOUT, stream).await.ok()?.ok()
}

/// Merges the streams that subscribed; `None` when none did.
fn merge(
    portal: Option<MessageStream>,
    network_manager: Option<MessageStream>,
) -> Option<impl Stream + Unpin> {
    if portal.is_none() && network_manager.is_none() {
        return None;
    }
    Some(futures_util::stream::select(
        futures_util::stream::iter(portal).flatten(),
        futures_util::stream::iter(network_manager).flatten(),
    ))
}

/// Queries again on each signal until `stop` resolves or every stream ends.
///
/// Each wait for a signal runs on `runtime`; the query runs outside it, on its own runtime.
fn watch(
    runtime: &Runtime,
    shared: &Shared,
    mut changes: impl Stream + Unpin,
    stop: &mut oneshot::Receiver<()>,
) {
    // A change between the monitor's first query and the subscription is not lost.
    shared.refresh();
    loop {
        let changed = runtime.block_on(async {
            tokio::select! {
                biased;
                _ = &mut *stop => false,
                change = changes.next() => change.is_some(),
            }
        });
        if !changed {
            return;
        }
        shared.refresh();
    }
}

/// Ends the event thread when dropped.
#[cfg(target_os = "linux")]
pub(crate) struct Events {
    _stop: oneshot::Sender<()>,
}

#[cfg(target_os = "linux")]
pub(crate) fn listen(shared: &std::sync::Arc<Shared>) -> Option<Events> {
    use zbus::connection::Builder;

    let (stop_sender, mut stop) = oneshot::channel();
    let shared = shared.clone();
    std::thread::Builder::new()
        .name("keyguard-network-cost".into())
        .spawn(move || {
            let Ok(runtime) = runtime() else {
                return;
            };
            let subscribe = async {
                let portal = match tokio::time::timeout(TIMEOUT, connect(Builder::session())).await
                {
                    Ok(Ok(session)) => portal_changes(&session, PORTAL).await,
                    _ => None,
                };
                let network_manager = if in_flatpak() {
                    None
                } else {
                    match tokio::time::timeout(TIMEOUT, connect(Builder::system())).await {
                        Ok(Ok(system)) => network_manager_changes(&system, NETWORK_MANAGER).await,
                        _ => None,
                    }
                };
                merge(portal, network_manager)
            };
            let changes = runtime.block_on(async {
                tokio::select! {
                    biased;
                    _ = &mut stop => None,
                    changes = subscribe => changes,
                }
            });
            // Without a subscription, waits time out and query again.
            if let Some(changes) = changes {
                watch(&runtime, &shared, changes, &mut stop);
            }
        })
        .ok()?;
    Some(Events { _stop: stop_sender })
}

#[cfg(test)]
#[path = "linux_tests.rs"]
mod tests;
