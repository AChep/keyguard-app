//! The stream of a browser extension. Over native messaging, the agent
//! checks that the browser connector `keyguard-browser-host` connected; over
//! WebSocket, it checks the upgrade, see `browser_listener`. It then opens
//! one private connection to the app for the stream, and relays opaque
//! frames both ways: Noise messages that only the extension and the app can
//! read.
use crate::{
    app_client::AppClient,
    browser_listener::until,
    protocol::{BrowserOpenRequest, BrowserTransport, request, response},
    transport::{Accepted, BundledPeer, Endpoint},
};
use anyhow::{Result, ensure};
use bytes::{Buf, BytesMut};
use futures_util::{SinkExt, StreamExt};
use keyguard_cli_protocol::{
    browser::{BrowserRequest, Channel, Status, WebSocketPath, websocket_origin, websocket_path},
    errors::{INVALID_RESPONSE, UNAVAILABLE, UNVERIFIED_HOST, failure, stable_code},
    frame::BROWSER_MAX_FRAME,
};
use serde::Serialize;
use serde_json::json;
use std::{
    io,
    pin::Pin,
    task::{Context, Poll, ready},
    time::Duration,
};
use tokio::{
    io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt, ReadBuf},
    net::TcpStream,
    sync::watch,
};
use tokio_tungstenite::{
    WebSocketStream, accept_hdr_async_with_config,
    tungstenite::{
        self, Message,
        handshake::server::{ErrorResponse, Request, Response},
        http::{HeaderName, HeaderValue, StatusCode, header},
        protocol::{CloseFrame, WebSocketConfig, frame::coding::CloseCode},
    },
};

/// Opens the stream, then relays it until either side closes it. The
/// connector waits for the agent's answer before it sends a frame.
pub(super) async fn serve(
    mut accepted: Accepted,
    app: AppClient,
    request: BrowserRequest,
    endpoint: Endpoint,
) -> Result<()> {
    request.validate()?;
    // As for a CLI command: the connector is checked before the app hears of
    // it, while the app answers, and once more before the agent answers it.
    accepted.guard.revalidate().await?;
    let verified_host = accepted.bundled_peer == Some(BundledPeer::BrowserHost);
    if !verified_host {
        let executable_hidden = endpoint == Endpoint::FlatpakBrowser
            && accepted.bundled_peer.is_none()
            && accepted.guard.executable_hidden().await;
        if !accepts_unverified(endpoint, executable_hidden) {
            return super::reply(&mut accepted, &failure(UNVERIFIED_HOST)).await;
        }
    }
    let open = request::Request::BrowserOpen(BrowserOpenRequest {
        // The browser that started the connector. Without it, the caller is
        // the connector itself, which the app must not show as the browser.
        caller: accepted
            .relayed
            .then(|| std::mem::take(&mut accepted.caller)),
        origin: request.origin,
        verified_host,
        host_revision: request.host_revision,
        transport: BrowserTransport::NativeMessaging.into(),
    });
    let Some(opened) = super::while_connected(&mut accepted, app.open(open)).await? else {
        return Ok(());
    };
    let Ok((stream, response)) = opened else {
        return super::reply(&mut accepted, &failure(UNAVAILABLE)).await;
    };
    if let Some(code) = refusal_code(&response.0) {
        return super::reply(&mut accepted, &failure(code)).await;
    }
    // The relay does not watch the connector: from here on, Noise
    // authenticates the extension end to end.
    super::reply(&mut accepted, &json!({"ok":true})).await?;
    relay(accepted.stream, stream).await;
    Ok(())
}

/// The error code of a refused stream, or `None` once the app opened it.
fn refusal_code(response: &response::Response) -> Option<&str> {
    match response {
        response::Response::BrowserOpen(_) => None,
        response::Response::Error(error) => Some(stable_code(&error.code)),
        _ => Some(INVALID_RESPONSE),
    }
}

/// Whether a connector that the agent could not verify may open a stream.
/// The app is told that it is not verified; the extension's pairing stays
/// the gate.
fn accepts_unverified(endpoint: Endpoint, executable_hidden: bool) -> bool {
    match endpoint {
        // Inside Flatpak, the connector runs in a sandbox of its own: the
        // agent can not see its process.
        Endpoint::Public => is_flatpak(),
        // The copy in a Flatpak browser's folder. Its process may be in a
        // PID namespace that the agent can't see into; a copy that the agent
        // can read must be the bundled connector.
        Endpoint::FlatpakBrowser => executable_hidden,
    }
}

/// Whether this agent runs inside Flatpak, as the app that started it does.
/// Only the sandbox has `/.flatpak-info`. The `container` variable is not
/// checked: any process can set it.
fn is_flatpak() -> bool {
    cfg!(target_os = "linux") && std::path::Path::new("/.flatpak-info").exists()
}

/// Relays frames both ways until either side closes or sends a frame that
/// is not one Noise message, then closes both.
async fn relay(connector: impl AsyncRead + AsyncWrite, app: impl AsyncRead + AsyncWrite) {
    let (mut connector_read, mut connector_write) = tokio::io::split(connector);
    let (mut app_read, mut app_write) = tokio::io::split(app);
    // A frame read in part is lost when its read is canceled, so each
    // direction reads in a loop of its own and only ends with the relay.
    tokio::select! {
        _ = forward(&mut connector_read, &mut app_write) => {},
        _ = forward(&mut app_read, &mut connector_write) => {},
    }
}

/// Forwards whole frames until either side fails.
async fn forward(
    from: &mut (impl AsyncRead + Unpin),
    to: &mut (impl AsyncWrite + Unpin),
) -> Result<()> {
    loop {
        write_prefixed(to, read_frame(from).await?).await?;
    }
}

// WebSocket, see section 1.2 of `browserExtension/protocol/README.md`.

/// The time an upgrade has to finish.
const UPGRADE_TIMEOUT: Duration = Duration::from_secs(5);
/// Bounds the head of an upgrade request.
const MAX_HEAD: usize = 8 * 1024;
/// How long the agent waits for the app to open the stream. The extension
/// waits 35 seconds for a status.
const OPEN_TIMEOUT: Duration = Duration::from_secs(30);
/// How long closing a connection may take, its close handshake included.
const CLOSE_TIMEOUT: Duration = Duration::from_secs(1);

/// Serves a connection to the WebSocket listener: checks the upgrade,
/// opens the stream with the app, then relays its frames until either side
/// closes it, or WebSocket is turned off.
pub(crate) async fn serve_websocket(
    stream: TcpStream,
    app: AppClient,
    channel: Channel,
    mut enabled: watch::Receiver<bool>,
) {
    let mut upgrade = None;
    // The library's callback returns its error response unboxed.
    #[allow(clippy::result_large_err)]
    let callback = |request: &Request, response: Response| match check_upgrade(channel, request) {
        Upgrade::Refused(status) => Err(refused(status)),
        accepted => {
            upgrade = Some(accepted);
            Ok(response)
        }
    };
    let accept = accept_hdr_async_with_config(HeadLimit::new(stream), callback, Some(config()));
    let accepted = tokio::select! {
        accepted = tokio::time::timeout(UPGRADE_TIMEOUT, accept) => accepted,
        _ = until(&mut enabled, false) => return,
    };
    let Ok(Ok(mut socket)) = accepted else {
        return;
    };
    socket.get_mut().lift();
    let origin = match upgrade {
        Some(Upgrade::Session(origin)) => origin,
        Some(Upgrade::UpdateRequired) => return refuse(socket, Status::UpdateRequired).await,
        _ => return,
    };
    let open = request::Request::BrowserOpen(BrowserOpenRequest {
        // No process is looked up for a connection over TCP.
        caller: None,
        origin,
        verified_host: false,
        host_revision: 0,
        transport: BrowserTransport::Websocket.into(),
    });
    // The app's approvals end once the extension closes the connection,
    // as they do when a connector exits.
    let opened = tokio::select! {
        opened = tokio::time::timeout(OPEN_TIMEOUT, app.open(open)) => opened,
        end = until_end(&mut socket) => return close(socket, end).await,
        _ = until(&mut enabled, false) => return close(socket, Some(CloseCode::Away)).await,
    };
    let app_stream = match opened {
        Ok(Ok((stream, response))) => match refusal_code(&response.0) {
            None => stream,
            Some(code) => return refuse(socket, websocket_status(code)).await,
        },
        _ => return refuse(socket, Status::AppUnavailable).await,
    };
    if socket.send(status_message(Status::Ready)).await.is_err() {
        return;
    }
    let (mut to_extension, mut from_extension) = socket.split();
    let (mut from_app, mut to_app) = tokio::io::split(app_stream);
    let end = tokio::select! {
        end = extension_to_app(&mut from_extension, &mut to_app) => end,
        end = app_to_extension(&mut from_app, &mut to_extension) => end,
        _ = until(&mut enabled, false) => Some(CloseCode::Away),
    };
    // Closes the app's stream before the connection.
    drop((from_app, to_app));
    if let Ok(socket) = to_extension.reunite(from_extension) {
        close(socket, end).await;
    }
}

/// The session's connection: its head was limited until the upgrade.
type Socket = WebSocketStream<HeadLimit<TcpStream>>;

/// The limits of a message, text included: one Noise frame. A session
/// carries small messages, one at a time, so its buffers are small, and each
/// message is written at once.
fn config() -> WebSocketConfig {
    WebSocketConfig::default()
        .max_message_size(Some(BROWSER_MAX_FRAME))
        .max_frame_size(Some(BROWSER_MAX_FRAME))
        .read_buffer_size(8 * 1024)
        .write_buffer_size(0)
        .max_write_buffer_size(MAX_WRITE_BUFFER)
}

/// Bounds what the agent buffers for an extension that doesn't read: the
/// library queues a pong for each ping. A full buffer keeps one pong
/// pending and fails a message. It holds a frame of the largest size, its
/// header of up to 14 bytes included, and as much again of pongs and the
/// close.
const MAX_WRITE_BUFFER: usize = 2 * (BROWSER_MAX_FRAME + 14);

/// What the agent does with an upgrade request.
#[derive(Debug, PartialEq, Eq)]
enum Upgrade {
    /// `/v1`: a session for the extension of this origin.
    Session(String),
    /// Another version: the agent completes the upgrade, sends
    /// `update_required` and closes.
    UpdateRequired,
    /// Plain HTTP, without a body.
    Refused(StatusCode),
}

/// Checks the `Origin`, then the path of an upgrade. The `Host` is not
/// checked: the `Origin` allowlist already refuses web pages, DNS-rebound
/// ones included, and a local program can send any `Host`.
fn check_upgrade(channel: Channel, request: &Request) -> Upgrade {
    let Some(origin) =
        only_header(request, header::ORIGIN).and_then(|origin| websocket_origin(channel, origin))
    else {
        return Upgrade::Refused(StatusCode::FORBIDDEN);
    };
    // The path as written, query included. An absolute target is not a path.
    let uri = request.uri();
    let target = uri
        .path_and_query()
        .filter(|_| uri.scheme().is_none() && uri.authority().is_none())
        .map_or("", |target| target.as_str());
    match websocket_path(target) {
        WebSocketPath::Supported => Upgrade::Session(origin.to_owned()),
        WebSocketPath::Unsupported => Upgrade::UpdateRequired,
        WebSocketPath::NotFound => Upgrade::Refused(StatusCode::NOT_FOUND),
    }
}

/// The value of a header that the request has exactly once.
fn only_header(request: &Request, name: HeaderName) -> Option<&str> {
    let mut values = request.headers().get_all(name).into_iter();
    match (values.next(), values.next()) {
        (Some(value), None) => value.to_str().ok(),
        _ => None,
    }
}

/// A refused upgrade: no body, and no CORS headers.
fn refused(status: StatusCode) -> ErrorResponse {
    let mut response = ErrorResponse::new(None);
    *response.status_mut() = status;
    let headers = response.headers_mut();
    headers.insert(header::CONNECTION, HeaderValue::from_static("close"));
    headers.insert(header::CONTENT_LENGTH, HeaderValue::from_static("0"));
    response
}

/// The status of a stream that the app refused with `code`. A WebSocket
/// session never gets `unverified_host`.
fn websocket_status(code: &str) -> Status {
    match Status::of_refusal(code) {
        Status::UnverifiedHost => Status::AppUnavailable,
        status => status,
    }
}

/// The text message of a status, as the connector writes it.
fn status_message(status: Status) -> Message {
    #[derive(Serialize)]
    #[serde(tag = "type", rename = "status")]
    struct StatusMessage {
        status: Status,
    }
    let text = serde_json::to_string(&StatusMessage { status });
    Message::text(text.expect("a status serializes"))
}

/// Sends a status other than `ready`, then closes.
async fn refuse(mut socket: Socket, status: Status) {
    let sent = tokio::time::timeout(CLOSE_TIMEOUT, socket.send(status_message(status))).await;
    if matches!(sent, Ok(Ok(()))) {
        close(socket, Some(CloseCode::Normal)).await;
    }
}

/// Closes with `code`, or answers the extension's close without one. The
/// agent then reads until the extension closes too: if it closed at once,
/// a message that the extension sent last could make the system reset the
/// connection, which can discard the close before the extension reads it.
async fn close(mut socket: Socket, code: Option<CloseCode>) {
    let _ = tokio::time::timeout(CLOSE_TIMEOUT, async {
        let frame = code.map(|code| CloseFrame {
            code,
            reason: "".into(),
        });
        let _ = socket.close(frame).await;
        // After the extension's close, `close` fails without sending the
        // reply that the library queued.
        let _ = socket.flush().await;
        let stream = socket.get_mut();
        let _ = stream.shutdown().await;
        let _ = tokio::io::copy(stream, &mut tokio::io::sink()).await;
    })
    .await;
}

/// A message from the extension, as the relay reads it.
#[derive(Debug, PartialEq, Eq)]
enum Incoming {
    /// A Noise frame.
    Frame(tungstenite::Bytes),
    /// A text message, of any content, or a WebSocket ping or pong.
    Ignored,
    /// The connection ends: closed with this code, or without one when the
    /// extension closed it.
    End(Option<CloseCode>),
}

impl Incoming {
    fn read(message: Option<Result<Message, tungstenite::Error>>) -> Self {
        use tungstenite::Error;
        let message = match message {
            Some(Ok(message)) => message,
            // A message over the limits of `config`: no larger frame passes.
            Some(Err(Error::Capacity(_))) => return Self::End(Some(CloseCode::Size)),
            Some(Err(Error::Protocol(_) | Error::Utf8(_))) => {
                return Self::End(Some(CloseCode::Protocol));
            }
            None | Some(Err(_)) => return Self::End(None),
        };
        match message {
            Message::Binary(frame) if frame.is_empty() => Self::End(Some(CloseCode::Protocol)),
            Message::Binary(frame) => Self::Frame(frame),
            Message::Text(_) | Message::Ping(_) | Message::Pong(_) | Message::Frame(_) => {
                Self::Ignored
            }
            // The library answers it.
            Message::Close(_) => Self::End(None),
        }
    }
}

/// Reads the extension's messages until the connection ends, before the
/// session is ready: a Noise frame is not expected yet.
async fn until_end(socket: &mut Socket) -> Option<CloseCode> {
    loop {
        match Incoming::read(socket.next().await) {
            Incoming::Ignored => {}
            Incoming::Frame(_) => return Some(CloseCode::Protocol),
            Incoming::End(code) => return code,
        }
    }
}

/// Passes the extension's frames on to the app, until the connection ends:
/// the code to close it with.
async fn extension_to_app(
    from: &mut (impl futures_util::Stream<Item = Result<Message, tungstenite::Error>> + Unpin),
    to: &mut (impl AsyncWrite + Unpin),
) -> Option<CloseCode> {
    loop {
        match Incoming::read(from.next().await) {
            Incoming::Frame(frame) => {
                if write_prefixed(to, frame).await.is_err() {
                    return Some(CloseCode::Away);
                }
            }
            Incoming::Ignored => {}
            Incoming::End(code) => return code,
        }
    }
}

/// Writes a frame behind its length, without copying it: one vectored write
/// where the stream supports it. Unlike `write_browser_frame`, it doesn't
/// check the size again: [`read_frame`] checks a frame it read, and over
/// WebSocket, the library bounds a message and [`Incoming::read`] ends the
/// session on an empty one.
async fn write_prefixed(
    to: &mut (impl AsyncWrite + Unpin),
    frame: tungstenite::Bytes,
) -> io::Result<()> {
    let length = (frame.len() as u32).to_be_bytes();
    to.write_all_buf(&mut Buf::chain(length.as_slice(), frame))
        .await
}

/// Passes the app's frames on to the extension, until the app closes the
/// stream or sends a frame that is not one Noise message: `1001`.
async fn app_to_extension(
    from: &mut (impl AsyncRead + Unpin),
    to: &mut (impl futures_util::Sink<Message, Error = tungstenite::Error> + Unpin),
) -> Option<CloseCode> {
    loop {
        let Ok(frame) = read_frame(from).await else {
            return Some(CloseCode::Away);
        };
        if to.send(Message::Binary(frame)).await.is_err() {
            return None;
        }
    }
}

/// Reads one frame into a buffer of its own, which the next write then
/// holds. Not cancel safe: a frame read in part is lost.
async fn read_frame(from: &mut (impl AsyncRead + Unpin)) -> Result<tungstenite::Bytes> {
    let size = from.read_u32().await? as usize;
    ensure!((1..=BROWSER_MAX_FRAME).contains(&size), "invalid_frame");
    let mut frame = BytesMut::zeroed(size);
    from.read_exact(&mut frame).await?;
    Ok(frame.freeze())
}

/// A connection that reads at most [`MAX_HEAD`] bytes until it is lifted:
/// the head of an upgrade request. The library reads up to 64 KiB.
struct HeadLimit<S> {
    inner: S,
    /// The bytes left to read, until lifted.
    remaining: Option<usize>,
}

impl<S> HeadLimit<S> {
    fn new(inner: S) -> Self {
        Self {
            inner,
            remaining: Some(MAX_HEAD),
        }
    }

    /// Ends the limit, once the upgrade is done.
    fn lift(&mut self) {
        self.remaining = None;
    }
}

impl<S: AsyncRead + Unpin> AsyncRead for HeadLimit<S> {
    fn poll_read(
        mut self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &mut ReadBuf<'_>,
    ) -> Poll<io::Result<()>> {
        let Some(remaining) = self.remaining else {
            return Pin::new(&mut self.inner).poll_read(cx, buf);
        };
        if remaining == 0 {
            return Poll::Ready(Err(io::Error::new(
                io::ErrorKind::InvalidData,
                "request_head_too_large",
            )));
        }
        let mut chunk = [0; 1024];
        let size = remaining.min(buf.remaining()).min(chunk.len());
        let mut limited = ReadBuf::new(&mut chunk[..size]);
        ready!(Pin::new(&mut self.inner).poll_read(cx, &mut limited))?;
        let read = limited.filled();
        buf.put_slice(read);
        self.remaining = Some(remaining - read.len());
        Poll::Ready(Ok(()))
    }
}

impl<S: AsyncWrite + Unpin> AsyncWrite for HeadLimit<S> {
    fn poll_write(
        mut self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &[u8],
    ) -> Poll<io::Result<usize>> {
        Pin::new(&mut self.inner).poll_write(cx, buf)
    }

    fn poll_flush(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        Pin::new(&mut self.inner).poll_flush(cx)
    }

    fn poll_shutdown(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        Pin::new(&mut self.inner).poll_shutdown(cx)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::protocol::{BrowserOpenResponse, CliResponse, ErrorResponse};
    use keyguard_agent_ipc::launch::{AUTH_TOKEN_LEN, AuthToken};
    use keyguard_cli_protocol::frame::{read_browser_frame, write_browser_frame};
    use serde_json::Value;
    use tokio::{
        io::{DuplexStream, duplex},
        net::TcpListener,
        time::Instant,
    };

    /// A relay between a connector and the app, and their ends of it.
    fn relayed() -> (DuplexStream, DuplexStream, tokio::task::JoinHandle<()>) {
        let (connector, agent_connector) = duplex(4 * BROWSER_MAX_FRAME);
        let (app, agent_app) = duplex(4 * BROWSER_MAX_FRAME);
        let relay = tokio::spawn(relay(agent_connector, agent_app));
        (connector, app, relay)
    }

    async fn assert_closed(stream: &mut DuplexStream) {
        assert!(stream.read_u8().await.is_err());
    }

    #[tokio::test]
    async fn frames_are_relayed_both_ways_unchanged() {
        let (mut connector, mut app, relay) = relayed();
        // The app writes first: it pushes events as well as it answers.
        write_browser_frame(&mut app, b"event").await.unwrap();
        assert_eq!(
            &read_browser_frame(&mut connector).await.unwrap()[..],
            b"event"
        );
        let largest = vec![7; BROWSER_MAX_FRAME];
        write_browser_frame(&mut connector, &largest).await.unwrap();
        write_browser_frame(&mut connector, b"second")
            .await
            .unwrap();
        assert_eq!(read_browser_frame(&mut app).await.unwrap()[..], largest);
        assert_eq!(&read_browser_frame(&mut app).await.unwrap()[..], b"second");
        write_browser_frame(&mut app, b"answer").await.unwrap();
        assert_eq!(
            &read_browser_frame(&mut connector).await.unwrap()[..],
            b"answer"
        );
        // Either side closing closes the other.
        drop(connector);
        assert_closed(&mut app).await;
        relay.await.unwrap();
    }

    #[tokio::test]
    async fn a_frame_read_in_part_survives_frames_the_other_way() {
        let frame = b"partial";
        let mut bytes = (frame.len() as u32).to_be_bytes().to_vec();
        bytes.extend_from_slice(frame);
        // Part of the length, then the length and part of the frame.
        for split in [2, 4 + 3] {
            for from_connector in [true, false] {
                let (mut connector, mut app, relay) = relayed();
                let (from, to) = if from_connector {
                    (&mut connector, &mut app)
                } else {
                    (&mut app, &mut connector)
                };
                from.write_all(&bytes[..split]).await.unwrap();
                // Frames the other way still pass. However a relay polls its
                // two directions, the second frame comes while the first
                // frame is read in part.
                for other in [&b"first"[..], b"second"] {
                    write_browser_frame(to, other).await.unwrap();
                    assert_eq!(&read_browser_frame(from).await.unwrap()[..], other);
                }
                from.write_all(&bytes[split..]).await.unwrap();
                write_browser_frame(from, b"next").await.unwrap();
                assert_eq!(&read_browser_frame(to).await.unwrap()[..], frame);
                assert_eq!(&read_browser_frame(to).await.unwrap()[..], b"next");
                drop(connector);
                assert_closed(&mut app).await;
                relay.await.unwrap();
            }
        }
    }

    #[tokio::test]
    async fn an_oversized_frame_closes_both_sides() {
        for from_connector in [true, false] {
            let (mut connector, mut app, relay) = relayed();
            let (from, to) = if from_connector {
                (&mut connector, &mut app)
            } else {
                (&mut app, &mut connector)
            };
            from.write_u32(BROWSER_MAX_FRAME as u32 + 1).await.unwrap();
            assert_closed(to).await;
            assert_closed(from).await;
            relay.await.unwrap();
        }
    }

    #[tokio::test]
    async fn the_app_closing_closes_the_connector() {
        let (mut connector, app, relay) = relayed();
        drop(app);
        assert_closed(&mut connector).await;
        relay.await.unwrap();
    }

    /// The paused clock advances to the next timer once nothing else is left to do.
    #[tokio::test(start_paused = true)]
    async fn an_upgrade_that_does_not_finish_is_closed_without_an_answer() {
        let listener = TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
        let mut client = TcpStream::connect(listener.local_addr().unwrap())
            .await
            .unwrap();
        client.write_all(b"GET /v1 HTTP/1.1\r\n").await.unwrap();
        let (stream, _) = listener.accept().await.unwrap();
        let directory = tempfile::tempdir().unwrap();
        let app = AppClient {
            socket: directory.path().join("missing.sock"),
            pid: std::process::id(),
            token: AuthToken::from_bytes([0; AUTH_TOKEN_LEN]),
        };
        let (_enabled, enabled) = watch::channel(true);
        let started = Instant::now();
        serve_websocket(stream, app, Channel::Production, enabled).await;
        let elapsed = started.elapsed();
        assert!(
            elapsed >= Duration::from_secs(5) && elapsed < Duration::from_secs(6),
            "{elapsed:?}"
        );
        let mut answer = Vec::new();
        // The system may reset the connection rather than end it.
        let _ = client.read_to_end(&mut answer).await;
        assert!(answer.is_empty());
    }

    #[test]
    fn unverified_connectors_need_a_hidden_process_in_a_flatpak_browser() {
        assert!(accepts_unverified(Endpoint::FlatpakBrowser, true));
        // Its executable differs from the bundled connector.
        assert!(!accepts_unverified(Endpoint::FlatpakBrowser, false));
        // Never on the agent's own socket, unless the agent runs in Flatpak.
        for hidden in [true, false] {
            assert_eq!(accepts_unverified(Endpoint::Public, hidden), is_flatpak());
        }
    }

    #[test]
    fn only_an_opened_stream_is_relayed() {
        let opened = response::Response::BrowserOpen(BrowserOpenResponse {});
        assert_eq!(refusal_code(&opened), None);
        let error = |code: &str| response::Response::Error(ErrorResponse { code: code.into() });
        assert_eq!(
            refusal_code(&error("integration_disabled")),
            Some("integration_disabled")
        );
        assert_eq!(
            refusal_code(&error("too_many_sessions")),
            Some("too_many_sessions")
        );
        assert_eq!(refusal_code(&error("Secret /path")), Some("request_failed"));
        let other = response::Response::Cli(CliResponse { result: Vec::new() });
        assert_eq!(refusal_code(&other), Some(INVALID_RESPONSE));
    }

    /// `browserExtension/protocol/vectors/websocket.json`, which the app and
    /// the extension check as well.
    fn websocket_vectors() -> Value {
        let path = concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../../browserExtension/protocol/vectors/websocket.json"
        );
        serde_json::from_str(&std::fs::read_to_string(path).unwrap()).unwrap()
    }

    fn upgrade_request(origin: Option<&str>, target: &str) -> Request {
        let mut request = Request::builder().uri(target);
        if let Some(origin) = origin {
            request = request.header(header::ORIGIN, origin);
        }
        request.body(()).unwrap()
    }

    #[test]
    fn upgrades_match_the_vectors() {
        let vectors = websocket_vectors();
        let upgrades = vectors["upgrades"].as_array().unwrap();
        let session_origins = vectors["session_origins"].as_object().unwrap();
        assert!(!upgrades.is_empty());
        for case in upgrades {
            let channel = match case["channel"].as_str().unwrap() {
                "production" => Channel::Production,
                "dev" => Channel::Dev,
                other => panic!("unknown channel {other}"),
            };
            let request = upgrade_request(case["origin"].as_str(), case["path"].as_str().unwrap());
            let expected = match case["result"].as_str().unwrap() {
                "accept" => {
                    // The header as written, unless the vectors name another.
                    let origin = case["origin"].as_str().unwrap();
                    let session = session_origins
                        .get(origin)
                        .map_or(origin, |session| session.as_str().unwrap());
                    Upgrade::Session(session.to_owned())
                }
                "update_required" => Upgrade::UpdateRequired,
                "403" => Upgrade::Refused(StatusCode::FORBIDDEN),
                "404" => Upgrade::Refused(StatusCode::NOT_FOUND),
                other => panic!("unknown result {other}"),
            };
            assert_eq!(check_upgrade(channel, &request), expected, "{case}");
        }
    }

    #[test]
    fn upgrades_name_one_origin_and_a_path() {
        const ORIGIN: &str = "chrome-extension://pbgoonibllaljhcpadklliddccmhdehh";
        let check = |request| check_upgrade(Channel::Production, &request);
        assert_eq!(
            check(upgrade_request(Some(ORIGIN), "/v1")),
            Upgrade::Session(ORIGIN.into())
        );
        // Twice, even the same.
        let mut request = upgrade_request(Some(ORIGIN), "/v1");
        let value = request.headers()[header::ORIGIN].clone();
        request.headers_mut().append(header::ORIGIN, value);
        assert_eq!(check(request), Upgrade::Refused(StatusCode::FORBIDDEN));
        // An absolute target.
        assert_eq!(
            check(upgrade_request(Some(ORIGIN), "http://127.0.0.1:27584/v1")),
            Upgrade::Refused(StatusCode::NOT_FOUND)
        );
    }

    #[test]
    fn refusals_are_plain() {
        let response = refused(StatusCode::NOT_FOUND);
        assert_eq!(response.status(), StatusCode::NOT_FOUND);
        assert_eq!(response.body(), &None);
        let headers: Vec<_> = response.headers().keys().map(HeaderName::as_str).collect();
        assert_eq!(headers, ["connection", "content-length"]);
    }

    #[test]
    fn statuses_match_the_vectors() {
        let vectors = websocket_vectors();
        let cases = vectors["control"]["status"].as_array().unwrap();
        let statuses = [
            Status::Ready,
            Status::AppUnavailable,
            Status::IntegrationDisabled,
            Status::TooManySessions,
            Status::UpdateRequired,
        ];
        assert_eq!(cases.len(), statuses.len());
        for status in statuses {
            let case = cases
                .iter()
                .find(|case| case["status"] == status.as_str())
                .unwrap_or_else(|| panic!("{status:?}"));
            assert_eq!(
                status_message(status),
                Message::text(case["text"].as_str().unwrap())
            );
        }
        // Never over WebSocket.
        assert_eq!(websocket_status(UNVERIFIED_HOST), Status::AppUnavailable);
        assert_eq!(websocket_status("update_required"), Status::UpdateRequired);
    }

    #[test]
    fn control_messages_match_the_vectors() {
        let vectors = websocket_vectors();
        let control_vectors = &vectors["control"];
        assert_eq!(control_vectors["max_message_bytes"], BROWSER_MAX_FRAME);
        let config = config();
        assert_eq!(config.max_message_size, Some(BROWSER_MAX_FRAME));
        assert_eq!(config.max_frame_size, Some(BROWSER_MAX_FRAME));
        let ping = control_vectors["ping"].as_str().unwrap();
        let read = |text: &str| Incoming::read(Some(Ok(Message::text(text))));
        assert_eq!(read(ping), Incoming::Ignored);
        for text in control_vectors["agent_ignores"].as_array().unwrap() {
            assert_eq!(read(text.as_str().unwrap()), Incoming::Ignored, "{text}");
        }
    }

    #[test]
    fn pongs_to_an_extension_that_does_not_read_are_bounded() {
        use std::io::{Cursor, Read, Write};
        use tungstenite::{Error, WebSocket, protocol::Role};
        /// Reads `pings`, and never takes a write.
        struct Stalled(Cursor<Vec<u8>>);
        impl Read for Stalled {
            fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
                Read::read(&mut self.0, buf)
            }
        }
        impl Write for Stalled {
            fn write(&mut self, _: &[u8]) -> io::Result<usize> {
                Err(io::ErrorKind::WouldBlock.into())
            }
            fn flush(&mut self) -> io::Result<()> {
                Ok(())
            }
        }
        let socket = |pings: usize| {
            // A masked ping of 125 bytes, the largest, with a zero mask.
            let ping = [&[0x89, 0x80 | 125, 0, 0, 0, 0][..], &[0; 125]].concat();
            let stream = Stalled(Cursor::new(ping.repeat(pings)));
            let mut socket = WebSocket::from_raw_socket(stream, Role::Server, Some(config()));
            for _ in 0..pings {
                assert!(matches!(socket.read(), Ok(Message::Ping(_))));
            }
            socket
        };
        let largest = || Message::binary(vec![7; BROWSER_MAX_FRAME]);
        // A frame of the largest size is queued.
        let error = socket(0).write(largest()).unwrap_err();
        assert!(matches!(error, Error::Io(error) if error.kind() == io::ErrorKind::WouldBlock));
        // Pongs fill the buffer, but no further.
        let error = socket(4 * 1024).write(largest()).unwrap_err();
        assert!(matches!(error, Error::WriteBufferFull(_)), "{error:?}");
    }

    #[test]
    fn messages_from_the_extension_are_frames_or_end_the_session() {
        use tungstenite::{
            Bytes,
            error::{CapacityError, ProtocolError},
        };
        let read = |message| Incoming::read(Some(Ok(message)));
        assert_eq!(
            read(Message::binary(&b"frame"[..])),
            Incoming::Frame(Bytes::from_static(b"frame"))
        );
        assert_eq!(
            read(Message::binary(Bytes::new())),
            Incoming::End(Some(CloseCode::Protocol))
        );
        assert_eq!(read(Message::text(r#"{"type":"ping"}"#)), Incoming::Ignored);
        assert_eq!(read(Message::Ping(Bytes::new())), Incoming::Ignored);
        assert_eq!(read(Message::Pong(Bytes::new())), Incoming::Ignored);
        assert_eq!(read(Message::Close(None)), Incoming::End(None));
        let capacity = tungstenite::Error::Capacity(CapacityError::MessageTooLong {
            size: BROWSER_MAX_FRAME + 1,
            max_size: BROWSER_MAX_FRAME,
        });
        assert_eq!(
            Incoming::read(Some(Err(capacity))),
            Incoming::End(Some(CloseCode::Size))
        );
        let protocol = tungstenite::Error::Protocol(ProtocolError::UnmaskedFrameFromClient);
        assert_eq!(
            Incoming::read(Some(Err(protocol))),
            Incoming::End(Some(CloseCode::Protocol))
        );
        assert_eq!(
            Incoming::read(Some(Err(tungstenite::Error::ConnectionClosed))),
            Incoming::End(None)
        );
        assert_eq!(Incoming::read(None), Incoming::End(None));
    }

    #[tokio::test]
    async fn the_head_of_an_upgrade_is_limited_until_lifted() {
        let (mut client, agent) = duplex(4 * MAX_HEAD);
        let mut agent = HeadLimit::new(agent);
        client.write_all(&[7; 2 * MAX_HEAD]).await.unwrap();
        let mut head = vec![0; MAX_HEAD];
        agent.read_exact(&mut head).await.unwrap();
        assert!(agent.read_u8().await.is_err());
        agent.lift();
        let mut rest = vec![0; MAX_HEAD];
        agent.read_exact(&mut rest).await.unwrap();
        // Writes pass through.
        agent.write_all(b"answer").await.unwrap();
        let mut answer = [0; 6];
        client.read_exact(&mut answer).await.unwrap();
        assert_eq!(&answer, b"answer");
    }

    #[tokio::test]
    async fn frames_are_written_and_read_behind_their_length() {
        let (mut from, mut to) = duplex(4 * BROWSER_MAX_FRAME);
        for frame in [&b"x"[..], &[7; BROWSER_MAX_FRAME]] {
            let frame = tungstenite::Bytes::copy_from_slice(frame);
            write_prefixed(&mut from, frame.clone()).await.unwrap();
            assert_eq!(read_frame(&mut to).await.unwrap(), frame);
        }
        for size in [0, BROWSER_MAX_FRAME as u32 + 1] {
            from.write_u32(size).await.unwrap();
            assert!(read_frame(&mut to).await.is_err());
        }
    }
}
