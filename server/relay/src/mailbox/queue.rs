//! `/v1/mailbox/queue`: slots that hold many small items until their receiver deletes
//! them.
//!
//! A slot is named by the 32 bytes of `X-Keyguard-Item`, a capability as an item id is.
//! An item's name in its slot, its entry, is the first 16 bytes of the SHA-256 of its
//! body. An identical `PUT` keeps the original item while it is live. Requests take the
//! ticket of an open connection, in a room or not: a device may have no room left.

use std::io;
use std::net::IpAddr;
use std::pin::Pin;
use std::sync::Arc;
use std::task::{Context, Poll};

use axum::Json;
use axum::body::{Body, Bytes};
use axum::http::{HeaderMap, HeaderName, HeaderValue, Method, StatusCode, Uri};
use axum::response::{IntoResponse, Response};
use hyper::body::Frame;
use serde::Serialize;
use tokio::fs::File;
use tokio::sync::OwnedSemaphorePermit;
use tokio::time::{Instant, timeout_at};

use super::{
    EXPIRES, Mailbox, Op, READ_CHUNK, Reply, TAG, admit, blocking, content_headers, content_length,
    finish, io_failed, look_up, method_not_allowed, timed_out, ttl_of, upload, upload_failed,
};
use crate::protocol::{ErrorCode, decode_hex, encode_hex};
use crate::store::{
    CommitError, Deleted, Header, Kind, QueueRead, Refusal, SlotKey, TAG_LEN, Tag, queue_file,
    slot_key,
};
use crate::ticket::Tickets;
use crate::{AppState, MAILBOX_MAX_QUEUE_BYTES};

mod batch;

use batch::Batch;

const ENTRY: HeaderName = HeaderName::from_static("x-keyguard-entry");

/// The entry of a queue path, after the mailbox prefix: `Some(None)` for `queue`,
/// `Some(Some(entry))` for `queue/<entry>`, `None` for the paths of other kinds.
pub(super) fn route(path: &str) -> Option<Option<&str>> {
    if path == "queue" {
        return Some(None);
    }
    path.strip_prefix("queue/").map(Some)
}

/// A request on a slot.
enum Request {
    Put,
    List,
    Get(Tag),
    Delete(Tag),
}

/// `PUT` and `GET` on `/v1/mailbox/queue`, `GET` and `DELETE` on
/// `/v1/mailbox/queue/<entry>`.
#[allow(clippy::too_many_arguments)]
pub(super) async fn handle(
    state: &AppState,
    mailbox: &Mailbox,
    key: IpAddr,
    method: Method,
    headers: &HeaderMap,
    uri: &Uri,
    entry: Option<String>,
    body: Body,
) -> Response {
    if let Some(batch) = entry.as_deref().and_then(Batch::of) {
        if method != Method::POST {
            return method_not_allowed("POST");
        }
        return batch::handle(state, mailbox, key, headers, uri, batch, body).await;
    }
    let op = match (&entry, method) {
        (None, Method::PUT) => Op::Put,
        (None, Method::GET) => Op::List,
        (Some(_), Method::GET) => Op::Get,
        (Some(_), Method::DELETE) => Op::Delete,
        (None, _) => return method_not_allowed("GET, PUT"),
        (Some(_), _) => return method_not_allowed("GET, DELETE"),
    };
    // For the whole request, so neither a slow client nor a disk that hangs holds it.
    let deadline = Instant::now() + state.config.timeouts.mailbox_body;
    let reply = match admit(state, key, headers, uri, Tickets::is_open) {
        Ok(slot) => {
            let request = match (op, entry.as_deref().map(decode_hex::<TAG_LEN>)) {
                (Op::Put, None) => Some(Request::Put),
                (Op::List, None) => Some(Request::List),
                (Op::Get, Some(Some(entry))) => Some(Request::Get(entry)),
                (Op::Delete, Some(Some(entry))) => Some(Request::Delete(entry)),
                // A malformed entry.
                _ => None,
            };
            let slot = slot_key(&slot);
            let work = async {
                match request {
                    Some(Request::Put) => put(mailbox, key, slot, headers, body).await,
                    Some(Request::List) => list(mailbox, &slot),
                    Some(Request::Get(entry)) => fetch(mailbox, &slot, &entry, deadline).await,
                    Some(Request::Delete(entry)) => delete(mailbox, &slot, &entry).await,
                    None => Reply::bad_request(),
                }
            };
            timeout_at(deadline, work)
                .await
                .unwrap_or_else(|_| timed_out(op))
        }
        Err(reply) => *reply,
    };
    finish(mailbox, op, reply)
}

/// `PUT`: adds the body to the slot, unless the slot holds it already. Either way, the
/// answer names the entry and its expiry.
async fn put(
    mailbox: &Mailbox,
    key: IpAddr,
    slot: SlotKey,
    headers: &HeaderMap,
    body: Body,
) -> Reply {
    let Some(len) = content_length(headers) else {
        return Reply::bad_request();
    };
    if len > MAILBOX_MAX_QUEUE_BYTES {
        return Reply::error(StatusCode::PAYLOAD_TOO_LARGE, ErrorCode::ItemTooBig);
    }
    // The body names the item, not a tag. The commit may cut the lifetime, see
    // `Store::commit_queue`.
    let ttl = ttl_of(headers, mailbox.store.queue_max_ttl()).filter(|_| !headers.contains_key(TAG));
    let Some(ttl) = ttl else {
        return Reply::bad_request();
    };
    let store = &mailbox.store;
    // Before any of the body is read.
    let reservation = match store.reserve_queue(key, slot, len) {
        Ok(reservation) => reservation,
        Err(refusal) => return Reply::refused(refusal),
    };
    if let Err(wait) = mailbox.uploads.try_take(key, len, Instant::now()) {
        return Reply::error(StatusCode::TOO_MANY_REQUESTS, ErrorCode::RateLimited)
            .retry_after(wait.as_secs_f64().ceil() as u64);
    }
    let header = Header {
        kind: Kind::Queue,
        // The entry, once the body is in.
        tag: [0; TAG_LEN],
        // Set when the item is published, so a slow upload isn't stored expired.
        created_at: 0,
        expires_at: 0,
        len,
    };
    let creating = Arc::clone(store);
    let (mut temp, file) = match blocking(move || creating.create_temp()).await {
        Some(Ok(created)) => created,
        Some(Err(error)) => return io_failed(store, error).await,
        None => return Reply::refused(Refusal::Unavailable),
    };
    temp.count_for(&reservation);
    let place = reservation.queue_place();
    let header = match upload(File::from_std(file), header, place, body).await {
        Ok(header) => header,
        Err(failure) => return upload_failed(store, temp, failure).await,
    };
    let committing = Arc::clone(store);
    let committed = blocking(move || committing.commit_queue(reservation, temp, header, ttl)).await;
    match committed {
        Some(Ok(held)) => {
            let mut response = StatusCode::NO_CONTENT.into_response();
            let headers = response.headers_mut();
            headers.insert(
                ENTRY,
                HeaderValue::try_from(encode_hex(&held.tag)).expect("hex is a valid header value"),
            );
            headers.insert(EXPIRES, HeaderValue::from(held.expires_at));
            Reply::ok(response)
        }
        Some(Err(CommitError::Io(error))) => io_failed(store, error).await,
        Some(Err(CommitError::Refused(refusal))) => Reply::refused(refusal),
        Some(Err(CommitError::Exists)) => unreachable!("only a write-once upload finds an item"),
        None => Reply::refused(Refusal::Unavailable),
    }
}

/// `{"items":[...]}` of a listed slot.
#[derive(Serialize)]
pub(super) struct Listing {
    items: Vec<Listed>,
}

impl Listing {
    /// The listing of a slot of the live items of `headers`, oldest first.
    pub(super) fn of(headers: &[Header]) -> Self {
        let items = headers
            .iter()
            .map(|header| Listed {
                entry: encode_hex(&header.tag),
                length: header.len,
                expires: header.expires_at,
            })
            .collect();
        Self { items }
    }
}

#[derive(Serialize)]
struct Listed {
    entry: String,
    length: u64,
    /// Unix seconds.
    expires: u64,
}

/// `GET` of the slot: its live items, oldest first. A slot nobody used lists as empty.
fn list(mailbox: &Mailbox, slot: &SlotKey) -> Reply {
    let store = &mailbox.store;
    let Some(headers) = store.list(slot, store.now()) else {
        return Reply::refused(Refusal::Unavailable);
    };
    Reply::ok(Json(Listing::of(&headers)).into_response())
}

/// `GET` of one item. Its body is checked against its entry first: a damaged item is
/// deleted, and missing. The body sits in memory until sent, within
/// [`super::QUEUE_READ_KIB`] for every download together.
async fn fetch(mailbox: &Mailbox, slot: &SlotKey, entry: &Tag, deadline: Instant) -> Reply {
    let store = &mailbox.store;
    let now = store.now();
    let file = queue_file(slot, entry);
    let header = match look_up(store, file, Kind::Queue, now) {
        Ok(header) => header,
        Err(reply) => return *reply,
    };
    let kib = u32::try_from(header.len.div_ceil(1024).max(1)).unwrap_or(u32::MAX);
    let Ok(permit) = Arc::clone(&mailbox.queue_reads).try_acquire_many_owned(kib) else {
        return Reply::error(StatusCode::SERVICE_UNAVAILABLE, ErrorCode::RateLimited)
            .retry_after(1);
    };
    // The item may have been deleted since the lookup.
    let reading = Arc::clone(store);
    let entry = *entry;
    let (header, body, permit) =
        match read_with_permit(permit, move || reading.read_queue(&file, &entry, now)).await {
            Some((QueueRead::Found(header, body), permit)) => (header, body, permit),
            Some((QueueRead::Missing, _)) => return Reply::not_found(),
            Some((QueueRead::Unavailable, _)) | None => {
                return Reply::refused(Refusal::Unavailable);
            }
        };
    let body = if body.is_empty() {
        Body::empty()
    } else {
        Body::new(QueueBody {
            remaining: Bytes::from_owner(Held {
                body,
                _permit: permit,
            }),
            deadline,
        })
    };
    let mut response = body.into_response();
    content_headers(&mut response, header.len);
    response
        .headers_mut()
        .insert(EXPIRES, HeaderValue::from(header.expires_at));
    Reply::ok(response)
}

/// Holds the read budget through the blocking job, even if the request is cancelled.
async fn read_with_permit(
    permit: OwnedSemaphorePermit,
    read: impl FnOnce() -> QueueRead + Send + 'static,
) -> Option<(QueueRead, OwnedSemaphorePermit)> {
    blocking(move || (read(), permit)).await
}

/// The allocation and its share of [`super::QUEUE_READ_KIB`] live until the last
/// slice is dropped, even if the transport outlives the response body.
struct Held {
    body: Vec<u8>,
    _permit: OwnedSemaphorePermit,
}

impl AsRef<[u8]> for Held {
    fn as_ref(&self) -> &[u8] {
        &self.body
    }
}

/// Serve slices of the checked item on demand without copying it into file buffers.
/// The deadline stops new frames. Slices already buffered by Hyper still count
/// against the budget until sent or dropped, including on a socket write stall.
struct QueueBody {
    remaining: Bytes,
    deadline: Instant,
}

impl hyper::body::Body for QueueBody {
    type Data = Bytes;
    type Error = io::Error;

    fn poll_frame(
        mut self: Pin<&mut Self>,
        _cx: &mut Context<'_>,
    ) -> Poll<Option<io::Result<Frame<Bytes>>>> {
        if self.remaining.is_empty() {
            return Poll::Ready(None);
        }
        if Instant::now() >= self.deadline {
            self.remaining = Bytes::new();
            return Poll::Ready(Some(Err(io::ErrorKind::TimedOut.into())));
        }
        let len = self.remaining.len().min(READ_CHUNK);
        Poll::Ready(Some(Ok(Frame::data(self.remaining.split_to(len)))))
    }
}

/// `DELETE` of one item. An item that is gone already is as good as deleted.
async fn delete(mailbox: &Mailbox, slot: &SlotKey, entry: &Tag) -> Reply {
    let file = queue_file(slot, entry);
    let store = Arc::clone(&mailbox.store);
    match blocking(move || store.delete(&file, Kind::Queue, None)).await {
        Some(Deleted::Yes | Deleted::Missing | Deleted::TagMismatch) => {
            Reply::ok(StatusCode::NO_CONTENT.into_response())
        }
        Some(Deleted::Unavailable) | None => Reply::refused(Refusal::Unavailable),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::config::MailboxConfig;
    use crate::mailbox::header_hex;
    use axum::http::header::{CONTENT_LENGTH, RETRY_AFTER};
    use futures_util::StreamExt;
    use std::path::Path;
    use std::sync::mpsc;
    use std::time::Duration;
    use tokio::sync::{Semaphore, oneshot};
    use tokio::time::timeout;

    /// Store one item with just enough read budget for a single download.
    async fn stored_item(dir: &Path, body: Vec<u8>) -> (Mailbox, SlotKey, Tag) {
        let config = MailboxConfig {
            min_free_bytes: 0,
            ..MailboxConfig::new(dir)
        };
        let mut mailbox = Mailbox::new(&config, Instant::now());
        mailbox.queue_reads = Arc::new(Semaphore::new(body.len().div_ceil(1024).max(1)));
        mailbox.store.retry();
        let slot = slot_key(&[1; 32]);
        let mut headers = HeaderMap::new();
        headers.insert(CONTENT_LENGTH, HeaderValue::from(body.len()));
        let key = "203.0.113.1".parse().unwrap();
        let reply = put(&mailbox, key, slot, &headers, Body::from(body)).await;
        assert_eq!(reply.response.status(), StatusCode::NO_CONTENT);
        let entry = header_hex(reply.response.headers(), &ENTRY).unwrap();
        (mailbox, slot, entry)
    }

    #[tokio::test]
    async fn an_unpolled_response_holds_the_read_budget_until_dropped() {
        let dir = tempfile::tempdir().unwrap();
        let (mailbox, slot, entry) = stored_item(dir.path(), vec![1]).await;
        let deadline = Instant::now() + Duration::from_secs(60);
        let reply = fetch(&mailbox, &slot, &entry, deadline).await;
        assert_eq!(reply.response.status(), StatusCode::OK);

        tokio::task::yield_now().await;
        let blocked = fetch(&mailbox, &slot, &entry, deadline).await;
        assert_eq!(blocked.response.status(), StatusCode::SERVICE_UNAVAILABLE);
        assert_eq!(blocked.response.headers()[RETRY_AFTER], "1");
        drop(reply);
        assert_eq!(mailbox.queue_reads.available_permits(), 1);
    }

    #[tokio::test]
    async fn a_stalled_download_holds_the_budget_through_the_last_live_chunk() {
        let dir = tempfile::tempdir().unwrap();
        let len = READ_CHUNK * 2 + 1;
        let (mailbox, slot, entry) = stored_item(dir.path(), vec![7; len]).await;
        let deadline = Instant::now() + Duration::from_secs(60);
        let reply = fetch(&mailbox, &slot, &entry, deadline).await;
        let mut stream = reply.response.into_body().into_data_stream();
        let first = stream.next().await.unwrap().unwrap();
        assert_eq!(first.len(), READ_CHUNK);
        tokio::task::yield_now().await;
        assert_eq!(mailbox.queue_reads.available_permits(), 0);

        // The transport can keep a frame after it abandons the rest of the response.
        drop(stream);
        tokio::task::yield_now().await;
        assert_eq!(mailbox.queue_reads.available_permits(), 0);
        drop(first);
        assert_eq!(mailbox.queue_reads.available_permits(), len.div_ceil(1024));
    }

    #[tokio::test]
    async fn a_short_final_chunk_keeps_the_budget_after_the_response_ends() {
        let dir = tempfile::tempdir().unwrap();
        let mut body = vec![1; READ_CHUNK];
        body.push(2);
        let (mailbox, slot, entry) = stored_item(dir.path(), body).await;
        let deadline = Instant::now() + Duration::from_secs(60);
        let reply = fetch(&mailbox, &slot, &entry, deadline).await;
        let mut stream = reply.response.into_body().into_data_stream();
        let first = stream.next().await.unwrap().unwrap();
        assert_eq!(first.len(), READ_CHUNK);
        assert!(first.iter().all(|&byte| byte == 1));
        drop(first);
        let last = stream.next().await.unwrap().unwrap();
        assert_eq!(last[..], [2]);
        assert!(stream.next().await.is_none());
        assert_eq!(mailbox.queue_reads.available_permits(), 0);
        drop(last);
        assert_eq!(
            mailbox.queue_reads.available_permits(),
            READ_CHUNK / 1024 + 1
        );
    }

    #[tokio::test]
    async fn an_expired_download_releases_unsent_bytes_and_ends_the_stream() {
        let dir = tempfile::tempdir().unwrap();
        let (mailbox, slot, entry) = stored_item(dir.path(), vec![1]).await;
        let reply = fetch(&mailbox, &slot, &entry, Instant::now()).await;
        let mut stream = reply.response.into_body().into_data_stream();
        assert!(stream.next().await.unwrap().is_err());
        assert_eq!(mailbox.queue_reads.available_permits(), 1);
        assert!(stream.next().await.is_none());
    }

    #[tokio::test]
    async fn an_empty_response_holds_no_read_budget() {
        let dir = tempfile::tempdir().unwrap();
        let (mailbox, slot, entry) = stored_item(dir.path(), Vec::new()).await;
        let deadline = Instant::now() + Duration::from_secs(60);
        let reply = fetch(&mailbox, &slot, &entry, deadline).await;
        assert_eq!(reply.response.status(), StatusCode::OK);
        assert_eq!(reply.response.headers()[CONTENT_LENGTH], "0");
        assert_eq!(mailbox.queue_reads.available_permits(), 1);
        let mut stream = reply.response.into_body().into_data_stream();
        assert!(stream.next().await.is_none());
    }

    #[tokio::test]
    async fn a_cancelled_fetch_keeps_its_permit_until_the_read_finishes() {
        let budget = Arc::new(Semaphore::new(1));
        let permit = Arc::clone(&budget).try_acquire_owned().unwrap();
        let (started, reading) = oneshot::channel();
        let (finish, gate) = mpsc::channel();
        let request = tokio::spawn(read_with_permit(permit, move || {
            started.send(()).unwrap();
            gate.recv().unwrap();
            QueueRead::Found(
                Header {
                    kind: Kind::Queue,
                    tag: [0; TAG_LEN],
                    created_at: 0,
                    expires_at: 60,
                    len: 1,
                },
                vec![1],
            )
        }));

        reading.await.unwrap();
        request.abort();
        assert!(matches!(request.await, Err(error) if error.is_cancelled()));
        assert_eq!(budget.available_permits(), 0);

        finish.send(()).unwrap();
        let _permit = timeout(Duration::from_secs(5), budget.acquire())
            .await
            .unwrap()
            .unwrap();
    }

    #[test]
    fn queue_paths_name_the_slot_or_an_entry() {
        assert_eq!(route("queue"), Some(None));
        assert_eq!(route("queue/"), Some(Some("")));
        assert_eq!(route("queue/0a"), Some(Some("0a")));
        assert_eq!(route("queue/a/b"), Some(Some("a/b")));
        for other in ["state", "blob", "queues", "queue2/x", ""] {
            assert_eq!(route(other), None, "{other}");
        }
    }
}
