//! The WebSocket listener for browser extensions, see section 1.2 of
//! `browserExtension/protocol/README.md`. It is off until the app turns it
//! on: a task long-polls the app's transports, and another binds the
//! loopback port while they include WebSocket. Neither ever stops the agent:
//! an app that can't answer, such as one that predates WebSocket, leaves the
//! listener off.
use crate::{
    app_client::AppClient,
    backoff::Backoff,
    protocol::{
        BrowserListenerStatus, BrowserListenerStatusRequest, BrowserTransportsRequest, request,
        response,
    },
};
use anyhow::{Context, Result, bail};
use std::{
    io,
    net::{Ipv4Addr, SocketAddr},
    time::Duration,
};
use tokio::{
    net::{TcpListener, TcpSocket, TcpStream},
    sync::{mpsc, watch},
    task::JoinSet,
};

/// The first wait after the app failed to answer, doubled up to [`RETRY_MAX`].
const RETRY: Duration = Duration::from_secs(1);
const RETRY_MAX: Duration = Duration::from_secs(30);
/// Bounds a long poll. The app answers an unchanged poll within 25 seconds.
const POLL_TIMEOUT: Duration = Duration::from_secs(60);
/// The wait before the next poll of unchanged transports.
const UNCHANGED: Duration = Duration::from_millis(250);
/// The first wait before the agent tries to bind the port again while
/// WebSocket is on, doubled up to [`RETRY_BIND_MAX`].
const RETRY_BIND: Duration = Duration::from_secs(3);
const RETRY_BIND_MAX: Duration = Duration::from_secs(60);
/// Bounds a status report, so that an app that doesn't answer never holds up
/// the listener.
const REPORT_TIMEOUT: Duration = Duration::from_secs(5);
/// The backlog of connections that the listener has not accepted yet.
const BACKLOG: u32 = 16;

pub(crate) struct BrowserListener {
    incoming: mpsc::Receiver<TcpStream>,
    enabled: watch::Receiver<bool>,
    // Dropping the listener aborts them.
    tasks: JoinSet<()>,
}

impl BrowserListener {
    /// Follows the app's transports, and listens on `127.0.0.1:<port>`
    /// while they include WebSocket.
    pub(crate) fn start(app: AppClient, port: u16) -> Self {
        let (enable, enabled) = watch::channel(false);
        let (sender, incoming) = mpsc::channel(8);
        let mut tasks = JoinSet::new();
        tasks.spawn(watch_transports(app.clone(), enable));
        tasks.spawn(listen(app, port, enabled.clone(), sender));
        Self {
            incoming,
            enabled,
            tasks,
        }
    }

    /// The next connection. While WebSocket is off, it waits.
    pub(crate) async fn accept(&mut self) -> TcpStream {
        match self.incoming.recv().await {
            Some(connection) => connection,
            None => std::future::pending().await,
        }
    }

    /// Whether WebSocket is on. A session ends once it turns off.
    pub(crate) fn enabled(&self) -> watch::Receiver<bool> {
        self.enabled.clone()
    }

    /// Stops listening and following the app. Sessions then close.
    pub(crate) async fn stop(mut self) {
        self.tasks.shutdown().await;
    }
}

/// Waits until WebSocket is `on`: false once the listener stopped.
pub(crate) async fn until(enabled: &mut watch::Receiver<bool>, on: bool) -> bool {
    // The guard of `wait_for` must not outlive this call: it would block
    // the watcher.
    enabled.wait_for(|enabled| *enabled == on).await.is_ok()
}

/// Long-polls the app's transports, and publishes whether WebSocket is on.
/// While the app fails to answer, WebSocket is off.
async fn watch_transports(app: AppClient, enabled: watch::Sender<bool>) {
    let mut revision = String::new();
    let mut retry = Backoff::new(RETRY, RETRY_MAX);
    loop {
        match transports(&app, &revision).await {
            Ok((next, websocket)) => {
                retry.reset();
                let unchanged = next == revision;
                revision = next;
                enabled
                    .send_if_modified(|enabled| std::mem::replace(enabled, websocket) != websocket);
                // The app's long poll timed out. An app that answers at once
                // must not make the agent spin.
                if unchanged {
                    tokio::time::sleep(UNCHANGED).await;
                }
            }
            Err(_) => {
                // The next answer is then immediate, whatever the app's
                // transports are.
                revision.clear();
                enabled.send_if_modified(|enabled| std::mem::replace(enabled, false));
                tokio::time::sleep(retry.next_wait()).await;
            }
        }
    }
}

/// The app's transports once they differ from `revision`, or after its
/// timeout: their revision, and whether they include WebSocket.
async fn transports(app: &AppClient, revision: &str) -> Result<(String, bool)> {
    let request = request::Request::BrowserTransports(BrowserTransportsRequest {
        revision: revision.to_owned(),
    });
    let mut response = tokio::time::timeout(POLL_TIMEOUT, app.request(request))
        .await
        .context("transports_timeout")??;
    let response::Response::BrowserTransports(transports) = &mut response.0 else {
        // `unsupported_command` from an app that predates WebSocket.
        bail!("transports_unavailable");
    };
    Ok((
        std::mem::take(&mut transports.revision),
        transports.websocket,
    ))
}

/// Binds the port while WebSocket is on, and passes on its connections. A
/// failed bind is retried after [`RETRY_BIND`], then less and less often.
/// Each change of the listener is reported to the app.
async fn listen(
    app: AppClient,
    port: u16,
    mut enabled: watch::Receiver<bool>,
    sender: mpsc::Sender<TcpStream>,
) {
    let mut reporter = Reporter { app, last: None };
    let mut retry = Backoff::new(RETRY_BIND, RETRY_BIND_MAX);
    loop {
        if !until(&mut enabled, true).await {
            return;
        }
        let listener = match bind(port) {
            Ok(listener) => listener,
            Err(error) => {
                reporter.report(bind_failure(&error), port).await;
                tokio::select! {
                    _ = tokio::time::sleep(retry.next_wait()) => {}
                    off = until(&mut enabled, false) => {
                        if !off {
                            return;
                        }
                        retry.reset();
                        reporter.report(BrowserListenerStatus::Stopped, port).await;
                    }
                }
                continue;
            }
        };
        retry.reset();
        let bound = listener.local_addr().map_or(port, |address| address.port());
        reporter
            .report(BrowserListenerStatus::Listening, bound)
            .await;
        loop {
            tokio::select! {
                off = until(&mut enabled, false) => {
                    if !off {
                        return;
                    }
                    break;
                }
                incoming = listener.accept() => match incoming {
                    Ok((stream, _)) => {
                        if sender.send(stream).await.is_err() {
                            return;
                        }
                    }
                    // A lasting failure, such as running out of descriptors,
                    // must not spin.
                    Err(_) => tokio::time::sleep(Duration::from_millis(100)).await,
                },
            }
        }
        // Frees the port before the app hears that it is free.
        drop(listener);
        reporter.report(BrowserListenerStatus::Stopped, bound).await;
    }
}

/// Reports the listener's changes to the app, each once the app answered.
struct Reporter {
    app: AppClient,
    /// The last status that the app answered.
    last: Option<(BrowserListenerStatus, u16)>,
}

impl Reporter {
    /// Reports a status, unless the app answered it last. A failed report
    /// is sent again with the next one of the same status.
    async fn report(&mut self, status: BrowserListenerStatus, port: u16) {
        if self.last == Some((status, port)) {
            return;
        }
        let request = request::Request::BrowserListenerStatus(BrowserListenerStatusRequest {
            status: status.into(),
            port: port.into(),
        });
        let answered = tokio::time::timeout(REPORT_TIMEOUT, self.app.request(request)).await;
        self.last = match answered {
            Ok(Ok(response))
                if matches!(response.0, response::Response::BrowserListenerStatus(_)) =>
            {
                Some((status, port))
            }
            _ => None,
        };
    }
}

/// Binds `127.0.0.1:<port>` only: no `::1`, no wildcard address, and no
/// other port.
fn bind(port: u16) -> io::Result<TcpListener> {
    let address = SocketAddr::from((Ipv4Addr::LOCALHOST, port));
    let socket = TcpSocket::new_v4()?;
    // Unix: the port can be bound again while the connections of the last
    // listener wait out TIME_WAIT. Without SO_REUSEPORT, no other socket
    // shares it while this one listens.
    #[cfg(unix)]
    socket.set_reuseaddr(true)?;
    // Windows: no other socket can bind the port, even one with
    // SO_REUSEADDR.
    #[cfg(windows)]
    exclusive_address_use(&socket)?;
    socket.bind(address)?;
    socket.listen(BACKLOG)
}

#[cfg(windows)]
fn exclusive_address_use(socket: &TcpSocket) -> io::Result<()> {
    use std::os::windows::io::AsRawSocket;
    use windows_sys::Win32::Networking::WinSock::{
        SO_EXCLUSIVEADDRUSE, SOCKET, SOCKET_ERROR, SOL_SOCKET, setsockopt,
    };
    let enable: i32 = 1;
    // SAFETY: the socket is open for the call, and `enable` outlives it,
    // with its size passed.
    let result = unsafe {
        setsockopt(
            socket.as_raw_socket() as SOCKET,
            SOL_SOCKET,
            SO_EXCLUSIVEADDRUSE,
            (&enable as *const i32).cast(),
            size_of::<i32>() as i32,
        )
    };
    if result == SOCKET_ERROR {
        return Err(io::Error::last_os_error());
    }
    Ok(())
}

/// How a failed bind shows in the app's settings.
fn bind_failure(error: &io::Error) -> BrowserListenerStatus {
    match error.kind() {
        io::ErrorKind::AddrInUse => BrowserListenerStatus::PortInUse,
        // Windows refuses a port that another socket holds with
        // SO_EXCLUSIVEADDRUSE, or one that the system reserved, as
        // WSAEACCES.
        io::ErrorKind::PermissionDenied if cfg!(windows) => BrowserListenerStatus::PortInUse,
        _ => BrowserListenerStatus::Failed,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn the_listener_binds_loopback_only() {
        let listener = bind(0).unwrap();
        let address = listener.local_addr().unwrap();
        assert_eq!(address.ip(), Ipv4Addr::LOCALHOST);
        assert_ne!(address.port(), 0);
    }

    #[tokio::test]
    async fn a_held_port_is_in_use() {
        let held = bind(0).unwrap();
        let port = held.local_addr().unwrap().port();
        let error = bind(port).unwrap_err();
        assert_eq!(bind_failure(&error), BrowserListenerStatus::PortInUse);
        // Free once the listener is dropped.
        drop(held);
        bind(port).unwrap();
    }

    #[tokio::test]
    async fn a_port_held_by_another_program_is_in_use() {
        // The standard library's listener, as another program binds it.
        let held = std::net::TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
        let port = held.local_addr().unwrap().port();
        let error = bind(port).unwrap_err();
        assert_eq!(bind_failure(&error), BrowserListenerStatus::PortInUse);
    }

    #[test]
    fn other_bind_failures_are_failures() {
        let error = io::Error::from(io::ErrorKind::AddrNotAvailable);
        assert_eq!(bind_failure(&error), BrowserListenerStatus::Failed);
        // Windows reports a held or reserved port this way.
        let error = io::Error::from(io::ErrorKind::PermissionDenied);
        let expected = if cfg!(windows) {
            BrowserListenerStatus::PortInUse
        } else {
            BrowserListenerStatus::Failed
        };
        assert_eq!(bind_failure(&error), expected);
    }

    #[tokio::test]
    async fn a_report_that_the_app_did_not_answer_is_sent_again() {
        use keyguard_agent_ipc::launch::{AUTH_TOKEN_LEN, AuthToken};
        let directory = tempfile::tempdir().unwrap();
        let app = AppClient {
            socket: directory.path().join("missing.sock"),
            pid: std::process::id(),
            token: AuthToken::from_bytes([0; AUTH_TOKEN_LEN]),
        };
        let mut reporter = Reporter {
            app,
            last: Some((BrowserListenerStatus::Listening, 1)),
        };
        reporter.report(BrowserListenerStatus::PortInUse, 1).await;
        // Nothing is answered, so the next report of any status is sent.
        assert_eq!(reporter.last, None);
    }

    #[tokio::test]
    async fn waiting_for_a_state_ends_with_the_listener() {
        let (enable, mut enabled) = watch::channel(false);
        assert!(until(&mut enabled, false).await);
        enable.send(true).unwrap();
        assert!(until(&mut enabled, true).await);
        drop(enable);
        assert!(!until(&mut enabled, false).await);
    }
}
