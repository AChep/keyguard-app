//! The stream of a browser extension, relayed by the agent for the bundled
//! browser connector, or over its WebSocket listener. A copy of this test
//! harness stands in for the connector: it is bundled next to a copy of the
//! agent.
use super::*;
use futures_util::{SinkExt, StreamExt};
use tokio::net::TcpStream;
use tokio_tungstenite::{
    WebSocketStream, client_async,
    tungstenite::{self, Message as WsMessage, client::IntoClientRequest},
};

const ORIGIN: &str = "chrome-extension://abcdefghijklmnopabcdefghijklmnop/";
const MAX_FRAME: usize = 65_535;

async fn read_frame(stream: &mut (impl AsyncRead + Unpin)) -> Option<Vec<u8>> {
    let size = stream.read_u32().await.ok()? as usize;
    assert!((1..=MAX_FRAME).contains(&size), "frame of {size} bytes");
    let mut bytes = vec![0; size];
    stream.read_exact(&mut bytes).await.ok()?;
    Some(bytes)
}

async fn try_write_frame(
    stream: &mut (impl AsyncWrite + Unpin),
    bytes: &[u8],
) -> std::io::Result<()> {
    stream.write_u32(bytes.len() as u32).await?;
    stream.write_all(bytes).await
}

async fn write_frame(stream: &mut (impl AsyncWrite + Unpin), bytes: &[u8]) {
    try_write_frame(stream, bytes).await.expect("frame");
}

/// The app's end of an opened stream: it pushes the origin first, then
/// echoes each frame, or in `oversized` mode sends a frame that is too large.
/// Returns once the agent closes the stream, or after the frame
/// [`CLOSE_STREAM`], which the app answers by closing it.
pub(super) async fn serve_stream(stream: &mut UnixStream, origin: &str, oversized: bool) {
    let mut written = try_write_frame(stream, origin.as_bytes()).await;
    if oversized && written.is_ok() {
        written = stream.write_u32(MAX_FRAME as u32 + 1).await;
    }
    while written.is_ok()
        && let Some(frame) = read_frame(stream).await
        && frame != CLOSE_STREAM
    {
        written = try_write_frame(stream, &frame).await;
    }
}

/// Asks the app's end of a stream to close it, see [`serve_stream`].
const CLOSE_STREAM: &[u8] = b"close";

/// The connector as a browser starts it: a copy of this test harness, next
/// to a copy of the agent, that relays between the agent and the test.
#[test]
fn browser_host_fixture() {
    use std::{net::Shutdown, os::unix::net::UnixStream};
    let (Ok(agent), Ok(test)) = (
        std::env::var("KEYGUARD_BROWSER_TEST_AGENT"),
        std::env::var("KEYGUARD_BROWSER_TEST_RELAY"),
    ) else {
        return;
    };
    // As a process in another PID namespace is to the agent.
    #[cfg(target_os = "linux")]
    if std::env::var_os("KEYGUARD_BROWSER_TEST_HIDDEN").is_some() {
        // SAFETY: PR_SET_DUMPABLE takes a plain integer and changes only
        // who may inspect this process.
        assert_eq!(unsafe { libc::prctl(libc::PR_SET_DUMPABLE, 0) }, 0);
    }
    // The agent's socket in a browser's folder may have a long path, as the
    // connector reaches it.
    #[cfg(target_os = "linux")]
    let agent = {
        let address = keyguard_cli_protocol::socket::ShortPath::new(Path::new(&agent)).unwrap();
        UnixStream::connect(address.path()).unwrap()
    };
    #[cfg(not(target_os = "linux"))]
    let agent = UnixStream::connect(agent).unwrap();
    let test = UnixStream::connect(test).unwrap();
    let copy = |mut from: UnixStream, mut to: UnixStream| {
        std::thread::spawn(move || {
            let _ = std::io::copy(&mut from, &mut to);
            let _ = to.shutdown(Shutdown::Write);
        })
    };
    let to_test = copy(agent.try_clone().unwrap(), test.try_clone().unwrap());
    let to_agent = copy(test, agent);
    to_test.join().unwrap();
    to_agent.join().unwrap();
}

/// An app with a copy of the agent, bundled with a connector.
struct Bundle {
    app: App,
    agent: PathBuf,
    host: PathBuf,
    relay: UnixListener,
    relay_path: PathBuf,
}

impl Bundle {
    async fn new() -> Self {
        Self::with_host(None).await
    }

    /// A bundle whose connector holds `contents`, or else is a copy of this
    /// test harness.
    async fn with_host(contents: Option<&[u8]>) -> Self {
        let app = App::new().await;
        let directory = app.directory.path().join("bundle");
        std::fs::create_dir(&directory).unwrap();
        let agent = directory.join("keyguard-cli-agent");
        std::fs::copy(env!("CARGO_BIN_EXE_keyguard-cli-agent"), &agent).unwrap();
        let host = directory.join("keyguard-browser-host");
        if let Some(contents) = contents {
            std::fs::write(&host, contents).unwrap();
        } else {
            std::fs::copy(std::env::current_exe().unwrap(), &host).unwrap();
        }
        let relay_path = app.directory.path().join("r");
        let relay = UnixListener::bind(&relay_path).unwrap();
        Self {
            app,
            agent,
            host,
            relay,
            relay_path,
        }
    }

    /// Starts the connector, and returns the test's end of it.
    async fn connect(&self) -> (UnixStream, Child) {
        self.connect_with(&self.host, &self.app.public, false).await
    }

    /// Starts `host` as the connector of a browser, connected to `socket`.
    /// With `hidden`, the agent can't open the connector's executable.
    async fn connect_with(&self, host: &Path, socket: &Path, hidden: bool) -> (UnixStream, Child) {
        let mut command = Command::new(host);
        if hidden {
            command.env("KEYGUARD_BROWSER_TEST_HIDDEN", "1");
        }
        let host = command
            .args(["--exact", "browser_relay::browser_host_fixture"])
            .env("KEYGUARD_BROWSER_TEST_AGENT", socket)
            .env("KEYGUARD_BROWSER_TEST_RELAY", &self.relay_path)
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .kill_on_drop(true)
            .spawn()
            .unwrap();
        let (stream, _) = timeout(self.relay.accept()).await.unwrap();
        (stream, host)
    }

    /// Starts the connector, and opens the stream of the extension.
    async fn open(&self) -> (UnixStream, Child) {
        let (mut stream, host) = self.connect().await;
        open_stream(&mut stream).await;
        assert_eq!(self.app.verified_hosts().last(), Some(&true));
        (stream, host)
    }
}

/// Asks for the stream of the extension, as the connector does.
async fn request_browser(stream: &mut UnixStream) {
    write_json(
        stream,
        json!({"type":"browser","origin":ORIGIN,"hostRevision":1}),
    )
    .await;
}

/// Opens the stream of the extension through a started connector.
async fn open_stream(stream: &mut UnixStream) {
    request_browser(stream).await;
    assert_eq!(timeout(read_json(stream)).await, json!({"ok":true}));
}

/// Chrome's Flathub build in the agent's home: the folder where `keyguard
/// browsers install` puts a copy of the connector, and the agent's socket
/// next to it.
#[cfg(target_os = "linux")]
fn flatpak_chrome(app: &App) -> (PathBuf, PathBuf) {
    use keyguard_cli_protocol::browser::{Channel, flatpak};
    let folder = flatpak::CHROME.manifests(&app.home());
    let socket = folder.join(Channel::Production.host_socket());
    (folder, socket)
}

/// Waits until a socket is at `path`, or until none is.
#[cfg(target_os = "linux")]
async fn wait_for_socket(path: &Path, present: bool) {
    use std::os::unix::fs::FileTypeExt;
    timeout(async {
        while std::fs::symlink_metadata(path).is_ok_and(|it| it.file_type().is_socket()) != present
        {
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
    })
    .await;
}

#[cfg(target_os = "linux")]
#[tokio::test]
async fn a_copy_in_a_flatpak_browser_streams_through_its_socket() {
    let bundle = Bundle::new().await;
    let mut agent = bundle.app.launch_agent(&bundle.agent).await;
    // `keyguard browsers install` leaves a copy while the agent runs.
    let (folder, socket) = flatpak_chrome(&bundle.app);
    std::fs::create_dir_all(&folder).unwrap();
    let copy = folder.join("keyguard-browser-host");
    std::fs::copy(&bundle.host, &copy).unwrap();
    wait_for_socket(&socket, true).await;
    let mode = std::fs::metadata(&socket).unwrap().permissions().mode();
    assert_eq!(mode & 0o777, 0o600);

    // The agent reads the copy, which is the bundled connector.
    let (mut stream, _host) = bundle.connect_with(&copy, &socket, false).await;
    open_stream(&mut stream).await;
    assert_eq!(bundle.app.verified_hosts(), [true]);
    assert_eq!(
        timeout(read_frame(&mut stream)).await.unwrap(),
        ORIGIN.as_bytes()
    );
    write_frame(&mut stream, b"frame").await;
    assert_eq!(timeout(read_frame(&mut stream)).await.unwrap(), b"frame");
    drop(stream);
    timeout(bundle.app.canceled.notified()).await;

    // A connector whose process the agent can't see, as from another PID
    // namespace, is passed on unverified.
    let (mut stream, _host) = bundle.connect_with(&copy, &socket, true).await;
    open_stream(&mut stream).await;
    assert_eq!(bundle.app.verified_hosts(), [true, false]);
    drop(stream);
    timeout(bundle.app.canceled.notified()).await;

    // Never on the agent's own socket.
    let (mut stream, _host) = bundle
        .connect_with(&bundle.host, &bundle.app.public, true)
        .await;
    request_browser(&mut stream).await;
    assert_eq!(
        timeout(read_json(&mut stream)).await,
        json!({"ok":false,"error":"unverified_host"})
    );

    // `keyguard browsers uninstall` removes the copy.
    std::fs::remove_file(&copy).unwrap();
    wait_for_socket(&socket, false).await;
    drop(agent.stdin.take());
    assert!(timeout(agent.wait()).await.unwrap().success());
}

/// Connects to the agent's socket in a browser's folder, which may have a
/// long path.
#[cfg(target_os = "linux")]
async fn connect_long(socket: &Path) -> UnixStream {
    let address = keyguard_cli_protocol::socket::ShortPath::new(socket).unwrap();
    UnixStream::connect(address.path()).await.unwrap()
}

/// An agent, bundled with a connector that is not this test, that listens
/// in Chrome's Flathub folder, next to a copy of its connector that is there
/// when it starts.
#[cfg(target_os = "linux")]
async fn flatpak_chrome_agent() -> (Bundle, Child, PathBuf) {
    let bundle = Bundle::with_host(Some(b"connector")).await;
    let (folder, socket) = flatpak_chrome(&bundle.app);
    std::fs::create_dir_all(&folder).unwrap();
    std::fs::write(folder.join("keyguard-browser-host"), b"connector").unwrap();
    let agent = bundle.app.launch_agent(&bundle.agent).await;
    wait_for_socket(&socket, true).await;
    (bundle, agent, socket)
}

/// A development build's agent, as the marker next to it tells, listens
/// next to the copy of its own channel, even of the same bytes.
#[cfg(target_os = "linux")]
#[tokio::test]
async fn a_development_build_listens_next_to_its_own_copy() {
    use keyguard_cli_protocol::browser::{Channel, DEV_BUILD_MARKER};
    let bundle = Bundle::with_host(Some(b"connector")).await;
    std::fs::write(bundle.agent.with_file_name(DEV_BUILD_MARKER), "").unwrap();
    let (folder, release) = flatpak_chrome(&bundle.app);
    std::fs::create_dir_all(&folder).unwrap();
    for channel in Channel::ALL {
        std::fs::write(folder.join(channel.host_copy()), b"connector").unwrap();
    }
    let mut agent = bundle.app.launch_agent(&bundle.agent).await;
    let socket = folder.join(Channel::Dev.host_socket());
    wait_for_socket(&socket, true).await;
    assert!(!release.exists());
    drop(agent.stdin.take());
    assert!(timeout(agent.wait()).await.unwrap().success());
    assert!(!socket.exists());
}

#[cfg(target_os = "linux")]
#[tokio::test]
async fn a_flatpak_browser_socket_serves_only_the_bundled_connector() {
    let (bundle, mut agent, socket) = flatpak_chrome_agent().await;
    let app = &bundle.app;

    // This test is not the connector, and the agent can read its executable.
    let mut stream = connect_long(&socket).await;
    request_browser(&mut stream).await;
    assert_eq!(
        timeout(read_json(&mut stream)).await,
        json!({"ok":false,"error":"unverified_host"})
    );
    // Other frames are not answered there, and never reach the app.
    let authenticate = json!({"type":"manage","tool":"authenticate","arguments":{}});
    for frame in [
        authenticate.clone(),
        json!({"type":"cli","command":"run","request":{"environment":"env","command":["env"],"workingDirectory":"/"}}),
    ] {
        let mut stream = connect_long(&socket).await;
        write_json(&mut stream, frame).await;
        assert!(timeout(stream.read_u8()).await.is_err());
    }
    assert!(app.opens.lock().unwrap().is_empty());
    assert!(app.manages.lock().unwrap().is_empty());
    // The same request is a valid one on the agent's own socket.
    let mut stream = UnixStream::connect(&app.public).await.unwrap();
    write_json(&mut stream, authenticate).await;
    assert_eq!(
        timeout(read_json(&mut stream)).await["result"]["accounts"][0]["id"],
        "account"
    );
    assert_eq!(*app.manages.lock().unwrap(), ["authenticate"]);

    // The agent removes its socket when it stops.
    drop(agent.stdin.take());
    assert!(timeout(agent.wait()).await.unwrap().success());
    assert!(!socket.exists());
}

#[cfg(target_os = "linux")]
#[tokio::test]
async fn flatpak_browser_connections_never_take_the_slots_of_the_cli() {
    let (bundle, mut agent, socket) = flatpak_chrome_agent().await;
    let app = &bundle.app;
    // As many idle connections as the agent serves at once: it keeps 16 of
    // them, for up to 30 seconds each, and closes the rest.
    let mut idle = tokio::task::JoinSet::new();
    let mut held = Vec::new();
    for _ in 0..64 {
        let stream = connect_long(&socket).await;
        let (mut reader, writer) = stream.into_split();
        held.push(writer);
        idle.spawn(async move { reader.read_u8().await.is_err() });
    }
    timeout(async {
        for _ in 0..64 - 16 {
            assert!(idle.join_next().await.unwrap().unwrap());
        }
    })
    .await;

    let mut stream = UnixStream::connect(&app.public).await.unwrap();
    write_json(
        &mut stream,
        json!({"type":"manage","tool":"authenticate","arguments":{}}),
    )
    .await;
    assert_eq!(
        timeout(read_json(&mut stream)).await["result"]["accounts"][0]["id"],
        "account"
    );
    drop(held);
    drop(agent.stdin.take());
    assert!(timeout(agent.wait()).await.unwrap().success());
}

#[tokio::test]
async fn the_bundled_connector_streams_frames_both_ways() {
    let bundle = Bundle::new().await;
    let mut agent = bundle.app.launch_agent(&bundle.agent).await;
    let (mut stream, _host) = bundle.open().await;
    // The app pushes a frame of its own, then echoes.
    assert_eq!(
        timeout(read_frame(&mut stream)).await.unwrap(),
        ORIGIN.as_bytes()
    );
    let largest = vec![7; MAX_FRAME];
    write_frame(&mut stream, &largest).await;
    write_frame(&mut stream, b"second").await;
    assert_eq!(timeout(read_frame(&mut stream)).await.unwrap(), largest);
    assert_eq!(timeout(read_frame(&mut stream)).await.unwrap(), b"second");
    // Closing the connector closes the app's stream.
    drop(stream);
    timeout(bundle.app.canceled.notified()).await;
    drop(agent.stdin.take());
    assert!(timeout(agent.wait()).await.unwrap().success());
}

#[tokio::test]
async fn an_oversized_frame_closes_the_stream_on_both_sides() {
    let bundle = Bundle::new().await;
    let mut agent = bundle.app.launch_agent(&bundle.agent).await;
    // From the connector.
    let (mut stream, _host) = bundle.open().await;
    assert!(timeout(read_frame(&mut stream)).await.is_some());
    stream.write_u32(MAX_FRAME as u32 + 1).await.unwrap();
    timeout(bundle.app.canceled.notified()).await;
    assert!(timeout(stream.read_u8()).await.is_err());
    // From the app.
    bundle.app.mode.store(10, Ordering::SeqCst);
    let (mut stream, _host) = bundle.open().await;
    assert!(timeout(read_frame(&mut stream)).await.is_some());
    assert!(timeout(stream.read_u8()).await.is_err());
    timeout(bundle.app.canceled.notified()).await;
    drop(agent.stdin.take());
    assert!(timeout(agent.wait()).await.unwrap().success());
}

#[tokio::test]
async fn the_app_refusing_the_stream_is_passed_on() {
    let bundle = Bundle::new().await;
    bundle.app.mode.store(9, Ordering::SeqCst);
    let mut agent = bundle.app.launch_agent(&bundle.agent).await;
    let (mut stream, _host) = bundle.connect().await;
    write_json(
        &mut stream,
        json!({"type":"browser","origin":"keyguard@artemchep.com","hostRevision":1}),
    )
    .await;
    assert_eq!(
        timeout(read_json(&mut stream)).await,
        json!({"ok":false,"error":"integration_disabled"})
    );
    assert!(timeout(stream.read_u8()).await.is_err());
    drop(agent.stdin.take());
    assert!(timeout(agent.wait()).await.unwrap().success());
}

#[tokio::test]
async fn the_bundled_connector_gets_no_values_of_the_cli() {
    let bundle = Bundle::new().await;
    let mut agent = bundle.app.launch_agent(&bundle.agent).await;
    // The connector is bundled, but it is not the CLI.
    let (mut stream, _host) = bundle.connect().await;
    write_json(
        &mut stream,
        json!({"type":"cli","command":"run","request":{"environment":"env","command":["env"],"workingDirectory":"/"}}),
    )
    .await;
    assert_eq!(
        timeout(read_json(&mut stream)).await,
        json!({"ok":false,"error":"unverified_cli"})
    );
    drop(agent.stdin.take());
    assert!(timeout(agent.wait()).await.unwrap().success());
}

#[tokio::test]
async fn only_the_bundled_connector_opens_a_stream() {
    // Inside Flatpak, the agent forwards an unverified connector on purpose.
    if Path::new("/.flatpak-info").exists() {
        return;
    }
    let app = App::new().await;
    let mut agent = app.launch().await;
    // This test is not the connector.
    let mut stream = UnixStream::connect(&app.public).await.unwrap();
    request_browser(&mut stream).await;
    assert_eq!(
        timeout(read_json(&mut stream)).await,
        json!({"ok":false,"error":"unverified_host"})
    );
    assert!(timeout(stream.read_u8()).await.is_err());
    // Malformed frames are not answered.
    for frame in [
        json!({"type":"browser","origin":"chrome-extension://x/","hostRevision":1}),
        json!({"type":"browser","origin":ORIGIN,"hostRevision":1,"caller":{"pid":1}}),
    ] {
        let mut stream = UnixStream::connect(&app.public).await.unwrap();
        write_json(&mut stream, frame).await;
        assert!(timeout(stream.read_u8()).await.is_err());
    }
    drop(agent.stdin.take());
    assert!(timeout(agent.wait()).await.unwrap().success());
}

// WebSocket, see section 1.2 of `browserExtension/protocol/README.md`.

/// The Chrome Web Store build, which a release agent allows.
const WS_ORIGIN: &str = "chrome-extension://pbgoonibllaljhcpadklliddccmhdehh";

type Client = WebSocketStream<TcpStream>;

/// A port that nothing listens on.
fn free_port() -> u16 {
    std::net::TcpListener::bind(("127.0.0.1", 0))
        .unwrap()
        .local_addr()
        .unwrap()
        .port()
}

impl App {
    /// An app whose agent listens on a port of its own while WebSocket is on.
    async fn with_websocket_port() -> (Self, u16) {
        let mut app = Self::new().await;
        let port = free_port();
        app.websocket_port = port;
        (app, port)
    }

    /// Waits until the last status of the listener is `status` on `port`.
    async fn wait_listener(&self, status: protocol::BrowserListenerStatus, port: u16) {
        let expected = protocol::BrowserListenerStatusRequest {
            status: status.into(),
            port: port.into(),
        };
        let mut statuses = self.listener_statuses.subscribe();
        timeout(statuses.wait_for(|statuses| statuses.last() == Some(&expected)))
            .await
            .unwrap();
    }

    /// Turns WebSocket on, and waits until the agent listens on `port`.
    async fn turn_websocket_on(&self, port: u16) {
        self.websocket.send_replace(true);
        self.wait_listener(protocol::BrowserListenerStatus::Listening, port)
            .await;
    }
}

/// Upgrades a connection to `port`, with `origin`, to `path`.
async fn ws_connect(port: u16, origin: &str, path: &str) -> Result<Client, tungstenite::Error> {
    let mut request = format!("ws://127.0.0.1:{port}{path}")
        .into_client_request()
        .unwrap();
    request
        .headers_mut()
        .insert("Origin", origin.parse().unwrap());
    let stream = TcpStream::connect(("127.0.0.1", port)).await?;
    let (client, _) = timeout(client_async(request, stream)).await?;
    Ok(client)
}

/// The next message, which must be text: a status.
async fn read_status(client: &mut Client) -> Value {
    match timeout(client.next()).await {
        Some(Ok(WsMessage::Text(text))) => serde_json::from_str(&text).unwrap(),
        other => panic!("not a status: {other:?}"),
    }
}

fn status(status: &str) -> Value {
    json!({"type":"status","status":status})
}

/// Opens a session: the agent sends `ready`, and the app pushes the origin.
async fn ws_open(port: u16) -> Client {
    let mut client = ws_connect(port, WS_ORIGIN, "/v1").await.unwrap();
    assert_eq!(read_status(&mut client).await, status("ready"));
    assert_eq!(read_binary(&mut client).await, WS_ORIGIN.as_bytes());
    client
}

async fn read_binary(client: &mut Client) -> Vec<u8> {
    match timeout(client.next()).await {
        Some(Ok(WsMessage::Binary(frame))) => frame.to_vec(),
        other => panic!("not a frame: {other:?}"),
    }
}

async fn send(client: &mut Client, message: WsMessage) {
    timeout(client.send(message)).await.unwrap();
}

/// Waits for the agent's close, and checks its code.
async fn expect_close(client: &mut Client, code: u16) {
    match timeout(client.next()).await {
        Some(Ok(WsMessage::Close(Some(frame)))) => assert_eq!(u16::from(frame.code), code),
        other => panic!("not a close with {code}: {other:?}"),
    }
}

/// Sends an upgrade request as written, and reads the answer until the
/// agent closes the connection.
async fn raw_upgrade(port: u16, origin: &str, path: &str) -> String {
    let mut stream = TcpStream::connect(("127.0.0.1", port)).await.unwrap();
    let request = format!(
        "GET {path} HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nOrigin: {origin}\r\nConnection: Upgrade\r\n\
         Upgrade: websocket\r\nSec-WebSocket-Version: 13\r\n\
         Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n"
    );
    stream.write_all(request.as_bytes()).await.unwrap();
    let mut answer = Vec::new();
    let _ = timeout(stream.read_to_end(&mut answer)).await;
    String::from_utf8(answer).unwrap()
}

async fn stop(mut agent: Child) {
    drop(agent.stdin.take());
    assert!(timeout(agent.wait()).await.unwrap().success());
}

#[tokio::test]
async fn websocket_sessions_relay_frames_once_turned_on() {
    let (app, port) = App::with_websocket_port().await;
    let agent = app.launch().await;
    // Off until the app turns it on.
    let refused = TcpStream::connect(("127.0.0.1", port)).await.unwrap_err();
    assert_eq!(refused.kind(), std::io::ErrorKind::ConnectionRefused);
    app.turn_websocket_on(port).await;

    let mut client = ws_open(port).await;
    let opens = app.opens.lock().unwrap().clone();
    assert_eq!(
        opens,
        [protocol::BrowserOpenRequest {
            caller: None,
            origin: WS_ORIGIN.into(),
            verified_host: false,
            host_revision: 0,
            transport: protocol::BrowserTransport::Websocket.into(),
        }]
    );
    let largest = vec![7; MAX_FRAME];
    send(&mut client, WsMessage::binary(largest.clone())).await;
    send(&mut client, WsMessage::binary(&b"second"[..])).await;
    assert_eq!(read_binary(&mut client).await, largest);
    assert_eq!(read_binary(&mut client).await, b"second");
    // Text messages are ignored, of any content, and so are WebSocket pings
    // but for their pongs.
    send(&mut client, WsMessage::text(r#"{"type":"ping"}"#)).await;
    send(&mut client, WsMessage::text("not json")).await;
    send(&mut client, WsMessage::Ping(b"ping"[..].into())).await;
    match timeout(client.next()).await {
        Some(Ok(WsMessage::Pong(payload))) => assert_eq!(&payload[..], b"ping"),
        other => panic!("not a pong: {other:?}"),
    }
    send(&mut client, WsMessage::binary(&b"after"[..])).await;
    assert_eq!(read_binary(&mut client).await, b"after");
    // The extension closing closes the app's stream. The agent answers the
    // close.
    let normal = tungstenite::protocol::CloseFrame {
        code: tungstenite::protocol::frame::coding::CloseCode::Normal,
        reason: "".into(),
    };
    timeout(client.close(Some(normal))).await.unwrap();
    expect_close(&mut client, 1000).await;
    timeout(app.canceled.notified()).await;
    // Another session opens its own stream.
    let mut client = ws_open(port).await;
    assert_eq!(app.opens.lock().unwrap().len(), 2);
    drop(client.close(None).await);
    timeout(app.canceled.notified()).await;
    stop(agent).await;
}

#[tokio::test]
async fn websocket_upgrades_are_checked_before_the_app_hears_of_them() {
    let (app, port) = App::with_websocket_port().await;
    let agent = app.launch().await;
    app.turn_websocket_on(port).await;
    let forbidden = "HTTP/1.1 403 Forbidden\r\nconnection: close\r\ncontent-length: 0\r\n\r\n";
    let not_found = "HTTP/1.1 404 Not Found\r\nconnection: close\r\ncontent-length: 0\r\n\r\n";
    for (origin, path, answer) in [
        ("https://example.com", "/v1", forbidden),
        // The development build, which a release agent does not allow.
        (
            "chrome-extension://ngjnjkolmoemeghbpilkeiimhacfmkdp",
            "/v1",
            forbidden,
        ),
        // `Origin` before the path.
        ("https://example.com", "/", forbidden),
        (WS_ORIGIN, "/", not_found),
        (WS_ORIGIN, "/v1/", not_found),
        (WS_ORIGIN, "/v1?x=1", not_found),
    ] {
        assert_eq!(
            raw_upgrade(port, origin, path).await,
            answer,
            "{origin} {path}"
        );
    }
    // Another version: the agent completes the upgrade, and closes.
    let mut client = ws_connect(port, "moz-extension://a", "/v2").await.unwrap();
    assert_eq!(read_status(&mut client).await, status("update_required"));
    expect_close(&mut client, 1000).await;
    // A head over 8 KiB is closed without an answer.
    let padding = "x".repeat(8 * 1024);
    assert_eq!(raw_upgrade(port, &padding, "/v1").await, "");
    // So is one that does not finish within 5 seconds.
    let mut stream = TcpStream::connect(("127.0.0.1", port)).await.unwrap();
    stream.write_all(b"GET /v1 HTTP/1.1\r\n").await.unwrap();
    let mut answer = Vec::new();
    let _ = timeout(stream.read_to_end(&mut answer)).await;
    assert!(answer.is_empty());
    assert!(app.opens.lock().unwrap().is_empty());
    stop(agent).await;
}

#[tokio::test]
async fn websocket_messages_that_are_not_frames_end_the_session() {
    let (app, port) = App::with_websocket_port().await;
    let agent = app.launch().await;
    app.turn_websocket_on(port).await;
    for (message, code) in [
        (WsMessage::binary(Vec::new()), 1002),
        (WsMessage::binary(vec![7; MAX_FRAME + 1]), 1009),
        (WsMessage::text("x".repeat(MAX_FRAME + 1)), 1009),
    ] {
        let mut client = ws_open(port).await;
        send(&mut client, message).await;
        expect_close(&mut client, code).await;
        timeout(app.canceled.notified()).await;
    }
    stop(agent).await;
}

#[tokio::test]
async fn the_app_refusing_or_closing_a_websocket_session_is_passed_on() {
    let (app, port) = App::with_websocket_port().await;
    let agent = app.launch().await;
    app.turn_websocket_on(port).await;
    // The app refuses the stream.
    app.mode.store(9, Ordering::SeqCst);
    let mut client = ws_connect(port, WS_ORIGIN, "/v1").await.unwrap();
    assert_eq!(
        read_status(&mut client).await,
        status("integration_disabled")
    );
    expect_close(&mut client, 1000).await;
    // The app closes the stream.
    app.mode.store(0, Ordering::SeqCst);
    let mut client = ws_open(port).await;
    send(&mut client, WsMessage::binary(CLOSE_STREAM)).await;
    expect_close(&mut client, 1001).await;
    timeout(app.canceled.notified()).await;
    // The app sends a frame that is too large.
    app.mode.store(10, Ordering::SeqCst);
    let mut client = ws_open(port).await;
    expect_close(&mut client, 1001).await;
    timeout(app.canceled.notified()).await;
    stop(agent).await;
}

#[tokio::test]
async fn turning_websocket_off_ends_its_sessions_and_frees_the_port() {
    use protocol::BrowserListenerStatus::{Listening, PortInUse, Stopped};
    let (app, port) = App::with_websocket_port().await;
    let agent = app.launch().await;
    app.turn_websocket_on(port).await;
    let mut client = ws_open(port).await;
    app.websocket.send_replace(false);
    expect_close(&mut client, 1001).await;
    timeout(app.canceled.notified()).await;
    app.wait_listener(Stopped, port).await;
    // Another program takes the port.
    let held = std::net::TcpListener::bind(("127.0.0.1", port)).unwrap();
    app.websocket.send_replace(true);
    app.wait_listener(PortInUse, port).await;
    // The agent binds it once it is free.
    drop(held);
    app.wait_listener(Listening, port).await;
    let mut client = ws_open(port).await;
    send(&mut client, WsMessage::binary(&b"frame"[..])).await;
    assert_eq!(read_binary(&mut client).await, b"frame");
    // The agent stopping ends the session too.
    stop(agent).await;
    assert!(matches!(
        timeout(client.next()).await,
        None | Some(Err(_)) | Some(Ok(WsMessage::Close(_)))
    ));
    let statuses = app.listener_statuses.borrow().clone();
    assert_eq!(
        statuses
            .iter()
            .map(|status| (status.status(), status.port))
            .collect::<Vec<_>>(),
        [
            (Listening, port.into()),
            (Stopped, port.into()),
            (PortInUse, port.into()),
            (Listening, port.into()),
        ]
    );
}

#[tokio::test]
async fn an_app_that_predates_websocket_leaves_the_listener_off() {
    let (app, port) = App::with_websocket_port().await;
    app.mode.store(11, Ordering::SeqCst);
    let agent = app.launch().await;
    timeout(async {
        while app.transports_polls.load(Ordering::SeqCst) < 2 {
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
    })
    .await;
    let refused = TcpStream::connect(("127.0.0.1", port)).await.unwrap_err();
    assert_eq!(refused.kind(), std::io::ErrorKind::ConnectionRefused);
    assert!(app.listener_statuses.borrow().is_empty());
    // The agent serves the CLI as before.
    let mut stream = UnixStream::connect(&app.public).await.unwrap();
    write_json(
        &mut stream,
        json!({"type":"manage","tool":"authenticate","arguments":{}}),
    )
    .await;
    assert_eq!(
        timeout(read_json(&mut stream)).await["result"]["accounts"][0]["id"],
        "account"
    );
    stop(agent).await;
}
