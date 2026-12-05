//! The relay's wire protocol, as a client: WebSocket connections, rooms, forwarded
//! frames, and the HTTP mailbox and ICE endpoints. Every request names its synthetic
//! client in `X-Forwarded-For`.

use std::net::Ipv4Addr;
use std::sync::OnceLock;
use std::time::{Duration, Instant};

use anyhow::{Context, Result, bail};
use bytes::Bytes;
use futures_util::{SinkExt, StreamExt};
use http_body_util::{BodyExt, Full};
use hyper::{HeaderMap, Method, Request};
use hyper_util::client::legacy::Client;
use hyper_util::client::legacy::connect::HttpConnector;
use hyper_util::rt::TokioExecutor;
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use tokio::net::TcpStream;
use tokio::time::timeout;
use tokio_tungstenite::tungstenite::client::IntoClientRequest;
use tokio_tungstenite::tungstenite::http::HeaderValue;
use tokio_tungstenite::tungstenite::protocol::WebSocketConfig;
use tokio_tungstenite::tungstenite::{self, Message};
use tokio_tungstenite::{MaybeTlsStream, WebSocketStream};

pub type Ws = WebSocketStream<MaybeTlsStream<TcpStream>>;
pub type HttpClient = Client<HttpConnector, Full<Bytes>>;

/// What the client allows for `welcome` and for a `join` answer (`RelayHub.kt`).
pub const ANSWER_TIMEOUT: Duration = Duration::from_secs(15);
const HTTP_TIMEOUT: Duration = Duration::from_secs(30);

/// A plain HTTP/1.1 client with a keep-alive pool, as a reverse proxy holds upstream.
pub fn plain_client() -> HttpClient {
    let mut connector = HttpConnector::new();
    connector.set_nodelay(true);
    Client::builder(TokioExecutor::new())
        .pool_max_idle_per_host(4096)
        .pool_idle_timeout(Duration::from_secs(30))
        .build(connector)
}

pub async fn get_text(client: &HttpClient, url: &str) -> Result<String> {
    let request = Request::get(url).body(Full::new(Bytes::new()))?;
    let response = timeout(HTTP_TIMEOUT, client.request(request)).await??;
    let body = response.into_body().collect().await?.to_bytes();
    Ok(String::from_utf8_lossy(&body).into_owned())
}

/// The monotonic origin of the timestamps carried in forwarded payloads.
pub fn epoch() -> Instant {
    static EPOCH: OnceLock<Instant> = OnceLock::new();
    *EPOCH.get_or_init(Instant::now)
}

/// Why an operation failed, as the stats count it, and the relay's `Retry-After`.
#[derive(Debug, Clone)]
pub struct Failure {
    pub reason: String,
    pub retry_after: Option<u64>,
}

impl Failure {
    pub fn new(reason: impl Into<String>) -> Self {
        Self {
            reason: reason.into(),
            retry_after: None,
        }
    }
}

impl std::error::Error for Failure {}

impl std::fmt::Display for Failure {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(&self.reason)
    }
}

/// The relay under test.
pub struct Target {
    ws: String,
    http: String,
    token: Option<String>,
    client: HttpClient,
}

/// A welcomed WebSocket connection.
pub struct Device {
    pub ws: Ws,
    pub peer: String,
    pub ticket: Option<String>,
    pub ip: Ipv4Addr,
}

/// A response the relay gave.
pub struct Answer {
    pub status: u16,
    pub headers: HeaderMap,
    pub body: Bytes,
}

impl Target {
    pub fn new(base: &str, token: Option<String>) -> Result<Self> {
        let base = base.trim_end_matches('/');
        let ws = if let Some(rest) = base.strip_prefix("http://") {
            format!("ws://{rest}")
        } else if let Some(rest) = base.strip_prefix("https://") {
            format!("wss://{rest}")
        } else {
            bail!("--relay must start with http:// or https://");
        };
        Ok(Self {
            ws,
            http: base.to_owned(),
            token,
            client: plain_client(),
        })
    }

    /// Opens a WebSocket as `ip` and reads `welcome`.
    pub async fn connect(&self, ip: Ipv4Addr) -> Result<Device, Failure> {
        let mut request = format!("{}/v1/ws", self.ws)
            .into_client_request()
            .map_err(|e| Failure::new(format!("request: {e}")))?;
        let headers = request.headers_mut();
        headers.insert("x-forwarded-for", header(&ip.to_string()));
        if let Some(token) = &self.token {
            headers.insert("authorization", header(&format!("Bearer {token}")));
        }
        // Small buffers: the generator holds tens of thousands of these.
        let config = WebSocketConfig::default()
            .read_buffer_size(4096)
            .write_buffer_size(0)
            .max_message_size(Some(256 * 1024))
            .max_frame_size(Some(256 * 1024));
        let connect = tokio_tungstenite::connect_async_with_config(request, Some(config), true);
        let (mut ws, _) = match timeout(ANSWER_TIMEOUT, connect).await {
            Err(_) => return Err(Failure::new("connect timeout")),
            Ok(Err(tungstenite::Error::Http(response))) => {
                return Err(Failure {
                    reason: format!("upgrade {}", response.status().as_u16()),
                    retry_after: retry_after(response.headers()),
                });
            }
            Ok(Err(tungstenite::Error::Io(error))) => {
                return Err(Failure::new(format!("io {:?}", error.kind())));
            }
            Ok(Err(error)) => return Err(Failure::new(format!("ws {error}"))),
            Ok(Ok(pair)) => pair,
        };
        let welcome = match timeout(ANSWER_TIMEOUT, next_json(&mut ws)).await {
            Err(_) => return Err(Failure::new("welcome timeout")),
            Ok(Err(failure)) => return Err(failure),
            Ok(Ok(welcome)) => welcome,
        };
        if welcome["t"] != "welcome" {
            return Err(Failure::new(format!("no welcome: {}", welcome["t"])));
        }
        Ok(Device {
            ws,
            peer: welcome["peer"].as_str().unwrap_or_default().to_owned(),
            ticket: welcome["ticket"].as_str().map(str::to_owned),
            ip,
        })
    }

    async fn http(
        &self,
        method: Method,
        path: &str,
        ip: Ipv4Addr,
        headers: &[(&str, &str)],
        body: Bytes,
    ) -> Result<Answer, Failure> {
        let mut request = Request::builder()
            .method(method)
            .uri(format!("{}{path}", self.http))
            .header("x-forwarded-for", ip.to_string());
        if let Some(token) = &self.token {
            request = request.header("authorization", format!("Bearer {token}"));
        }
        for (name, value) in headers {
            request = request.header(*name, *value);
        }
        let request = request
            .body(Full::new(body))
            .map_err(|e| Failure::new(format!("request: {e}")))?;
        let response = match timeout(HTTP_TIMEOUT, self.client.request(request)).await {
            Err(_) => return Err(Failure::new("http timeout")),
            Ok(Err(error)) => return Err(Failure::new(format!("http {}", short(&error)))),
            Ok(Ok(response)) => response,
        };
        let (parts, body) = response.into_parts();
        let body = match timeout(HTTP_TIMEOUT, body.collect()).await {
            Err(_) => return Err(Failure::new("body timeout")),
            Ok(Err(error)) => return Err(Failure::new(format!("body {error}"))),
            Ok(Ok(body)) => body.to_bytes(),
        };
        let answer = Answer {
            status: parts.status.as_u16(),
            headers: parts.headers,
            body,
        };
        if (200..300).contains(&answer.status) {
            Ok(answer)
        } else {
            let code = serde_json::from_slice::<Value>(&answer.body)
                .ok()
                .and_then(|v| v["error"].as_str().map(str::to_owned))
                .unwrap_or_default();
            Err(Failure {
                reason: format!("{} {code}", answer.status).trim().to_owned(),
                retry_after: retry_after(&answer.headers),
            })
        }
    }

    /// Adds `body` to queue `slot`; answers its entry.
    pub async fn queue_put(
        &self,
        ip: Ipv4Addr,
        ticket: &str,
        slot: &str,
        body: Bytes,
        ttl: Option<u64>,
    ) -> Result<String, Failure> {
        let ttl = ttl.map(|t| t.to_string());
        let mut headers = vec![("x-keyguard-ticket", ticket), ("x-keyguard-item", slot)];
        if let Some(ttl) = &ttl {
            headers.push(("x-keyguard-ttl", ttl));
        }
        let answer = self
            .http(Method::PUT, "/v1/mailbox/queue", ip, &headers, body)
            .await?;
        Ok(answer
            .headers
            .get("x-keyguard-entry")
            .and_then(|v| v.to_str().ok())
            .unwrap_or_default()
            .to_owned())
    }

    pub async fn queue_list(
        &self,
        ip: Ipv4Addr,
        ticket: &str,
        slot: &str,
    ) -> Result<Vec<String>, Failure> {
        let headers = [("x-keyguard-ticket", ticket), ("x-keyguard-item", slot)];
        let answer = self
            .http(Method::GET, "/v1/mailbox/queue", ip, &headers, Bytes::new())
            .await?;
        let listing: Value =
            serde_json::from_slice(&answer.body).map_err(|_| Failure::new("bad listing"))?;
        Ok(entries(&listing))
    }

    pub async fn queue_list_many(
        &self,
        ip: Ipv4Addr,
        ticket: &str,
        slots: &[String],
    ) -> Result<Vec<Vec<String>>, Failure> {
        let body = serde_json::to_vec(&json!({ "slots": slots })).expect("json");
        let headers = [
            ("x-keyguard-ticket", ticket),
            ("content-type", "application/json"),
        ];
        let answer = self
            .http(
                Method::POST,
                "/v1/mailbox/queue/list",
                ip,
                &headers,
                body.into(),
            )
            .await?;
        let listing: Value =
            serde_json::from_slice(&answer.body).map_err(|_| Failure::new("bad listing"))?;
        Ok(listing["slots"]
            .as_array()
            .map(|slots| slots.iter().map(entries).collect())
            .unwrap_or_default())
    }

    pub async fn queue_get(
        &self,
        ip: Ipv4Addr,
        ticket: &str,
        slot: &str,
        entry: &str,
    ) -> Result<Bytes, Failure> {
        let headers = [("x-keyguard-ticket", ticket), ("x-keyguard-item", slot)];
        let path = format!("/v1/mailbox/queue/{entry}");
        let answer = self
            .http(Method::GET, &path, ip, &headers, Bytes::new())
            .await?;
        if entry_of(&answer.body) != entry {
            return Err(Failure::new("body mismatch"));
        }
        Ok(answer.body)
    }

    pub async fn queue_delete(
        &self,
        ip: Ipv4Addr,
        ticket: &str,
        slot: &str,
        entry: &str,
    ) -> Result<(), Failure> {
        let headers = [("x-keyguard-ticket", ticket), ("x-keyguard-item", slot)];
        let path = format!("/v1/mailbox/queue/{entry}");
        self.http(Method::DELETE, &path, ip, &headers, Bytes::new())
            .await
            .map(drop)
    }

    /// Deletes `items` (slot, entry); answers how many the relay couldn't delete.
    pub async fn queue_delete_many(
        &self,
        ip: Ipv4Addr,
        ticket: &str,
        items: &[(String, String)],
    ) -> Result<usize, Failure> {
        let items: Vec<Value> = items
            .iter()
            .map(|(slot, entry)| json!({ "slot": slot, "entry": entry }))
            .collect();
        let body = serde_json::to_vec(&json!({ "items": items })).expect("json");
        let headers = [
            ("x-keyguard-ticket", ticket),
            ("content-type", "application/json"),
        ];
        let answer = self
            .http(
                Method::POST,
                "/v1/mailbox/queue/delete",
                ip,
                &headers,
                body.into(),
            )
            .await?;
        let failed: Value =
            serde_json::from_slice(&answer.body).map_err(|_| Failure::new("bad delete answer"))?;
        Ok(failed["failed"].as_array().map_or(0, Vec::len))
    }

    /// Asks for ICE servers; answers whether a TURN entry came back.
    pub async fn ice(&self, ip: Ipv4Addr, ticket: Option<&str>) -> Result<bool, Failure> {
        let body = match ticket {
            Some(ticket) => serde_json::to_vec(&json!({ "ticket": ticket })).expect("json"),
            None => Vec::new(),
        };
        let headers = [("content-type", "application/json")];
        let answer = self
            .http(Method::POST, "/v1/ice-servers", ip, &headers, body.into())
            .await?;
        let servers: Value =
            serde_json::from_slice(&answer.body).map_err(|_| Failure::new("bad ice answer"))?;
        Ok(servers["iceServers"]
            .as_array()
            .is_some_and(|list| list.iter().any(|s| s.get("credential").is_some())))
    }
}

impl Device {
    /// Joins `room` and answers the other peers in it. Frames before the answer that
    /// aren't about this room are dropped.
    pub async fn join(&mut self, room: &str) -> Result<Vec<String>, Failure> {
        self.send_json(&json!({ "t": "join", "room": room }))
            .await?;
        let wait = async {
            loop {
                let frame = next_json(&mut self.ws).await?;
                match frame["t"].as_str() {
                    Some("joined") if frame["room"] == room => {
                        if self.ticket.is_none() {
                            self.ticket = frame["ticket"].as_str().map(str::to_owned);
                        }
                        let peers = frame["peers"]
                            .as_array()
                            .map(|peers| {
                                peers
                                    .iter()
                                    .filter_map(|p| p.as_str().map(str::to_owned))
                                    .collect()
                            })
                            .unwrap_or_default();
                        return Ok(peers);
                    }
                    Some("err") if frame["room"] == room || frame.get("room").is_none() => {
                        return Err(Failure::new(format!(
                            "join {}",
                            frame["code"].as_str().unwrap_or("?")
                        )));
                    }
                    _ => {}
                }
            }
        };
        match timeout(ANSWER_TIMEOUT, wait).await {
            Err(_) => Err(Failure::new("join timeout")),
            Ok(result) => result,
        }
    }

    pub async fn send_json(&mut self, frame: &Value) -> Result<(), Failure> {
        self.ws
            .send(Message::text(frame.to_string()))
            .await
            .map_err(|e| Failure::new(format!("send {}", short(&e))))
    }

    pub async fn ping(&mut self) -> Result<(), Failure> {
        self.send_json(&json!({ "t": "ping" })).await
    }

    /// Sends `payload` to `peer` in `room` as a relay-forwarded binary frame.
    pub async fn forward(
        &mut self,
        room: &[u8; 32],
        peer: &[u8; 16],
        payload: &[u8],
    ) -> Result<(), Failure> {
        let mut frame = Vec::with_capacity(49 + payload.len());
        frame.push(0x03);
        frame.extend_from_slice(room);
        frame.extend_from_slice(peer);
        frame.extend_from_slice(payload);
        self.ws
            .send(Message::binary(frame))
            .await
            .map_err(|e| Failure::new(format!("send {}", short(&e))))
    }
}

/// Reads the next text frame as JSON, answering control frames on the way.
pub async fn next_json(ws: &mut Ws) -> Result<Value, Failure> {
    loop {
        match ws.next().await {
            None => return Err(Failure::new("closed")),
            Some(Err(error)) => return Err(Failure::new(format!("read {}", short(&error)))),
            Some(Ok(Message::Text(text))) => {
                return serde_json::from_str(&text).map_err(|_| Failure::new("bad json"));
            }
            Some(Ok(Message::Close(frame))) => {
                return Err(Failure::new(format!(
                    "close {}",
                    frame.map(|f| u16::from(f.code)).unwrap_or(0)
                )));
            }
            Some(Ok(Message::Ping(_))) => {
                _ = ws.flush().await;
            }
            Some(Ok(_)) => {}
        }
    }
}

fn header(value: &str) -> HeaderValue {
    HeaderValue::from_str(value).expect("header value")
}

fn retry_after(headers: &HeaderMap) -> Option<u64> {
    headers
        .get("retry-after")
        .and_then(|v| v.to_str().ok())
        .and_then(|v| v.parse().ok())
}

fn entries(listing: &Value) -> Vec<String> {
    listing["items"]
        .as_array()
        .map(|items| {
            items
                .iter()
                .filter_map(|item| item["entry"].as_str().map(str::to_owned))
                .collect()
        })
        .unwrap_or_default()
}

/// A queue item's entry: the first 16 bytes of the SHA-256 of its body, in hex.
pub fn entry_of(body: &[u8]) -> String {
    hex(&Sha256::digest(body)[..16])
}

pub fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

pub fn unhex<const N: usize>(text: &str) -> Result<[u8; N]> {
    let mut out = [0u8; N];
    if text.len() != N * 2 {
        bail!("expected {} hex digits", N * 2);
    }
    for (i, byte) in out.iter_mut().enumerate() {
        *byte = u8::from_str_radix(&text[i * 2..i * 2 + 2], 16).context("hex")?;
    }
    Ok(out)
}

/// A 64-hex name derived from `parts`: room ids and queue slots.
pub fn name(parts: &[&[u8]]) -> String {
    let mut hash = Sha256::new();
    for part in parts {
        hash.update((part.len() as u32).to_be_bytes());
        hash.update(part);
    }
    hex(&hash.finalize())
}

/// A short, countable form of an error: its first line, without addresses or numbers
/// that would make every failure its own bucket.
fn short(error: &dyn std::fmt::Display) -> String {
    let text = error.to_string();
    let line = text.lines().next().unwrap_or("");
    line.chars().take(60).collect()
}
