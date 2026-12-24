//! The `queue` kind of relay storage: slots of many small items, their caps, their share
//! of the relay, expiry, restarts and the ticket of a connection in no room.

mod common;

use std::fs;
use std::io;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::time::Duration;

use common::*;
use common::{peer_id as tag, room_id as slot_id};
use keyguard_relay::config::{FreeInodes, FreeSpace, MailboxConfig, Timeouts};
use keyguard_relay::{
    Config, MAILBOX_BATCH_ITEMS, MAILBOX_BATCH_SLOTS, MAILBOX_MAX_QUEUE_BYTES,
    MAILBOX_QUEUE_SLOT_BYTES, MAILBOX_QUEUE_SLOT_ITEMS,
};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use tempfile::TempDir;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio::time::{Instant, timeout};

/// A relay with storage and a connection in no room, whose ticket from `welcome` queue
/// requests carry.
struct Fixture {
    relay: Relay,
    client: Client,
    ticket: String,
}

/// An item as a listing shows it: entry, length and expiry.
type Listed = (String, u64, u64);

impl Fixture {
    /// A relay whose storage has read its directory.
    async fn start(config: Config) -> Self {
        let relay = Relay::start(config).await;
        relay
            .wait_for_metric("keyguard_relay_mailbox_available", 1.0)
            .await;
        let client = relay.connect().await;
        let ticket = client.welcome["ticket"]
            .as_str()
            .expect("welcome carries the ticket")
            .to_owned();
        Self {
            relay,
            client,
            ticket,
        }
    }

    async fn stop(self) {
        drop(self.client);
        self.relay.shutdown().await;
    }

    /// Joins a room, so the ticket works for `state` and `blob` too.
    async fn join(&mut self) {
        let ticket = join_ticket(&mut self.client, &room_id(1)).await;
        assert_eq!(ticket, self.ticket);
    }

    async fn request(
        &self,
        method: &str,
        path: &str,
        item: u8,
        headers: &[(&str, &str)],
        body: &str,
    ) -> HttpResponse {
        let item = slot_id(item);
        let mut all = vec![
            ("X-Keyguard-Ticket", self.ticket.as_str()),
            ("X-Keyguard-Item", item.as_str()),
        ];
        all.extend_from_slice(headers);
        self.relay
            .http_with_body(method, &format!("/v1/mailbox/{path}"), &all, body)
            .await
    }

    async fn put(&self, slot: u8, body: &str) -> HttpResponse {
        self.put_with(slot, body, &[]).await
    }

    async fn put_with(&self, slot: u8, body: &str, headers: &[(&str, &str)]) -> HttpResponse {
        self.request("PUT", "queue", slot, headers, body).await
    }

    /// `POST`s `body` to the batch `path`, `list` or `delete`, under the ticket.
    async fn batch(&self, path: &str, body: &Value) -> HttpResponse {
        self.relay
            .http_with_body(
                "POST",
                &format!("/v1/mailbox/queue/{path}"),
                &[
                    ("X-Keyguard-Ticket", self.ticket.as_str()),
                    ("Content-Type", "application/json"),
                ],
                &body.to_string(),
            )
            .await
    }

    /// `PUT`s `body` to `slot` as a client at `address`, by `X-Forwarded-For`.
    async fn put_from(&self, slot: u8, body: &str, address: &str) -> HttpResponse {
        self.put_with(slot, body, &[("X-Forwarded-For", address)])
            .await
    }

    /// Adds `body` to `slot` and checks the answer.
    async fn add(&self, slot: u8, body: &str) {
        let answer = self.put(slot, body).await;
        assert_eq!(answer.status, 204, "{}", answer.body);
        assert_eq!(
            answer.header("x-keyguard-entry"),
            Some(entry_of(body).as_str())
        );
    }

    async fn list(&self, slot: u8) -> Vec<Listed> {
        let answer = self.request("GET", "queue", slot, &[], "").await;
        assert_eq!(answer.status, 200, "{}", answer.body);
        assert_eq!(answer.header("content-type"), Some("application/json"));
        assert_eq!(answer.header("cache-control"), Some("no-store"));
        let listing = answer.json();
        let items = listing["items"].as_array().expect("a list of items");
        items
            .iter()
            .map(|item| {
                assert_eq!(item.as_object().unwrap().len(), 3, "{item}");
                (
                    item["entry"].as_str().unwrap().to_owned(),
                    item["length"].as_u64().unwrap(),
                    item["expires"].as_u64().unwrap(),
                )
            })
            .collect()
    }

    async fn fetch(&self, slot: u8, entry: &str) -> HttpResponse {
        self.request("GET", &format!("queue/{entry}"), slot, &[], "")
            .await
    }

    async fn delete(&self, slot: u8, entry: &str) -> HttpResponse {
        self.request("DELETE", &format!("queue/{entry}"), slot, &[], "")
            .await
    }

    /// A `PUT` to `slot` without a body, for answers that come before it.
    fn raw_put(&self, slot: u8, extra: &str) -> String {
        format!(
            "PUT /v1/mailbox/queue HTTP/1.1\r\nHost: relay\r\nConnection: close\r\n\
             X-Keyguard-Ticket: {}\r\nX-Keyguard-Item: {}\r\n{extra}\r\n",
            self.ticket,
            slot_id(slot),
        )
    }

    async fn metric(&self, name: &str) -> f64 {
        self.relay.metrics().await.metric(name)
    }
}

/// The entry of `body`: the first 16 bytes of its SHA-256, in hex.
fn entry_of(body: &str) -> String {
    Sha256::digest(body.as_bytes())[..16]
        .iter()
        .map(|byte| format!("{byte:02x}"))
        .collect()
}

/// Storage in `dir`, with requests enough for the tests.
fn queue_config(dir: &Path) -> Config {
    let mut config = mailbox_config(dir);
    storage(&mut config).requests_per_minute = 100_000;
    config
}

fn storage(config: &mut Config) -> &mut MailboxConfig {
    config.mailbox.as_mut().expect("storage is configured")
}

/// Background work every 50 milliseconds instead of every 30 to 60 seconds.
fn fast(config: &mut Config) {
    let hooks = &mut storage(config).hooks;
    hooks.sweep_every = Duration::from_millis(50);
    hooks.probe_every = Duration::from_millis(50);
    hooks.retry_every = Duration::from_millis(50);
}

/// A clock the test moves forward.
#[derive(Clone)]
struct TestClock(Arc<AtomicU64>);

impl TestClock {
    fn install(config: &mut Config) -> Self {
        let clock = Self(Arc::new(AtomicU64::new(1_800_000_000)));
        let now = Arc::clone(&clock.0);
        storage(config).hooks.clock = Some(Arc::new(move || now.load(Ordering::Relaxed)));
        clock
    }

    fn now(&self) -> u64 {
        self.0.load(Ordering::Relaxed)
    }

    fn advance(&self, seconds: u64) {
        self.0.fetch_add(seconds, Ordering::Relaxed);
    }

    fn rewind(&self, seconds: u64) {
        self.0.fetch_sub(seconds, Ordering::Relaxed);
    }
}

/// A volume of `capacity` bytes that holds only the data directory.
fn install_volume(config: &mut Config, capacity: Arc<AtomicU64>) {
    let dir = storage(config).dir.clone();
    let free_space: FreeSpace = Arc::new(move || {
        let used: u64 = ["items", "queue", "tmp"]
            .into_iter()
            .filter_map(|sub| fs::read_dir(dir.join(sub)).ok())
            .flatten()
            .filter_map(|entry| entry.ok()?.metadata().ok())
            .map(|metadata| metadata.len())
            .sum();
        Ok::<_, io::Error>(capacity.load(Ordering::Relaxed).saturating_sub(used))
    });
    storage(config).hooks.free_space = Some(free_space);
}

/// A volume of `inodes` inodes that holds only the data directory.
fn install_inodes(config: &mut Config, inodes: Arc<AtomicU64>) {
    let dir = storage(config).dir.clone();
    let free_inodes: FreeInodes = Arc::new(move || {
        let used = ["items", "queue", "tmp"]
            .into_iter()
            .filter_map(|sub| fs::read_dir(dir.join(sub)).ok())
            .flatten()
            .count() as u64;
        Ok::<_, io::Error>(Some(inodes.load(Ordering::Relaxed).saturating_sub(used)))
    });
    storage(config).hooks.free_inodes = Some(free_inodes);
}

fn expect_refusal(response: &HttpResponse, status: u16, code: &str) {
    assert_eq!(response.status, status, "{}", response.body);
    assert_eq!(response.json(), json!({ "error": code }));
}

#[tokio::test]
async fn items_are_added_listed_fetched_and_deleted() {
    let dir = TempDir::new().unwrap();
    let mut config = queue_config(dir.path());
    let clock = TestClock::install(&mut config);
    let relay = Fixture::start(config).await;
    let week = clock.now() + 604_800;

    let put = relay.put(1, "first").await;
    assert_eq!(put.status, 204, "{}", put.body);
    assert_eq!(
        put.header("x-keyguard-entry"),
        Some(entry_of("first").as_str())
    );
    assert_eq!(
        put.header("x-keyguard-expires"),
        Some(week.to_string().as_str())
    );
    assert_eq!(put.header("cache-control"), Some("no-store"));
    let short = relay
        .put_with(1, "second", &[("X-Keyguard-Ttl", "600")])
        .await;
    assert_eq!(short.status, 204);
    let hour = clock.now() + 600;
    assert_eq!(
        short.header("x-keyguard-expires"),
        Some(hour.to_string().as_str())
    );
    // All in the same second: the order is the order they came in.
    relay.add(1, "third").await;
    assert_eq!(
        relay.list(1).await,
        [
            (entry_of("first"), 5, week),
            (entry_of("second"), 6, hour),
            (entry_of("third"), 5, week),
        ]
    );
    // A slot nobody used lists as empty.
    assert_eq!(relay.list(9).await, []);

    let fetched = relay.fetch(1, &entry_of("second")).await;
    assert_eq!((fetched.status, fetched.body.as_str()), (200, "second"));
    assert_eq!(
        fetched.header("content-type"),
        Some("application/octet-stream")
    );
    assert_eq!(fetched.header("content-length"), Some("6"));
    assert_eq!(
        fetched.header("x-keyguard-expires"),
        Some(hour.to_string().as_str())
    );
    assert_eq!(fetched.header("cache-control"), Some("no-store"));

    // Deleted, and deleted again.
    for _ in 0..2 {
        let delete = relay.delete(1, &entry_of("second")).await;
        assert_eq!((delete.status, delete.body.as_str()), (204, ""));
    }
    expect_refusal(&relay.fetch(1, &entry_of("second")).await, 404, "not_found");
    assert_eq!(
        relay.list(1).await,
        [(entry_of("first"), 5, week), (entry_of("third"), 5, week)]
    );

    // The same body again is the same item: its entry and its expiry.
    clock.advance(10);
    let again = relay.put(1, "first").await;
    assert_eq!(again.status, 204);
    assert_eq!(
        again.header("x-keyguard-entry"),
        Some(entry_of("first").as_str())
    );
    assert_eq!(
        again.header("x-keyguard-expires"),
        Some(week.to_string().as_str())
    );
    // Another body is another item, listed last.
    relay.add(1, "fourth").await;
    let entries: Vec<String> = relay.list(1).await.into_iter().map(|item| item.0).collect();
    assert_eq!(
        entries,
        [entry_of("first"), entry_of("third"), entry_of("fourth")]
    );
    assert_eq!(fs::read_dir(dir.path().join("queue")).unwrap().count(), 3);
    assert_eq!(fs::read_dir(dir.path().join("tmp")).unwrap().count(), 0);
    relay.stop().await;
}

#[tokio::test]
async fn a_slot_holds_64_items_and_4_mib() {
    let dir = TempDir::new().unwrap();
    let relay = Fixture::start(queue_config(dir.path())).await;
    assert_eq!(MAILBOX_QUEUE_SLOT_ITEMS, 64);
    for n in 0..64 {
        relay.add(1, &format!("item {n}")).await;
    }
    let before = relay.list(1).await;
    assert_eq!(before.len(), 64);
    let full = relay.put(1, "item 64").await;
    expect_refusal(&full, 507, "slot_full");
    assert_eq!(full.header("retry-after"), Some("300"));
    // Before the body, from the headers alone.
    let answer = relay
        .relay
        .raw_http(&relay.raw_put(1, "Content-Length: 10\r\n"))
        .await;
    expect_refusal(&answer, 507, "slot_full");
    assert_eq!(relay.list(1).await, before);
    // Other slots have their own room.
    relay.add(2, "item 64").await;

    // 16 items of the largest size fill the bytes of a slot.
    assert_eq!(MAILBOX_QUEUE_SLOT_BYTES, 16 * MAILBOX_MAX_QUEUE_BYTES);
    let largest = |n: u8| format!("{n:02}{}", "x".repeat(MAILBOX_MAX_QUEUE_BYTES as usize - 2));
    for n in 0..16 {
        relay.add(3, &largest(n)).await;
    }
    expect_refusal(&relay.put(3, "y").await, 507, "slot_full");
    assert_eq!(relay.list(3).await.len(), 16);
    let body = largest(0);
    let entry = entry_of(&body);
    let fetched = relay.fetch(3, &entry).await;
    assert_eq!(fetched.status, 200);
    assert!(fetched.body == body);
    let delete = relay.delete(3, &entry).await;
    assert_eq!(delete.status, 204);
    relay.add(3, "y").await;

    // An item over the cap, before its body.
    let answer = relay
        .relay
        .raw_http(&relay.raw_put(4, "Content-Length: 262145\r\n"))
        .await;
    expect_refusal(&answer, 413, "item_too_big");
    assert_eq!(relay.list(4).await, []);
    assert_eq!(
        relay
            .metric("keyguard_relay_mailbox_requests_total{op=\"put\",result=\"slot_full\"}")
            .await,
        3.0
    );
    relay.stop().await;
}

#[tokio::test]
async fn slots_and_kinds_do_not_see_each_other() {
    let dir = TempDir::new().unwrap();
    let mut relay = Fixture::start(queue_config(dir.path())).await;
    relay.join().await;
    relay.add(1, "one").await;
    relay.add(2, "two").await;

    // Another slot neither lists, fetches nor deletes the item.
    assert_eq!(relay.list(3).await, []);
    expect_refusal(&relay.fetch(3, &entry_of("one")).await, 404, "not_found");
    assert_eq!(relay.delete(3, &entry_of("one")).await.status, 204);
    expect_refusal(&relay.fetch(2, &entry_of("one")).await, 404, "not_found");
    assert_eq!(relay.list(1).await.len(), 1);

    // State and blob items under the same 32 bytes as the slots.
    let tag = tag(1);
    let headers = [("X-Keyguard-Tag", tag.as_str())];
    for (kind, item) in [("state", 1), ("blob", 2)] {
        let put = relay.request("PUT", kind, item, &headers, kind).await;
        assert_eq!(put.status, 204, "{}", put.body);
    }
    // A queue item is no state or blob, and the other way round.
    expect_refusal(
        &relay.request("GET", "blob", 1, &[], "").await,
        404,
        "not_found",
    );
    for (slot, body) in [(1, "one"), (2, "two")] {
        assert_eq!(relay.list(slot).await.len(), 1);
        assert_eq!(relay.delete(slot, &entry_of(body)).await.status, 204);
        assert_eq!(relay.list(slot).await, []);
    }
    for (kind, item) in [("state", 1), ("blob", 2)] {
        let get = relay.request("GET", kind, item, &[], "").await;
        assert_eq!((get.status, get.body.as_str()), (200, kind));
    }
    relay.add(1, "one").await;
    for (kind, item) in [("state", 1), ("blob", 2)] {
        let delete = relay.request("DELETE", kind, item, &[], "").await;
        assert_eq!(delete.status, 204);
    }
    let fetched = relay.fetch(1, &entry_of("one")).await;
    assert_eq!((fetched.status, fetched.body.as_str()), (200, "one"));
    relay.stop().await;
}

#[tokio::test]
async fn expired_items_are_not_listed_or_fetched_and_free_their_room() {
    let dir = TempDir::new().unwrap();
    let mut config = queue_config(dir.path());
    fast(&mut config);
    let clock = TestClock::install(&mut config);
    let relay = Fixture::start(config).await;
    let short = relay
        .put_with(1, "short", &[("X-Keyguard-Ttl", "60")])
        .await;
    assert_eq!(short.status, 204);
    for n in 0..63 {
        relay.add(1, &format!("item {n}")).await;
    }
    expect_refusal(&relay.put(1, "item 63").await, 507, "slot_full");

    clock.advance(60);
    expect_refusal(&relay.fetch(1, &entry_of("short")).await, 404, "not_found");
    let listed = relay.list(1).await;
    assert_eq!(listed.len(), 63);
    assert!(listed.iter().all(|item| item.0 != entry_of("short")));
    // Its room in the slot is free.
    relay.add(1, "item 63").await;
    expect_refusal(&relay.put(1, "item 64").await, 507, "slot_full");
    relay
        .relay
        .wait_for_metric(
            "keyguard_relay_mailbox_evictions_total{reason=\"expired\"}",
            1.0,
        )
        .await;
    relay
        .relay
        .wait_for_metric("keyguard_relay_mailbox_items{kind=\"queue\"}", 64.0)
        .await;
    // The expired file goes in a blocking job, maybe after the metrics.
    wait_for_files(&dir.path().join("queue"), 64).await;
    relay.stop().await;
}

#[tokio::test]
async fn a_connection_in_no_room_uses_the_queue_with_its_welcome_ticket() {
    let dir = TempDir::new().unwrap();
    let mut relay = Fixture::start(queue_config(dir.path())).await;
    let welcome = &relay.client.welcome;
    assert!(is_lower_hex(&relay.ticket, 16), "{welcome}");
    assert_eq!(
        welcome["features"],
        json!(["room-forward", "mailbox", "mailbox-queue"])
    );
    assert_eq!(welcome["limits"]["mailboxQueueBytes"], 262_144);
    assert_eq!(welcome["limits"]["mailboxQueueItems"], 64);
    assert_eq!(welcome["limits"]["mailboxQueueSlotBytes"], 4_194_304);

    relay.add(1, "from no room").await;
    // State and blob still need a room.
    let tag = tag(1);
    let state = [("X-Keyguard-Tag", tag.as_str())];
    let put_state = async |relay: &Fixture| relay.request("PUT", "state", 2, &state, "state").await;
    expect_refusal(&put_state(&relay).await, 403, "ticket_required");

    // `joined` gives the same ticket.
    relay.join().await;
    assert_eq!(put_state(&relay).await.status, 204);
    send_json(&mut relay.client, json!({ "t": "leave" })).await;
    send_json(&mut relay.client, json!({ "t": "ping" })).await;
    assert_eq!(recv_json(&mut relay.client).await, json!({ "t": "pong" }));
    expect_refusal(&put_state(&relay).await, 403, "ticket_required");
    relay.add(1, "after a leave").await;

    // A closed connection's ticket is refused.
    let Fixture {
        relay: server,
        client,
        ticket,
    } = relay;
    drop(client);
    server.wait_for_metrics(0, 0).await;
    let slot = slot_id(1);
    let headers = [
        ("X-Keyguard-Ticket", ticket.as_str()),
        ("X-Keyguard-Item", slot.as_str()),
    ];
    let answer = server.http("GET", "/v1/mailbox/queue", &headers).await;
    expect_refusal(&answer, 403, "ticket_required");
    let answer = server
        .http_with_body("PUT", "/v1/mailbox/queue", &headers, "late")
        .await;
    expect_refusal(&answer, 403, "ticket_required");

    // A new connection has its own ticket and finds the slot.
    let other = server.connect().await;
    let ticket = other.welcome["ticket"].as_str().unwrap();
    assert_ne!(ticket, headers[0].1);
    let headers = [
        ("X-Keyguard-Ticket", ticket),
        ("X-Keyguard-Item", slot.as_str()),
    ];
    let answer = server.http("GET", "/v1/mailbox/queue", &headers).await;
    assert_eq!(answer.status, 200);
    assert_eq!(answer.json()["items"].as_array().unwrap().len(), 2);

    // Without storage, `welcome` has no ticket.
    let plain = Relay::start(test_config()).await;
    let welcome = plain.connect().await.welcome;
    assert_eq!(welcome.get("ticket"), None::<&Value>, "{welcome}");
}

#[tokio::test]
async fn a_connection_in_no_room_stays_open_while_it_answers_pings() {
    let dir = TempDir::new().unwrap();
    let mut relay = Fixture::start(Config {
        idle_timeout: Duration::from_secs(1),
        ..queue_config(dir.path())
    })
    .await;
    // Reading lets the client codec answer each server ping with a pong: 2.4 seconds,
    // past the idle timeout.
    for _ in 0..8 {
        expect_silence(&mut relay.client).await;
    }
    send_json(&mut relay.client, json!({ "t": "ping" })).await;
    assert_eq!(recv_json(&mut relay.client).await, json!({ "t": "pong" }));
    relay.add(1, "still open").await;
    relay.stop().await;
}

#[tokio::test]
async fn trimming_under_pressure_keeps_queue_items() {
    let dir = TempDir::new().unwrap();
    let mut config = queue_config(dir.path());
    storage(&mut config).max_bytes = 10_000;
    storage(&mut config).min_free_bytes = 1_000;
    storage(&mut config).queue_percent = 90;
    fast(&mut config);
    let capacity = Arc::new(AtomicU64::new(1_000_000));
    install_volume(&mut config, Arc::clone(&capacity));
    let mut relay = Fixture::start(config).await;
    relay.join().await;
    let kilobyte = "x".repeat(1_000);
    let tag = tag(1);
    for (kind, item) in [("blob", 1), ("state", 2), ("blob", 3)] {
        let put = relay
            .request("PUT", kind, item, &[("X-Keyguard-Tag", &tag)], &kilobyte)
            .await;
        assert_eq!(put.status, 204, "{}", put.body);
    }
    let (a, b) = ("a".repeat(1_000), "b".repeat(1_000));
    relay.add(1, &a).await;
    relay.add(1, &b).await;

    // Headers of 46 bytes, and 86 for queue items. With 1000 bytes kept free, the
    // limit drops to 1000: every blob and state item goes, and no queue item.
    let on_disk = 5_000 + 3 * 46 + 2 * 86;
    capacity.store(1_000 + 1_000 + on_disk - 5_000, Ordering::Relaxed);
    relay
        .relay
        .wait_for_metric(
            "keyguard_relay_mailbox_evictions_total{reason=\"pressure\"}",
            3.0,
        )
        .await;
    for (kind, item) in [("blob", 1), ("state", 2), ("blob", 3)] {
        let get = relay.request("GET", kind, item, &[], "").await;
        assert_eq!(get.status, 404, "{kind} {item}");
    }
    assert_eq!(relay.list(1).await.len(), 2);
    for body in [&a, &b] {
        let fetched = relay.fetch(1, &entry_of(body)).await;
        assert!(fetched.status == 200 && fetched.body == *body);
    }
    assert_eq!(
        relay
            .metric("keyguard_relay_mailbox_items{kind=\"queue\"}")
            .await,
        2.0
    );
    assert_eq!(
        relay
            .metric("keyguard_relay_mailbox_bytes{kind=\"queue\"}")
            .await,
        2_000.0
    );
    // A while later, the queue items are still there.
    tokio::time::sleep(Duration::from_millis(200)).await;
    assert_eq!(relay.list(1).await.len(), 2);
    relay.stop().await;
}

/// Requests from a different network each, by `X-Forwarded-For`, so the fair part of
/// one network doesn't hold them back.
fn share_config(dir: &Path, max_bytes: u64, max_items: usize) -> Config {
    let mut config = queue_config(dir);
    config.trust_proxy = loopback_proxy();
    storage(&mut config).max_bytes = max_bytes;
    storage(&mut config).max_items = max_items;
    storage(&mut config).queue_percent = 50;
    config
}

/// The address of network `n`, an IPv4 /24 of its own.
fn network(n: u8) -> String {
    format!("198.51.{n}.1")
}

async fn put_state(relay: &Fixture, item: u8, body: &str) -> HttpResponse {
    let tag = tag(1);
    relay
        .request("PUT", "state", item, &[("X-Keyguard-Tag", &tag)], body)
        .await
}

#[tokio::test]
async fn the_kind_holds_at_most_its_share_of_the_bytes() {
    let dir = TempDir::new().unwrap();
    let mut relay = Fixture::start(share_config(dir.path(), 10_000, 1_000)).await;
    relay.join().await;

    // 5000 bytes, half of the limit, from five networks within their fair parts.
    for (n, len) in [(1, 1_250), (2, 1_250), (3, 1_250), (4, 1_000), (5, 250)] {
        let body = char::from(b'a' + n).to_string().repeat(len);
        let put = relay.put_from(n, &body, &network(n)).await;
        assert_eq!(put.status, 204, "{n}: {}", put.body);
    }
    let full = relay.put_from(6, "f", &network(6)).await;
    expect_refusal(&full, 507, "storage_full");
    assert_eq!(full.header("retry-after"), Some("300"));
    // State and blobs keep the other half.
    assert_eq!(put_state(&relay, 1, &"s".repeat(1_000)).await.status, 204);
    let delete = relay.delete(2, &entry_of(&"c".repeat(1_250))).await;
    assert_eq!(delete.status, 204);
    assert_eq!(relay.put_from(6, "f", &network(6)).await.status, 204);
    relay.stop().await;
}

#[tokio::test]
async fn the_kind_holds_at_most_its_share_of_the_items() {
    let dir = TempDir::new().unwrap();
    let mut relay = Fixture::start(share_config(dir.path(), 1 << 30, 10)).await;
    relay.join().await;

    // 5 items, half of the limit.
    for n in 1..=5 {
        let put = relay.put_from(n, &n.to_string(), &network(n)).await;
        assert_eq!(put.status, 204, "{n}: {}", put.body);
    }
    expect_refusal(
        &relay.put_from(6, "6", &network(6)).await,
        507,
        "storage_full",
    );
    assert_eq!(put_state(&relay, 2, "s").await.status, 204);
    relay.stop().await;
}

#[tokio::test]
async fn one_network_leaves_the_last_of_the_share_to_others() {
    let dir = TempDir::new().unwrap();
    let mut relay = Fixture::start(share_config(dir.path(), 10_000, 1_000)).await;
    relay.join().await;

    // Up to 80% of the share, 4000 bytes, freely.
    relay.add(1, &"a".repeat(4_000)).await;
    // Past it, one network may hold its part only: half, with one part kept for another.
    expect_refusal(&relay.put(2, "b").await, 507, "storage_full");
    // Another network gets in.
    assert_eq!(relay.put_from(2, "b", &network(2)).await.status, 204);
    relay.stop().await;
}

#[tokio::test]
async fn a_restart_finds_every_slot_in_the_same_order() {
    let dir = TempDir::new().unwrap();
    let mut config = queue_config(dir.path());
    let clock = TestClock::install(&mut config);
    let relay = Fixture::start(config.clone()).await;
    // In one second: only the order the relay keeps tells them apart.
    for body in ["one", "two", "three", "four"] {
        relay.add(1, body).await;
    }
    assert_eq!(relay.delete(1, &entry_of("two")).await.status, 204);
    relay.add(2, "other").await;
    let (first, second) = (relay.list(1).await, relay.list(2).await);
    relay.stop().await;

    // Nothing on disk shows a slot's name.
    let queue = dir.path().join("queue");
    assert_eq!(files_in(&queue).len(), 4);
    for entry in fs::read_dir(queue).unwrap() {
        let entry = entry.unwrap();
        let name = entry.file_name().into_string().unwrap();
        let bytes = fs::read(entry.path()).unwrap();
        for slot in [1u8, 2] {
            assert!(!name.contains(&slot_id(slot)));
            assert!(!bytes.windows(32).any(|window| window == [slot; 32]));
            assert!(
                !bytes
                    .windows(64)
                    .any(|window| window == slot_id(slot).as_bytes())
            );
        }
    }

    clock.advance(5);
    let relay = Fixture::start(config).await;
    assert_eq!(relay.list(1).await, first);
    assert_eq!(relay.list(2).await, second);
    for body in ["one", "three", "four"] {
        let fetched = relay.fetch(1, &entry_of(body)).await;
        assert_eq!((fetched.status, fetched.body.as_str()), (200, body));
    }
    // A new item comes after the restored ones.
    relay.add(1, "five").await;
    let entries: Vec<String> = relay.list(1).await.into_iter().map(|item| item.0).collect();
    assert_eq!(
        entries,
        ["one", "three", "four", "five"].map(entry_of).to_vec()
    );
    assert_eq!(
        relay
            .metric("keyguard_relay_mailbox_items{kind=\"queue\"}")
            .await,
        5.0
    );
    relay.stop().await;
}

#[tokio::test]
async fn requests_need_the_token_a_ticket_a_slot_and_well_formed_headers() {
    let dir = TempDir::new().unwrap();
    let token = "private-relay-token";
    let relay = Relay::start(Config {
        token: Some(token.to_owned()),
        ..queue_config(dir.path())
    })
    .await;
    relay
        .wait_for_metric("keyguard_relay_mailbox_available", 1.0)
        .await;
    let client = Client::welcomed(relay.try_connect("", Some(token)).await.unwrap()).await;
    let ticket = client.welcome["ticket"].as_str().unwrap().to_owned();
    let bearer = format!("Bearer {token}");
    let slot = slot_id(1);
    let entry = entry_of("item");
    let request = |method: &'static str, path: String, headers: Vec<(&'static str, String)>| {
        let relay = &relay;
        async move {
            let headers: Vec<(&str, &str)> = headers
                .iter()
                .map(|(name, value)| (*name, value.as_str()))
                .collect();
            relay
                .http_with_body(method, &format!("/v1/mailbox/{path}"), &headers, "item")
                .await
        }
    };
    let valid = vec![
        ("Authorization", bearer.clone()),
        ("X-Keyguard-Ticket", ticket.clone()),
        ("X-Keyguard-Item", slot.clone()),
    ];

    let answer = request(
        "GET",
        "queue".to_owned(),
        vec![
            ("X-Keyguard-Ticket", ticket.clone()),
            ("X-Keyguard-Item", slot.clone()),
        ],
    )
    .await;
    expect_refusal(&answer, 401, "unauthorized");
    for ticket in [None, Some(format!("{ticket}0")), Some(peer_id(9))] {
        let mut headers = vec![
            ("Authorization", bearer.clone()),
            ("X-Keyguard-Item", slot.clone()),
        ];
        headers.extend(ticket.map(|ticket| ("X-Keyguard-Ticket", ticket)));
        expect_refusal(
            &request("PUT", "queue".to_owned(), headers).await,
            403,
            "ticket_required",
        );
    }
    for item in [
        None,
        Some(slot[1..].to_owned()),
        Some(slot_id(0xab).to_uppercase()),
    ] {
        let mut headers = vec![
            ("Authorization", bearer.clone()),
            ("X-Keyguard-Ticket", ticket.clone()),
        ];
        headers.extend(item.map(|item| ("X-Keyguard-Item", item)));
        for (method, path) in [
            ("PUT", "queue".to_owned()),
            ("GET", format!("queue/{entry}")),
        ] {
            let answer = request(method, path, headers.clone()).await;
            expect_refusal(&answer, 400, "bad_request");
        }
    }
    // Malformed entries.
    for path in [
        "queue/".to_owned(),
        "queue/xyz".to_owned(),
        format!("queue/{}", entry.to_uppercase()),
        format!("queue/{}", &entry[2..]),
        format!("queue/{entry}00"),
        format!("queue/{entry}/x"),
    ] {
        for method in ["GET", "DELETE"] {
            let answer = request(method, path.clone(), valid.clone()).await;
            expect_refusal(&answer, 400, "bad_request");
        }
    }
    // An upload names no tag, and has a decimal lifetime.
    let tag = tag(1);
    for extra in [
        ("X-Keyguard-Tag", tag),
        ("X-Keyguard-Ttl", "soon".to_owned()),
    ] {
        let mut headers = valid.clone();
        headers.push(extra);
        let answer = request("PUT", "queue".to_owned(), headers).await;
        expect_refusal(&answer, 400, "bad_request");
    }
    // The length must be declared.
    let raw = |extra: &str| {
        format!(
            "PUT /v1/mailbox/queue HTTP/1.1\r\nHost: relay\r\nConnection: close\r\n\
             Authorization: {bearer}\r\nX-Keyguard-Ticket: {ticket}\r\nX-Keyguard-Item: {slot}\r\n\
             {extra}\r\n"
        )
    };
    expect_refusal(&relay.raw_http(&raw("")).await, 400, "bad_request");
    let chunked = raw("Transfer-Encoding: chunked\r\n") + "4\r\nitem\r\n0\r\n\r\n";
    expect_refusal(&relay.raw_http(&chunked).await, 400, "bad_request");
    let answer = request("GET", "queue".to_owned(), valid.clone()).await;
    assert_eq!(answer.json(), json!({ "items": [] }));

    // Other methods.
    for (method, path, allow) in [
        ("POST", "queue".to_owned(), "GET, PUT"),
        ("DELETE", "queue".to_owned(), "GET, PUT"),
        ("HEAD", "queue".to_owned(), "GET, PUT"),
        ("PUT", format!("queue/{entry}"), "GET, DELETE"),
        ("HEAD", format!("queue/{entry}"), "GET, DELETE"),
        ("POST", format!("queue/{entry}"), "GET, DELETE"),
    ] {
        let answer = request(method, path.clone(), valid.clone()).await;
        assert_eq!(answer.status, 405, "{method} {path}");
        assert_eq!(answer.header("allow"), Some(allow), "{method} {path}");
    }

    let answer = request("PUT", "queue".to_owned(), valid.clone()).await;
    assert_eq!(answer.status, 204, "{}", answer.body);
    let answer = request("GET", format!("queue/{entry}"), valid.clone()).await;
    assert_eq!((answer.status, answer.body.as_str()), (200, "item"));

    // Without storage, the kind is missing.
    let plain = Relay::start(test_config()).await;
    for (method, path) in [
        ("PUT", "/v1/mailbox/queue".to_owned()),
        ("GET", format!("/v1/mailbox/queue/{entry}")),
    ] {
        expect_refusal(&plain.http(method, &path, &[]).await, 404, "not_found");
    }
}

#[tokio::test]
async fn metrics_count_the_kind_and_its_requests_without_ids() {
    let dir = TempDir::new().unwrap();
    let relay = Fixture::start(queue_config(dir.path())).await;
    relay.add(1, "first").await;
    relay.add(1, "second").await;
    relay.list(1).await;
    assert_eq!(relay.fetch(1, &entry_of("first")).await.status, 200);
    assert_eq!(relay.fetch(1, &entry_of("third")).await.status, 404);
    assert_eq!(relay.delete(1, &entry_of("first")).await.status, 204);
    let metrics = relay.relay.metrics().await;
    for (name, value) in [
        ("keyguard_relay_mailbox_items{kind=\"queue\"}", 1.0),
        ("keyguard_relay_mailbox_bytes{kind=\"queue\"}", 6.0),
        ("keyguard_relay_mailbox_items{kind=\"state\"}", 0.0),
        (
            "keyguard_relay_mailbox_requests_total{op=\"put\",result=\"ok\"}",
            2.0,
        ),
        (
            "keyguard_relay_mailbox_requests_total{op=\"list\",result=\"ok\"}",
            1.0,
        ),
        (
            "keyguard_relay_mailbox_requests_total{op=\"get\",result=\"ok\"}",
            1.0,
        ),
        (
            "keyguard_relay_mailbox_requests_total{op=\"get\",result=\"not_found\"}",
            1.0,
        ),
        (
            "keyguard_relay_mailbox_requests_total{op=\"delete\",result=\"ok\"}",
            1.0,
        ),
    ] {
        assert_eq!(metrics.metric(name), value, "{name}");
    }
    for private in [
        slot_id(1),
        entry_of("first"),
        entry_of("second"),
        relay.ticket.clone(),
    ] {
        assert!(
            !metrics.body.contains(&private),
            "metrics contain {private}"
        );
    }
    relay.stop().await;
}

/// The files in `dir`, which may not exist.
fn files_in(dir: &Path) -> Vec<PathBuf> {
    fs::read_dir(dir)
        .map(|entries| entries.map(|entry| entry.unwrap().path()).collect())
        .unwrap_or_default()
}

/// Waits until `dir` holds `count` files.
async fn wait_for_files(dir: &Path, count: usize) {
    let deadline = Instant::now() + TIMEOUT;
    while files_in(dir).len() != count {
        assert!(
            Instant::now() < deadline,
            "{} files in {dir:?}",
            files_in(dir).len()
        );
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
}

/// Whether the current user ignores file permissions, as root does: then a test of a
/// failing disk has nothing to check.
fn ignores_permissions(dir: &Path) -> bool {
    fs::File::create(dir.join("probe")).is_ok_and(|_| {
        _ = fs::remove_file(dir.join("probe"));
        true
    })
}

#[cfg(unix)]
fn set_mode(path: &Path, mode: u32) {
    use std::os::unix::fs::PermissionsExt;
    fs::set_permissions(path, fs::Permissions::from_mode(mode)).unwrap();
}

/// An upload of `body` to `slot` that has sent the first `sent` bytes, once the relay has
/// created its temp file in `dir`.
async fn start_upload(
    relay: &Fixture,
    dir: &Path,
    slot: u8,
    body: &str,
    sent: usize,
    extra: &str,
) -> TcpStream {
    let head = relay.raw_put(slot, &format!("Content-Length: {}\r\n{extra}", body.len()));
    let mut stream = TcpStream::connect(relay.relay.addr).await.unwrap();
    stream.write_all(head.as_bytes()).await.unwrap();
    stream.write_all(&body.as_bytes()[..sent]).await.unwrap();
    wait_for_files(&dir.join("tmp"), 1).await;
    stream
}

/// Sends the rest of an upload `start_upload` began, and reads the answer.
async fn finish_upload(mut stream: TcpStream, body: &str, sent: usize) -> HttpResponse {
    stream.write_all(&body.as_bytes()[sent..]).await.unwrap();
    let mut raw = Vec::new();
    timeout(TIMEOUT, stream.read_to_end(&mut raw))
        .await
        .unwrap()
        .unwrap();
    HttpResponse::parse(raw)
}

/// Header bytes of a queue item file: the 46 of state and blob items, the slot key and
/// the order.
const QUEUE_HEADER_LEN: usize = 46 + 32 + 8;

#[tokio::test]
async fn a_failed_storage_probe_keeps_queue_items() {
    let dir = TempDir::new().unwrap();
    let mut config = queue_config(dir.path());
    fast(&mut config);
    let failing = Arc::new(AtomicBool::new(false));
    let probe = Arc::clone(&failing);
    let free_space: FreeSpace = Arc::new(move || {
        if probe.load(Ordering::Relaxed) {
            Err(io::Error::other("the volume is gone"))
        } else {
            Ok(1 << 40)
        }
    });
    storage(&mut config).hooks.free_space = Some(free_space);
    let mut relay = Fixture::start(config).await;
    relay.join().await;
    relay.add(1, "kept").await;
    let tag = tag(1);
    let blob = relay
        .request("PUT", "blob", 2, &[("X-Keyguard-Tag", &tag)], "blob")
        .await;
    assert_eq!(blob.status, 204);

    failing.store(true, Ordering::Relaxed);
    relay
        .relay
        .wait_for_metric("keyguard_relay_mailbox_available", 0.0)
        .await;
    let answer = relay.request("GET", "queue", 1, &[], "").await;
    expect_refusal(&answer, 503, "storage_unavailable");
    assert_eq!(answer.header("retry-after"), Some("60"));
    // Retries keep failing meanwhile, and the item stays on disk.
    tokio::time::sleep(Duration::from_millis(200)).await;
    // A concurrent write probe briefly adds a second file to this directory.
    wait_for_files(&dir.path().join("queue"), 1).await;

    failing.store(false, Ordering::Relaxed);
    relay
        .relay
        .wait_for_metric("keyguard_relay_mailbox_available", 1.0)
        .await;
    assert_eq!(relay.list(1).await.len(), 1);
    let fetched = relay.fetch(1, &entry_of("kept")).await;
    assert_eq!((fetched.status, fetched.body.as_str()), (200, "kept"));
    // State and blob items are dropped, as before.
    let blob = relay.request("GET", "blob", 2, &[], "").await;
    expect_refusal(&blob, 404, "not_found");
    relay.stop().await;
}

#[cfg(unix)]
#[tokio::test]
async fn a_queue_item_that_cannot_be_read_keeps_the_store_unavailable() {
    let dir = TempDir::new().unwrap();
    let mut config = queue_config(dir.path());
    fast(&mut config);
    let relay = Fixture::start(config.clone()).await;
    relay.add(1, "unreadable for a while").await;
    relay.stop().await;
    let queue = dir.path().join("queue");
    let [item] = files_in(&queue).try_into().unwrap();
    set_mode(&item, 0o000);
    if fs::File::open(&item).is_ok() {
        // Root reads anyway: nothing to check.
        return;
    }

    let relay = Relay::start(config).await;
    tokio::time::sleep(Duration::from_millis(300)).await;
    assert_eq!(
        relay
            .metrics()
            .await
            .metric("keyguard_relay_mailbox_available"),
        0.0
    );
    assert!(item.exists());

    set_mode(&item, 0o644);
    relay
        .wait_for_metric("keyguard_relay_mailbox_available", 1.0)
        .await;
    let client = relay.connect().await;
    let ticket = client.welcome["ticket"].as_str().unwrap();
    let slot = slot_id(1);
    let headers = [("X-Keyguard-Ticket", ticket), ("X-Keyguard-Item", &slot)];
    let path = format!("/v1/mailbox/queue/{}", entry_of("unreadable for a while"));
    let fetched = relay.http("GET", &path, &headers).await;
    assert_eq!(fetched.status, 200, "{}", fetched.body);
    relay.shutdown().await;
}

#[tokio::test]
async fn the_previous_version_finds_no_queue_items_where_it_reads() {
    let dir = TempDir::new().unwrap();
    let config = queue_config(dir.path());
    let mut relay = Fixture::start(config.clone()).await;
    relay.join().await;
    let tag = tag(1);
    for (kind, item) in [("state", 1), ("blob", 2)] {
        let put = relay
            .request("PUT", kind, item, &[("X-Keyguard-Tag", &tag)], kind)
            .await;
        assert_eq!(put.status, 204, "{}", put.body);
    }
    relay.add(1, "one").await;
    relay.add(1, "two").await;
    relay.stop().await;

    // The previous version reads `items/` and deletes what it can't read: every file
    // there is a state or blob item as it knows them.
    let items = files_in(&dir.path().join("items"));
    assert_eq!(items.len(), 2);
    for item in items {
        let bytes = fs::read(&item).unwrap();
        assert_eq!(&bytes[..5], b"KGMB\x01");
        assert!(matches!(bytes[5], 0 | 1), "kind {}", bytes[5]);
        let len = u64::from_be_bytes(bytes[38..46].try_into().unwrap());
        assert_eq!(bytes.len() as u64, 46 + len);
    }
    // Queue items lie beside them, where it never looks.
    let queued = files_in(&dir.path().join("queue"));
    assert_eq!(queued.len(), 2);
    for item in &queued {
        assert_eq!(&fs::read(item).unwrap()[..6], b"KGMB\x01\x02");
    }

    // A directory as the previous version leaves it: no queue directory.
    fs::remove_dir_all(dir.path().join("queue")).unwrap();
    let mut relay = Fixture::start(config).await;
    relay.join().await;
    for (kind, item) in [("state", 1), ("blob", 2)] {
        let get = relay.request("GET", kind, item, &[], "").await;
        assert_eq!((get.status, get.body.as_str()), (200, kind));
    }
    assert_eq!(relay.list(1).await, []);
    relay.add(1, "three").await;
    assert_eq!(files_in(&dir.path().join("queue")).len(), 1);
    relay.stop().await;
}

#[cfg(unix)]
#[tokio::test]
async fn a_delete_that_cannot_remove_the_file_answers_503() {
    let dir = TempDir::new().unwrap();
    let relay = Fixture::start(queue_config(dir.path())).await;
    relay.add(1, "stuck").await;
    let queue = dir.path().join("queue");
    set_mode(&queue, 0o555);
    if ignores_permissions(&queue) {
        set_mode(&queue, 0o755);
        return;
    }

    let answer = relay.delete(1, &entry_of("stuck")).await;
    expect_refusal(&answer, 503, "storage_unavailable");
    assert_eq!(answer.header("retry-after"), Some("60"));
    // The item stays, and counts.
    assert_eq!(relay.list(1).await.len(), 1);
    assert_eq!(
        relay
            .metric("keyguard_relay_mailbox_items{kind=\"queue\"}")
            .await,
        1.0
    );
    assert_eq!(files_in(&queue).len(), 1);

    set_mode(&queue, 0o755);
    assert_eq!(relay.delete(1, &entry_of("stuck")).await.status, 204);
    assert_eq!(relay.list(1).await, []);
    assert_eq!(files_in(&queue).len(), 0);
    assert_eq!(
        relay
            .metric("keyguard_relay_mailbox_items{kind=\"queue\"}")
            .await,
        0.0
    );
    relay.stop().await;
}

#[tokio::test]
async fn a_limit_that_falls_during_an_upload_refuses_the_item() {
    let dir = TempDir::new().unwrap();
    let mut config = queue_config(dir.path());
    fast(&mut config);
    let capacity = Arc::new(AtomicU64::new(1 << 40));
    install_volume(&mut config, Arc::clone(&capacity));
    let relay = Fixture::start(config).await;
    let body = "z".repeat(1_000);
    let upload = start_upload(&relay, dir.path(), 1, &body, 500, "").await;

    // The volume fills meanwhile: the limit falls to nothing.
    capacity.store(0, Ordering::Relaxed);
    relay
        .relay
        .wait_for_metric("keyguard_relay_mailbox_limit_bytes", 0.0)
        .await;
    let answer = finish_upload(upload, &body, 500).await;
    expect_refusal(&answer, 507, "storage_full");
    assert_eq!(relay.list(1).await, []);
    wait_for_files(&dir.path().join("tmp"), 0).await;
    relay.stop().await;
}

#[tokio::test]
async fn heartbeats_alone_keep_a_queue_ticket_open() {
    let dir = TempDir::new().unwrap();
    let mut relay = Fixture::start(Config {
        idle_timeout: Duration::from_secs(1),
        timeouts: Timeouts {
            ticket_active: Duration::from_secs(1),
            ..Timeouts::default()
        },
        ..queue_config(dir.path())
    })
    .await;
    let mut joined = relay.relay.connect().await;
    let joined_ticket = join_ticket(&mut joined, &room_id(1)).await;

    // Both only answer the relay's pings, for 2.4 seconds: past the idle timeout and the
    // time a ticket stays live.
    for _ in 0..8 {
        expect_silence(&mut relay.client).await;
        expect_silence(&mut joined).await;
    }
    relay.add(1, "pongs only").await;
    let slot = slot_id(1);
    let headers = [
        ("X-Keyguard-Ticket", joined_ticket.as_str()),
        ("X-Keyguard-Item", slot.as_str()),
    ];
    let listed = relay.relay.http("GET", "/v1/mailbox/queue", &headers).await;
    assert_eq!(listed.status, 200, "{}", listed.body);
    // A state or blob request takes a ticket that sent a frame: pongs don't count.
    let state = relay.relay.http("GET", "/v1/mailbox/state", &headers).await;
    expect_refusal(&state, 403, "ticket_required");
    drop(joined);
    relay.stop().await;
}

#[tokio::test]
async fn a_body_changed_on_disk_is_not_served() {
    let dir = TempDir::new().unwrap();
    let relay = Fixture::start(queue_config(dir.path())).await;
    relay.add(1, "original").await;
    relay.add(1, "other").await;
    let entry = entry_of("original");
    let damaged = files_in(&dir.path().join("queue"))
        .into_iter()
        .find(|path| fs::read(path).unwrap().ends_with(b"original"))
        .unwrap();
    let mut bytes = fs::read(&damaged).unwrap();
    bytes[QUEUE_HEADER_LEN] = b'0';
    fs::write(&damaged, bytes).unwrap();

    expect_refusal(&relay.fetch(1, &entry).await, 404, "not_found");
    assert_eq!(relay.list(1).await.len(), 1);
    assert!(!damaged.exists());
    // An add of the body stores it again.
    relay.add(1, "original").await;
    let fetched = relay.fetch(1, &entry).await;
    assert_eq!((fetched.status, fetched.body.as_str()), (200, "original"));
    relay.stop().await;
}

#[tokio::test]
async fn malformed_and_expired_orders_do_not_block_new_queue_items() {
    for (order, age) in [(u64::MAX, 0), (u64::MAX - 1, 60)] {
        let dir = TempDir::new().unwrap();
        let mut config = queue_config(dir.path());
        let clock = TestClock::install(&mut config);
        let relay = Fixture::start(config.clone()).await;
        let reply = relay.put_with(1, "last", &[("X-Keyguard-Ttl", "60")]).await;
        assert_eq!(reply.status, 204);
        relay.stop().await;
        let [item] = files_in(&dir.path().join("queue")).try_into().unwrap();
        let mut bytes = fs::read(&item).unwrap();
        bytes[QUEUE_HEADER_LEN - 8..QUEUE_HEADER_LEN].copy_from_slice(&order.to_be_bytes());
        fs::write(&item, bytes).unwrap();
        clock.advance(age);

        let relay = Fixture::start(config).await;
        assert_eq!(relay.list(1).await, []);
        assert!(!item.exists());
        for body in ["next", "after"] {
            relay.add(1, body).await;
        }
        let entries: Vec<String> = relay.list(1).await.into_iter().map(|item| item.0).collect();
        assert_eq!(entries, [entry_of("next"), entry_of("after")]);
        relay.stop().await;
    }
}

#[tokio::test]
async fn an_upload_slower_than_its_lifetime_is_stored_live() {
    let dir = TempDir::new().unwrap();
    let mut config = queue_config(dir.path());
    let clock = TestClock::install(&mut config);
    let relay = Fixture::start(config).await;
    let body = "slow";
    let upload = start_upload(&relay, dir.path(), 1, body, 2, "X-Keyguard-Ttl: 60\r\n").await;
    clock.advance(100);
    let answer = finish_upload(upload, body, 2).await;
    assert_eq!(answer.status, 204, "{}", answer.body);
    let expires = clock.now() + 60;
    assert_eq!(
        answer.header("x-keyguard-expires"),
        Some(expires.to_string().as_str())
    );
    assert_eq!(relay.list(1).await, [(entry_of(body), 4, expires)]);

    // A body the slot holds keeps its first expiry.
    clock.advance(30);
    let again = relay.put_with(1, body, &[("X-Keyguard-Ttl", "600")]).await;
    assert_eq!(again.status, 204);
    assert_eq!(
        again.header("x-keyguard-expires"),
        Some(expires.to_string().as_str())
    );
    relay.stop().await;
}

#[tokio::test]
async fn a_clock_set_back_does_not_put_a_slot_past_its_cap() {
    let dir = TempDir::new().unwrap();
    let mut config = queue_config(dir.path());
    let clock = TestClock::install(&mut config);
    let relay = Fixture::start(config).await;
    let short = relay
        .put_with(1, "short", &[("X-Keyguard-Ttl", "60")])
        .await;
    assert_eq!(short.status, 204);
    for n in 0..63 {
        relay.add(1, &format!("item {n}")).await;
    }
    clock.advance(60);
    // The expired item's room goes to another.
    relay.add(1, "item 63").await;

    clock.rewind(60);
    let listed = relay.list(1).await;
    assert_eq!(listed.len(), 64);
    assert!(listed.iter().all(|item| item.0 != entry_of("short")));
    expect_refusal(&relay.put(1, "item 64").await, 507, "slot_full");
    wait_for_files(&dir.path().join("queue"), 64).await;
    relay.stop().await;
}

/// The entries of each slot of a batch list answer.
fn batch_entries(answer: &HttpResponse) -> Vec<Vec<String>> {
    assert_eq!(answer.status, 200, "{}", answer.body);
    answer.json()["slots"]
        .as_array()
        .expect("a list of slots")
        .iter()
        .map(|slot| {
            slot["items"]
                .as_array()
                .expect("a list of items")
                .iter()
                .map(|item| item["entry"].as_str().unwrap().to_owned())
                .collect()
        })
        .collect()
}

#[tokio::test]
async fn a_batch_lists_many_slots_and_deletes_many_items() {
    let dir = TempDir::new().unwrap();
    let relay = Fixture::start(queue_config(dir.path())).await;
    let limits = &relay.client.welcome["limits"];
    assert_eq!(limits["mailboxBatchSlots"], 128);
    assert_eq!(limits["mailboxBatchItems"], 256);
    for (slot, body) in [(1, "a"), (1, "b"), (2, "c")] {
        relay.add(slot, body).await;
    }

    // In the order asked, each oldest first; a slot nobody used is empty.
    let list = json!({ "slots": [slot_id(2), slot_id(1), slot_id(9)] });
    let listed = relay.batch("list", &list).await;
    assert_eq!(listed.header("cache-control"), Some("no-store"));
    assert_eq!(
        batch_entries(&listed),
        [
            vec![entry_of("c")],
            vec![entry_of("a"), entry_of("b")],
            vec![],
        ]
    );

    // An item that is gone counts as deleted, and so does the same delete again.
    let delete = json!({ "items": [
        { "slot": slot_id(1), "entry": entry_of("a") },
        { "slot": slot_id(2), "entry": entry_of("c") },
        { "slot": slot_id(3), "entry": entry_of("never") },
    ] });
    for _ in 0..2 {
        let deleted = relay.batch("delete", &delete).await;
        assert_eq!(deleted.status, 200, "{}", deleted.body);
        assert_eq!(deleted.json(), json!({ "failed": [] }));
    }
    assert_eq!(
        batch_entries(&relay.batch("list", &list).await),
        [vec![], vec![entry_of("b")], vec![]]
    );
    expect_refusal(&relay.fetch(1, &entry_of("a")).await, 404, "not_found");
    relay.stop().await;
}

#[tokio::test]
async fn the_minimum_request_allowance_admits_the_largest_batches() {
    let dir = TempDir::new().unwrap();
    let mut config = queue_config(dir.path());
    storage(&mut config).requests_per_minute = 4;

    let relay = Fixture::start(config.clone()).await;
    let slots: Vec<_> = (0..MAILBOX_BATCH_SLOTS)
        .map(|n| format!("{n:064x}"))
        .collect();
    let listed = relay.batch("list", &json!({ "slots": slots })).await;
    assert_eq!(
        batch_entries(&listed),
        vec![Vec::<String>::new(); slots.len()]
    );
    relay.stop().await;

    let relay = Fixture::start(config).await;
    let items: Vec<_> = (0..MAILBOX_BATCH_ITEMS)
        .map(|n| json!({ "slot": slot_id(1), "entry": format!("{n:032x}") }))
        .collect();
    let deleted = relay.batch("delete", &json!({ "items": items })).await;
    assert_eq!(deleted.status, 200, "{}", deleted.body);
    assert_eq!(deleted.json(), json!({ "failed": [] }));
    relay.stop().await;
}

#[tokio::test]
async fn a_refused_batch_waits_for_every_unit_of_its_next_attempt() {
    let dir = TempDir::new().unwrap();
    let mut config = queue_config(dir.path());
    // The first batch leaves just enough for admission of the second.
    storage(&mut config).requests_per_minute = 5;
    let relay = Fixture::start(config).await;
    let slots: Vec<_> = (0..MAILBOX_BATCH_SLOTS)
        .map(|n| format!("{n:064x}"))
        .collect();
    let list = json!({ "slots": slots });
    assert_eq!(relay.batch("list", &list).await.status, 200);
    let refused = relay.batch("list", &list).await;
    expect_refusal(&refused, 429, "rate_limited");
    assert_eq!(refused.header("retry-after"), Some("48"));
    relay.stop().await;
}

#[tokio::test]
async fn a_batch_takes_post_well_formed_names_and_a_ticket() {
    let dir = TempDir::new().unwrap();
    let relay = Fixture::start(queue_config(dir.path())).await;
    for path in ["list", "delete"] {
        let get = relay
            .request("GET", &format!("queue/{path}"), 1, &[], "")
            .await;
        assert_eq!(get.status, 405, "{path}");
        assert_eq!(get.header("allow"), Some("POST"));
    }
    let slot = slot_id(1);
    for (path, body) in [
        ("list", json!({ "slots": [] })),
        ("list", json!({ "slots": [slot, slot] })),
        ("list", json!({ "slots": [slot_id(0xab).to_uppercase()] })),
        ("list", json!({ "slot": [slot] })),
        ("delete", json!({ "items": [] })),
        (
            "delete",
            json!({ "items": [{ "slot": slot, "entry": "00" }] }),
        ),
    ] {
        expect_refusal(&relay.batch(path, &body).await, 400, "bad_request");
    }
    let many: Vec<String> = (0..=128).map(|n: u16| format!("{n:064x}")).collect();
    expect_refusal(
        &relay.batch("list", &json!({ "slots": many })).await,
        400,
        "bad_request",
    );
    // Over the body cap, before it is read.
    let head = format!(
        "POST /v1/mailbox/queue/list HTTP/1.1\r\nHost: relay\r\nConnection: close\r\n\
         X-Keyguard-Ticket: {}\r\nContent-Length: 65537\r\n\r\n",
        relay.ticket,
    );
    expect_refusal(&relay.relay.raw_http(&head).await, 413, "item_too_big");
    // No ticket.
    let answer = relay
        .relay
        .http_with_body(
            "POST",
            "/v1/mailbox/queue/list",
            &[],
            &json!({ "slots": [slot] }).to_string(),
        )
        .await;
    expect_refusal(&answer, 403, "ticket_required");
    relay.stop().await;
}

#[tokio::test]
async fn a_volume_short_of_inodes_refuses_new_items_and_keeps_serving() {
    let dir = TempDir::new().unwrap();
    let mut config = queue_config(dir.path());
    storage(&mut config).queue_percent = 100;
    config.trust_proxy = loopback_proxy();
    // The relay keeps 1,024 inodes free: room for 3 items. Each from its own network,
    // so the fair part leaves them all in.
    install_inodes(&mut config, Arc::new(AtomicU64::new(1_024 + 3)));
    let relay = Fixture::start(config).await;
    for (n, body) in [(1, "one"), (2, "two"), (3, "three")] {
        let put = relay.put_from(1, body, &network(n)).await;
        assert_eq!(put.status, 204, "{body}: {}", put.body);
    }
    expect_refusal(
        &relay.put_from(1, "four", &network(4)).await,
        507,
        "storage_full",
    );

    // Storage still works: the items list, fetch and delete, and a deleted item makes
    // room for another.
    assert_eq!(relay.list(1).await.len(), 3);
    let fetched = relay.fetch(1, &entry_of("two")).await;
    assert_eq!((fetched.status, fetched.body.as_str()), (200, "two"));
    assert_eq!(relay.delete(1, &entry_of("one")).await.status, 204);
    let put = relay.put_from(1, "four", &network(4)).await;
    assert_eq!(put.status, 204, "{}", put.body);
    assert_eq!(relay.metric("keyguard_relay_mailbox_available").await, 1.0);
}
