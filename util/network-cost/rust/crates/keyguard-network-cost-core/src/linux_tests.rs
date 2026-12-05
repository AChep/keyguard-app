//! Actual D-Bus messages against fake services over a socket pair, never the desktop's buses.
use super::*;
use crate::Cost;
use std::collections::HashMap;
use std::os::unix::net::UnixStream;
use std::sync::Arc;
use std::sync::atomic::{AtomicI32, Ordering};
use std::time::Instant;
use zbus::Variant;
use zbus::connection::Builder;
use zbus::object_server::Interface;

const SERVER: &str = ":1.2";

struct Portal(bool);

#[zbus::interface(interface = "org.freedesktop.portal.NetworkMonitor")]
impl Portal {
    fn get_metered(&self) -> bool {
        self.0
    }
}

struct NetworkManager(u32);

#[zbus::interface(interface = "org.freedesktop.NetworkManager")]
impl NetworkManager {
    #[zbus(property)]
    fn metered(&self) -> u32 {
        self.0
    }
}

fn run<F: Future>(future: F) -> F::Output {
    runtime().unwrap().block_on(future)
}

/// Returns the server and a client connected to it.
async fn serve(path: &'static str, interface: impl Interface) -> (Connection, Connection) {
    let (server, client) = UnixStream::pair().unwrap();
    let server = Builder::unix_stream(server)
        .server(zbus::Guid::generate())
        .p2p()
        .unique_name(SERVER)
        .serve_at(path, interface);
    let client = Builder::unix_stream(client).p2p().unique_name(":1.1");
    tokio::try_join!(server.build(), client.build()).unwrap()
}

async fn unreachable() -> zbus::Result<Connection> {
    Err(zbus::Error::Failure("no bus".into()))
}

#[test]
fn reads_the_portal_answer() {
    run(async {
        for metered in [true, false] {
            let (_server, client) = serve(PORTAL_PATH, Portal(metered)).await;
            let mut slot = Some(client);
            let answer = read(&mut slot, unreachable(), |connection| {
                portal_metered(connection, SERVER)
            })
            .await;
            assert_eq!(answer, Some(metered));
        }
    });
}

#[test]
fn reads_the_network_manager_property() {
    run(async {
        let (_server, client) = serve(NETWORK_MANAGER_PATH, NetworkManager(3)).await;
        let mut slot = Some(client);
        let answer = read(&mut slot, unreachable(), |connection| {
            network_manager_metered(connection, SERVER)
        })
        .await;
        assert_eq!(answer, Some(3));
    });
}

#[test]
fn an_error_reply_keeps_the_connection() {
    run(async {
        // No portal here: the server answers with an unknown interface error.
        let (_server, client) = serve(NETWORK_MANAGER_PATH, NetworkManager(1)).await;
        let mut slot = Some(client);
        let answer = read(&mut slot, unreachable(), |connection| {
            portal_metered(connection, SERVER)
        })
        .await;
        assert_eq!(answer, None);
        assert!(slot.is_some());
    });
}

#[test]
fn a_failed_connection_is_dropped() {
    run(async {
        let (server, client) = serve(PORTAL_PATH, Portal(true)).await;
        server.close().await.unwrap();
        let mut slot = Some(client);
        let answer = read(&mut slot, unreachable(), |connection| {
            portal_metered(connection, SERVER)
        })
        .await;
        assert_eq!(answer, None);
        assert!(slot.is_none());
    });
}

#[test]
fn a_missing_bus_reads_nothing() {
    run(async {
        let mut slot = None;
        let answer = read(&mut slot, unreachable(), |connection| {
            portal_metered(connection, SERVER)
        })
        .await;
        assert_eq!(answer, None);
        assert!(slot.is_none());
    });
}

#[test]
fn nothing_to_merge_without_a_subscription() {
    assert!(merge(None, None).is_none());
}

/// What the fake service sends once the test asks for it.
enum Signal {
    Portal,
    NetworkManager,
}

/// A blocked wait returns the new cost once the fake service sends `signal`.
fn signal_wakes_a_waiter(signal: Signal) {
    let answer = Arc::new(AtomicI32::new(Cost::Unmetered as i32));
    let shared = Arc::new(Shared::new({
        let answer = answer.clone();
        Box::new(move || Cost::from_code(answer.load(Ordering::SeqCst)).unwrap_or(Cost::Unknown))
    }));
    let (emit, emitted) = oneshot::channel::<()>();
    let (stop, mut stopped) = oneshot::channel::<()>();
    let events = std::thread::spawn({
        let shared = shared.clone();
        move || {
            let runtime = runtime().unwrap();
            let (server, changes) = runtime.block_on(async {
                let (server, client) = match signal {
                    Signal::Portal => serve(PORTAL_PATH, Portal(false)).await,
                    Signal::NetworkManager => serve(NETWORK_MANAGER_PATH, NetworkManager(2)).await,
                };
                let changes = match signal {
                    Signal::Portal => merge(portal_changes(&client, SERVER).await, None),
                    Signal::NetworkManager => {
                        merge(None, network_manager_changes(&client, SERVER).await)
                    }
                };
                (server, changes.unwrap())
            });
            runtime.spawn(async move {
                if emitted.await.is_err() {
                    return;
                }
                match signal {
                    // Older portals send whether the network is available.
                    Signal::Portal => server
                        .emit_signal(
                            None::<()>,
                            PORTAL_PATH,
                            PORTAL_INTERFACE,
                            "changed",
                            &(true,),
                        )
                        .await
                        .unwrap(),
                    Signal::NetworkManager => {
                        let changed = HashMap::from([("Metered", Variant::U32(1))]);
                        server
                            .emit_signal(
                                None::<()>,
                                NETWORK_MANAGER_PATH,
                                "org.freedesktop.DBus.Properties",
                                "PropertiesChanged",
                                &(NETWORK_MANAGER_INTERFACE, changed, Vec::<String>::new()),
                            )
                            .await
                            .unwrap();
                    }
                }
                // Keep the service, so its stream does not end.
                std::future::pending::<()>().await;
            });
            watch(&runtime, &shared, changes, &mut stopped);
        }
    });
    let long = Duration::from_secs(30);
    // The event thread queries once it has subscribed.
    assert_eq!(shared.wait(None, long), Some(Cost::Unmetered));
    answer.store(Cost::Metered as i32, Ordering::SeqCst);
    emit.send(()).unwrap();
    let started = Instant::now();
    assert_eq!(
        shared.wait(Some(Cost::Unmetered), long),
        Some(Cost::Metered)
    );
    assert!(started.elapsed() < long / 2, "{:?}", started.elapsed());
    stop.send(()).unwrap();
    events.join().unwrap();
}

#[test]
fn a_portal_signal_wakes_a_waiter() {
    signal_wakes_a_waiter(Signal::Portal);
}

#[test]
fn a_network_manager_signal_wakes_a_waiter() {
    signal_wakes_a_waiter(Signal::NetworkManager);
}

#[test]
fn stop_ends_the_watch() {
    let shared = Shared::new(Box::new(|| Cost::Unknown));
    let runtime = runtime().unwrap();
    let (_server, changes) = runtime.block_on(async {
        let (server, client) = serve(PORTAL_PATH, Portal(false)).await;
        (
            server,
            merge(portal_changes(&client, SERVER).await, None).unwrap(),
        )
    });
    let (stop, mut stopped) = oneshot::channel::<()>();
    drop(stop);
    let started = Instant::now();
    watch(&runtime, &shared, changes, &mut stopped);
    assert!(started.elapsed() < Duration::from_secs(1));
}
