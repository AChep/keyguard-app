//! QR-initiated FIDO hybrid tunnels. One phone reserves a tunnel and one browser
//! may join it. Neither WebSocket participates in the sync protocol.

use std::collections::HashMap;
use std::net::IpAddr;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use axum::Extension;
use axum::extract::State;
use axum::extract::ws::{CloseFrame, Message, WebSocket, WebSocketUpgrade, close_code};
use axum::http::{HeaderValue, StatusCode, Uri};
use axum::response::Response;
use tokio::sync::oneshot;
use tokio::time::{Instant, sleep_until, timeout, timeout_at};

use crate::limits::{
    ConnectionBudget, ConnectionLimiter, ConnectionPermit, EgressBudget, RequestAllowance,
};
use crate::metrics::Counter;
use crate::protocol::{decode_hex, encode_hex, message_len};
use crate::{AppState, ClientKey, Config, MAX_FRAME_BYTES, lock, stopping};

type TunnelId = [u8; 16];
type RoutingId = [u8; 3];
type Registry = Arc<Mutex<HashMap<TunnelId, Tunnel>>>;

struct Tunnel {
    routing: RoutingId,
    browser: Option<oneshot::Sender<Peer>>,
}

/// The upgrade owns the reservation even before either socket starts reading.
/// Dropping a failed upgrade or a finished session frees the ID.
struct Reservation {
    tunnels: Registry,
    id: TunnelId,
    browser: oneshot::Receiver<Peer>,
}

impl Drop for Reservation {
    fn drop(&mut self) {
        lock(&self.tunnels).remove(&self.id);
    }
}

pub(crate) struct Cable {
    tunnels: Registry,
    phones: Arc<ConnectionLimiter>,
    pub(crate) connections: Arc<ConnectionLimiter>,
    pub(crate) requests: RequestAllowance,
    egress: Mutex<EgressBudget>,
    pub(crate) pairs: Counter,
    pub(crate) bytes: Counter,
    pub(crate) expired: Counter,
}

impl Cable {
    pub(crate) fn new(config: &Config, now: Instant) -> Self {
        Self {
            tunnels: Registry::default(),
            // Leave room for browsers, including pairs sharing a public address.
            // With a per-address limit of one, peers must use different addresses.
            phones: Arc::new(ConnectionLimiter::new(
                (config.max_conns_per_ip / 2).max(1),
                config.cable_max_conns / 2,
            )),
            connections: Arc::new(ConnectionLimiter::new(
                config.max_conns_per_ip,
                config.cable_max_conns,
            )),
            requests: RequestAllowance::new(
                config.ws_requests_per_sec,
                config.ws_total_per_sec,
                now,
            ),
            egress: Mutex::new(EgressBudget::new(config.egress_bytes_per_sec, now)),
            pairs: Counter::default(),
            bytes: Counter::default(),
            expired: Counter::default(),
        }
    }

    fn reserve(&self, id: TunnelId) -> Result<(Reservation, RoutingId), StatusCode> {
        let mut tunnels = lock(&self.tunnels);
        let std::collections::hash_map::Entry::Vacant(slot) = tunnels.entry(id) else {
            return Err(StatusCode::CONFLICT);
        };
        let routing = rand::random();
        let (send, receive) = oneshot::channel();
        slot.insert(Tunnel {
            routing,
            browser: Some(send),
        });
        Ok((
            Reservation {
                tunnels: Arc::clone(&self.tunnels),
                id,
                browser: receive,
            },
            routing,
        ))
    }

    // Claim before replying 101. A second browser cannot replace the first.
    fn claim(&self, id: TunnelId, routing: RoutingId) -> Result<oneshot::Sender<Peer>, StatusCode> {
        lock(&self.tunnels)
            .get_mut(&id)
            .filter(|tunnel| tunnel.routing == routing)
            .and_then(|tunnel| tunnel.browser.take())
            .ok_or(StatusCode::NOT_FOUND)
    }

    /// Forward until either peer closes or a limit is reached. Return the close code for both peers.
    async fn forward(&self, phone: &mut Peer, browser: &mut Peer, send_timeout: Duration) -> u16 {
        loop {
            let (frame, key, destination) = tokio::select! {
                frame = phone.binary() => (frame, phone.key, &mut browser.socket),
                frame = browser.binary() => (frame, browser.key, &mut phone.socket),
            };
            let data = match frame {
                Ok(data) => data,
                Err(code) => return code,
            };
            let size = data.len();
            if lock(&self.egress)
                .try_spend(key, size, Instant::now())
                .is_err()
            {
                return close_code::POLICY;
            }
            // One write at a time bounds buffering and preserves message boundaries.
            let send = destination.send(Message::Binary(data));
            let Ok(Ok(())) = timeout(send_timeout, send).await else {
                return close_code::ERROR;
            };
            self.bytes.add(size as u64);
        }
    }
}

// CTAP specifies lowercase. Some browsers use uppercase for the same bytes.
fn hex<const N: usize>(text: &str) -> Result<[u8; N], StatusCode> {
    if text.len() != 2 * N {
        return Err(StatusCode::BAD_REQUEST);
    }
    decode_hex(text)
        .or_else(|| decode_hex(&text.to_ascii_lowercase()))
        .ok_or(StatusCode::BAD_REQUEST)
}

pub(crate) async fn upgrade(
    State(state): State<Arc<AppState>>,
    Extension(ClientKey(key)): Extension<ClientKey>,
    uri: Uri,
    ws: WebSocketUpgrade,
) -> Result<Response, StatusCode> {
    let cable = state.cable.as_ref().ok_or(StatusCode::NOT_FOUND)?;
    let ws = ws
        .protocols(["fido.cable"])
        .read_buffer_size(4096)
        .max_frame_size(MAX_FRAME_BYTES)
        .max_message_size(MAX_FRAME_BYTES)
        .write_buffer_size(0)
        .max_write_buffer_size(MAX_FRAME_BYTES * 2);
    if ws.selected_protocol().is_none() || uri.query().is_some() {
        return Err(StatusCode::BAD_REQUEST);
    }
    let acquire = |limiter: &Arc<ConnectionLimiter>| {
        limiter.acquire(Some(key)).map_err(|reason| {
            state.metrics.cable_refusals[reason as usize].inc();
            reason.status()
        })
    };
    let budget = ConnectionBudget::new(
        state.config.msgs_per_sec,
        state.config.bytes_per_sec,
        Instant::now(),
    );
    let peer = move |socket, permit| Peer {
        socket,
        key,
        budget,
        _permit: permit,
    };

    if let Some(id) = uri.path().strip_prefix("/cable/new/") {
        let id = hex(id)?;
        let phone = acquire(&cable.phones)?;
        let permit = acquire(&cable.connections)?;
        let (reservation, routing) = cable.reserve(id)?;
        let mut response = ws.on_upgrade(move |socket| async move {
            let _phone = phone;
            run(&state, peer(socket, permit), reservation).await;
        });
        response.headers_mut().insert(
            "x-cable-routing-id",
            HeaderValue::try_from(encode_hex(&routing)).expect("hex header"),
        );
        Ok(response)
    } else {
        let (routing, id) = uri
            .path()
            .strip_prefix("/cable/connect/")
            .and_then(|path| path.split_once('/'))
            .ok_or(StatusCode::BAD_REQUEST)?;
        let permit = acquire(&cable.connections)?;
        let browser = cable.claim(hex(id)?, hex(routing)?)?;
        Ok(ws.on_upgrade(move |socket| async move {
            _ = browser.send(peer(socket, permit));
        }))
    }
}

struct Peer {
    socket: WebSocket,
    key: IpAddr,
    budget: ConnectionBudget,
    _permit: ConnectionPermit,
}

impl Peer {
    // Control frames stay local. Reading again flushes the codec's automatic pong.
    async fn binary(&mut self) -> Result<axum::body::Bytes, u16> {
        loop {
            let Some(Ok(message)) = self.socket.recv().await else {
                return Err(close_code::ERROR);
            };
            // A close ends the stream even when the last message used the entire budget.
            if !matches!(message, Message::Close(_)) {
                self.budget
                    .try_spend(message_len(&message), Instant::now())
                    .map_err(|_| close_code::POLICY)?;
            }
            match message {
                Message::Close(frame) => return Err(frame.map_or(close_code::ERROR, |f| f.code)),
                Message::Text(_) => return Err(close_code::UNSUPPORTED),
                Message::Ping(_) | Message::Pong(_) => continue,
                Message::Binary(data) => return Ok(data),
            }
        }
    }

    async fn close(&mut self, code: u16) {
        // If the peer sent close first the codec already queued its reply.
        _ = self
            .socket
            .send(Message::Close(Some(CloseFrame {
                code,
                reason: "".into(),
            })))
            .await;
        while let Some(Ok(_)) = self.socket.recv().await {}
    }
}

async fn run(state: &AppState, mut phone: Peer, mut reservation: Reservation) {
    let cable = state.cable.as_ref().expect("tunnel route enabled");
    let mut shutdown = state.shutdown.clone();
    let deadline = Instant::now() + state.config.timeouts.cable;
    let mut browser = None;
    let session = async {
        // The browser speaks first. There is nothing to buffer while it connects.
        let joined = tokio::select! {
            peer = &mut reservation.browser => match peer {
                Ok(peer) => peer,
                Err(_) => return close_code::ERROR,
            },
            frame = phone.binary() => return frame.err().unwrap_or(close_code::POLICY),
        };
        cable.pairs.inc();
        let browser = browser.insert(joined);
        cable
            .forward(&mut phone, browser, state.config.timeouts.send)
            .await
    };
    let code = tokio::select! {
        biased;
        () = stopping(&mut shutdown) => close_code::AWAY,
        () = sleep_until(deadline) => {
            cable.expired.inc();
            close_code::AWAY
        },
        code = session => code,
    };
    drop(reservation);
    let mut close_deadline = Instant::now() + Duration::from_secs(1);
    if let Some(stop) = *shutdown.borrow() {
        close_deadline = close_deadline.min(stop);
    }
    _ = timeout_at(close_deadline, async {
        tokio::join!(phone.close(code), async {
            if let Some(browser) = &mut browser {
                browser.close(code).await;
            }
        });
    })
    .await;
}
