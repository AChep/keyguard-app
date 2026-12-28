//! Real WebSocket upgrades for both ends of a QR-initiated FIDO hybrid tunnel.

mod common;

use std::time::Duration;

use common::*;
use futures_util::{SinkExt, StreamExt};
use keyguard_relay::config::Timeouts;
use keyguard_relay::{Config, MAX_FRAME_BYTES};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio::time::{Instant, advance, pause, timeout};
use tokio_tungstenite::tungstenite::client::IntoClientRequest;
use tokio_tungstenite::tungstenite::http::HeaderValue;
use tokio_tungstenite::tungstenite::protocol::CloseFrame;
use tokio_tungstenite::tungstenite::{Error, Message};

const ID: &str = "00112233445566778899aabbccddeeff";
const OTHER: &str = "ffeeddccbbaa99887766554433221100";
const PROTOCOL: &str = "fido.cable";

fn close_frame(code: u16) -> CloseFrame {
    CloseFrame {
        code: code.into(),
        reason: "".into(),
    }
}

fn enabled() -> Config {
    Config {
        cable_enabled: true,
        ..test_config()
    }
}

async fn upgrade(
    relay: &Relay,
    path: &str,
    protocol: Option<&'static str>,
) -> Result<(Socket, Option<String>), Error> {
    let mut request = format!("ws://{}{}", relay.addr, path).into_client_request()?;
    if let Some(protocol) = protocol {
        request
            .headers_mut()
            .insert("sec-websocket-protocol", HeaderValue::from_static(protocol));
    }
    let (socket, response) = timeout(TIMEOUT, tokio_tungstenite::connect_async(request))
        .await
        .unwrap()?;
    assert_eq!(response.headers()["sec-websocket-protocol"], PROTOCOL);
    assert!(response.headers().get("sec-websocket-extensions").is_none());
    let routing = response
        .headers()
        .get("x-cable-routing-id")
        .map(|h| h.to_str().unwrap().to_owned());
    Ok((socket, routing))
}

async fn phone(relay: &Relay, id: &str) -> (Socket, String) {
    let (socket, routing) = upgrade(relay, &format!("/cable/new/{id}"), Some(PROTOCOL))
        .await
        .unwrap();
    let routing = routing.unwrap();
    assert!(is_lower_hex(&routing, 3));
    (socket, routing)
}

async fn join_tunnel(relay: &Relay, routing: &str, id: &str) -> Result<Socket, Error> {
    let path = format!("/cable/connect/{routing}/{id}");
    let (socket, header) = upgrade(relay, &path, Some(PROTOCOL)).await?;
    assert!(header.is_none());
    Ok(socket)
}

async fn refused(relay: &Relay, path: &str, protocol: Option<&'static str>) -> u16 {
    refused_status(
        upgrade(relay, path, protocol)
            .await
            .map(|(socket, _)| socket),
    )
}

#[tokio::test]
async fn routes_are_opt_in_and_only_offer_qr_tunnels() {
    let relay = Relay::start(test_config()).await;
    for path in [
        format!("/cable/new/{ID}"),
        format!("/cable/connect/000000/{ID}"),
    ] {
        assert_eq!(refused(&relay, &path, Some(PROTOCOL)).await, 404);
    }
    let relay = Relay::start(enabled()).await;
    let path = format!("/cable/new/{ID}");
    for protocol in [None, Some("other")] {
        assert_eq!(refused(&relay, &path, protocol).await, 400);
    }
    for path in [
        format!("/cable/new/{ID}?alt=1"),
        "/cable/new/00".to_owned(),
        format!("/cable/new/{}g", &ID[..31]),
        format!("/cable/connect/0000/{ID}"),
        format!("/cable/connect/xyz123/{ID}"),
        "/cable/connect/abcdef/00".to_owned(),
    ] {
        assert_eq!(refused(&relay, &path, Some(PROTOCOL)).await, 400);
    }
    assert_eq!(
        refused(&relay, "/cable/contact/unused", Some(PROTOCOL)).await,
        404
    );
}

#[tokio::test]
async fn public_tunnel_on_private_sync_forwards_binary_messages_and_closes_cleanly() {
    let relay = Relay::start(Config {
        token: Some("private-relay-token".into()),
        ..enabled()
    })
    .await;
    let (mut android, routing) = phone(&relay, ID).await;
    let mut browser = join_tunnel(&relay, &routing.to_uppercase(), &ID.to_uppercase())
        .await
        .unwrap();
    browser
        .send(Message::Binary(vec![1, 0, 2].into()))
        .await
        .unwrap();
    assert_eq!(recv_binary(&mut android).await, [1, 0, 2]);
    let response = vec![42; MAX_FRAME_BYTES];
    android
        .send(Message::Binary(response.clone().into()))
        .await
        .unwrap();
    android.close(Some(close_frame(1000))).await.unwrap();
    assert_eq!(recv_binary(&mut browser).await, response);
    assert_eq!(expect_closed(&mut browser).await, Some(1000));
    _ = browser.flush().await;
    assert_eq!(expect_closed(&mut android).await, Some(1000));
    relay
        .wait_for_metric("keyguard_relay_cable_connections", 0.0)
        .await;
    let metrics = relay.metrics().await;
    assert_eq!(
        metrics.metric("keyguard_relay_cable_bytes_total"),
        (MAX_FRAME_BYTES + 3) as f64
    );
    assert_eq!(metrics.metric("keyguard_relay_cable_pairs_total"), 1.0);
    assert_eq!(metrics.metric("keyguard_relay_rooms"), 0.0);
    assert!(!metrics.body.contains(ID));
    assert!(!metrics.body.contains("127.0.0.1"));
}

#[tokio::test]
async fn only_one_matching_browser_can_claim_each_tunnel() {
    let relay = Relay::start(enabled()).await;
    let (mut android, route) = phone(&relay, ID).await;
    let duplicate = format!("/cable/new/{}", ID.to_uppercase());
    assert_eq!(refused(&relay, &duplicate, Some(PROTOCOL)).await, 409);
    let wrong = if route == "000000" {
        "ffffff"
    } else {
        "000000"
    };
    assert_eq!(refused_status(join_tunnel(&relay, wrong, ID).await), 404);
    assert_eq!(
        refused_status(join_tunnel(&relay, &route, OTHER).await),
        404
    );
    let (a, b) = tokio::join!(
        join_tunnel(&relay, &route, ID),
        join_tunnel(&relay, &route, ID)
    );
    let (mut browser, rejected) = if let Ok(socket) = a {
        (socket, b)
    } else {
        (b.unwrap(), a)
    };
    assert_eq!(refused_status(rejected), 404);
    assert_eq!(refused(&relay, &duplicate, Some(PROTOCOL)).await, 409);
    browser
        .send(Message::Binary(vec![42].into()))
        .await
        .unwrap();
    assert_eq!(recv_binary(&mut android).await, [42]);
    drop(browser);
    assert_eq!(expect_closed(&mut android).await, Some(1011));
    drop(android);
    relay
        .wait_for_metric("keyguard_relay_cable_connections", 0.0)
        .await;
    let _replacement = phone(&relay, ID).await;
}

#[tokio::test]
async fn abandoned_and_expired_tunnels_release_slots_and_ids() {
    let relay = Relay::start(Config {
        timeouts: Timeouts {
            cable: Duration::from_millis(500),
            ..Timeouts::default()
        },
        ..enabled()
    })
    .await;
    let (android, routing) = phone(&relay, ID).await;
    drop(android);
    relay
        .wait_for_metric("keyguard_relay_cable_connections", 0.0)
        .await;
    assert_eq!(refused_status(join_tunnel(&relay, &routing, ID).await), 404);
    let (mut waiting, _) = phone(&relay, ID).await;
    let (mut active, routing) = phone(&relay, OTHER).await;
    let mut browser = join_tunnel(&relay, &routing, OTHER).await.unwrap();
    assert_eq!(expect_closed(&mut waiting).await, Some(1001));
    assert_eq!(expect_closed(&mut active).await, Some(1001));
    assert_eq!(expect_closed(&mut browser).await, Some(1001));
    drop((waiting, active, browser));
    relay
        .wait_for_metric("keyguard_relay_cable_connections", 0.0)
        .await;
    assert_eq!(
        relay
            .metrics()
            .await
            .metric("keyguard_relay_cable_expired_total"),
        2.0
    );
}

#[tokio::test]
async fn invalid_messages_are_never_forwarded() {
    let relay = Relay::start(enabled()).await;
    for (id, message, code) in [
        (ID, Message::Text("unexpected".into()), 1003),
        (
            OTHER,
            Message::Binary(vec![0; MAX_FRAME_BYTES + 1].into()),
            1011,
        ),
    ] {
        let (mut android, routing) = phone(&relay, id).await;
        let mut browser = join_tunnel(&relay, &routing, id).await.unwrap();
        browser.send(message).await.unwrap();
        assert_eq!(expect_closed(&mut android).await, Some(code));
    }
}

#[tokio::test]
async fn waiting_phone_can_ping_but_cannot_send_data() {
    let relay = Relay::start(enabled()).await;
    let (mut android, routing) = phone(&relay, ID).await;
    android.send(Message::Ping(vec![1].into())).await.unwrap();
    let response = timeout(TIMEOUT, android.next())
        .await
        .unwrap()
        .unwrap()
        .unwrap();
    assert_eq!(response, Message::Pong(vec![1].into()));
    android.send(Message::Binary(vec![2].into())).await.unwrap();
    assert_eq!(expect_closed(&mut android).await, Some(1008));
    assert_eq!(refused_status(join_tunnel(&relay, &routing, ID).await), 404);
}

#[tokio::test]
async fn a_burst_over_the_message_limit_ends_the_tunnel() {
    let relay = Relay::start(Config {
        msgs_per_sec: 1,
        ..enabled()
    })
    .await;
    let (mut android, routing) = phone(&relay, ID).await;
    let mut browser = join_tunnel(&relay, &routing, ID).await.unwrap();
    browser.feed(Message::Binary(vec![1].into())).await.unwrap();
    browser.send(Message::Binary(vec![2].into())).await.unwrap();
    assert_eq!(recv_binary(&mut android).await, [1]);
    assert_eq!(expect_closed(&mut android).await, Some(1008));
    assert_eq!(expect_closed(&mut browser).await, Some(1008));
}

#[tokio::test]
async fn close_after_the_last_allowed_message_preserves_the_outcome() {
    let relay = Relay::start(Config {
        msgs_per_sec: 1,
        ..enabled()
    })
    .await;
    for (id, code, expected) in [
        (ID, Some(1000), 1000),
        (OTHER, Some(1011), 1011),
        ("1234567890abcdef1234567890abcdef", None, 1011),
    ] {
        let (mut android, routing) = phone(&relay, id).await;
        let mut browser = join_tunnel(&relay, &routing, id).await.unwrap();
        browser.feed(Message::binary(vec![1])).await.unwrap();
        browser.close(code.map(close_frame)).await.unwrap();
        assert_eq!(recv_binary(&mut android).await, [1]);
        assert_eq!(expect_closed(&mut android).await, Some(expected));
    }
}

#[tokio::test]
async fn tunnel_limits_leave_sync_capacity_available() {
    let relay = Relay::start(Config {
        cable_max_conns: 2,
        max_conns: 2,
        ..enabled()
    })
    .await;
    let (android, routing) = phone(&relay, ID).await;
    // A second phone must not occupy the first browser's slot.
    assert_eq!(
        refused(&relay, &format!("/cable/new/{OTHER}"), Some(PROTOCOL)).await,
        503
    );
    relay
        .wait_for_metric("keyguard_relay_cable_connections", 1.0)
        .await;
    let browser = join_tunnel(&relay, &routing, ID).await.unwrap();
    assert_eq!(
        refused(&relay, &format!("/cable/new/{OTHER}"), Some(PROTOCOL)).await,
        503
    );
    let _sync = relay.connect().await;
    relay.wait_for_metrics(0, 1).await;
    drop((android, browser));
    relay
        .wait_for_metric("keyguard_relay_cable_connections", 0.0)
        .await;
    let _next = phone(&relay, OTHER).await;
}

#[tokio::test]
async fn phones_leave_room_for_browsers_on_the_same_address() {
    let relay = Relay::start(Config {
        max_conns_per_ip: 2,
        ..enabled()
    })
    .await;
    let (_android, routing) = phone(&relay, ID).await;
    assert_eq!(
        refused(&relay, &format!("/cable/new/{OTHER}"), Some(PROTOCOL)).await,
        429
    );
    let _browser = join_tunnel(&relay, &routing, ID).await.unwrap();
}

#[tokio::test]
async fn malformed_requests_spend_only_the_cable_allowance() {
    let relay = Relay::start(Config {
        ws_requests_per_sec: 1,
        ..enabled()
    })
    .await;
    let path = format!("/cable/new/{ID}");
    assert_eq!(relay.http("GET", &path, &[]).await.status, 400);
    assert_eq!(relay.http("GET", &path, &[]).await.status, 429);
    let _sync = relay.connect().await;
}

#[tokio::test]
async fn shutdown_closes_waiting_and_paired_sockets() {
    let relay = Relay::start(enabled()).await;
    let (mut waiting, _) = phone(&relay, ID).await;
    let (mut android, routing) = phone(&relay, OTHER).await;
    let mut browser = join_tunnel(&relay, &routing, OTHER).await.unwrap();
    relay
        .wait_for_metric("keyguard_relay_cable_pairs_total", 1.0)
        .await;
    let shutdown = tokio::spawn(relay.shutdown());
    for socket in [&mut waiting, &mut android, &mut browser] {
        assert_eq!(expect_closed(socket).await, Some(1001));
        _ = socket.flush().await;
    }
    shutdown.await.unwrap();
}

#[tokio::test]
async fn late_upgrade_cannot_extend_the_shutdown_deadline() {
    let relay = Relay::start(enabled()).await;
    let mut stream = TcpStream::connect(relay.addr).await.unwrap();
    let headers = format!(
        "GET /cable/new/{ID} HTTP/1.1\r\nHost: localhost\r\nConnection: Upgrade\r\n\
         Upgrade: websocket\r\nSec-WebSocket-Version: 13\r\n\
         Sec-WebSocket-Key: MDEyMzQ1Njc4OWFiY2RlZg==\r\nSec-WebSocket-Protocol: {PROTOCOL}\r\n"
    );
    stream.write_all(headers.as_bytes()).await.unwrap();
    relay.health().await;

    // A paused clock doesn't run on by itself while a blocking task runs, so slow
    // network I/O takes no time out of the drain.
    let (resume, resumed) = std::sync::mpsc::channel::<()>();
    tokio::task::spawn_blocking(move || resumed.recv());
    pause();
    let start = Instant::now();
    let addr = relay.addr;
    let shutdown = tokio::spawn(relay.shutdown());
    // The drain starts when the relay stops listening.
    while TcpStream::connect(addr).await.is_ok() {}
    // Finish the upgrade late in the two-second drain and leave the close unanswered.
    advance(Duration::from_millis(1650)).await;
    stream.write_all(b"\r\n").await.unwrap();
    let mut status = [0; 12];
    stream.read_exact(&mut status).await.unwrap();
    assert_eq!(&status, b"HTTP/1.1 101");
    drop(resume);
    shutdown.await.unwrap();
    let elapsed = start.elapsed();
    assert!(
        (2000..2100).contains(&elapsed.as_millis()),
        "a late upgrade must share the relay's shutdown deadline: {elapsed:?}"
    );
}
