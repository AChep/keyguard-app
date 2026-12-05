//! `POST /v1/mailbox/queue/list` and `POST /v1/mailbox/queue/delete`: the slots or items
//! of many requests in one.
//!
//! Slot names and entries travel in the JSON body, never in the URL. A batch costs one
//! mailbox request per [`MAILBOX_BATCH_SLOTS_PER_UNIT`] slots it lists, or
//! [`MAILBOX_BATCH_ITEMS_PER_UNIT`] items it deletes, at least one.

use std::collections::HashSet;
use std::net::IpAddr;
use std::sync::Arc;

use axum::Json;
use axum::body::{Body, to_bytes};
use axum::http::{HeaderMap, StatusCode, Uri};
use axum::response::{IntoResponse, Response};
use serde::{Deserialize, Serialize};
use tokio::time::{Instant, timeout_at};

use super::super::{Mailbox, Op, Reply, admit_ticket, blocking, content_length, finish, timed_out};
use super::Listing;
use crate::protocol::{ErrorCode, decode_hex};
use crate::store::{FileId, Refusal, SlotKey, TAG_LEN, queue_file, slot_key};
use crate::ticket::Tickets;
use crate::{
    AppState, MAILBOX_BATCH_BODY_BYTES, MAILBOX_BATCH_ITEMS, MAILBOX_BATCH_ITEMS_PER_UNIT,
    MAILBOX_BATCH_SLOTS, MAILBOX_BATCH_SLOTS_PER_UNIT,
};

/// A batch.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(in crate::mailbox) enum Batch {
    List,
    Delete,
}

impl Batch {
    /// The batch of a path after `queue/`, if it names one.
    pub(in crate::mailbox) fn of(path: &str) -> Option<Self> {
        match path {
            "list" => Some(Self::List),
            "delete" => Some(Self::Delete),
            _ => None,
        }
    }

    fn op(self) -> Op {
        match self {
            Self::List => Op::ListMany,
            Self::Delete => Op::DeleteMany,
        }
    }
}

/// `{"slots":["<64 hex>",...]}`.
#[derive(Deserialize)]
struct ListRequest {
    slots: Vec<String>,
}

/// `{"items":[{"slot":"<64 hex>","entry":"<32 hex>"},...]}`.
#[derive(Deserialize)]
struct DeleteRequest {
    items: Vec<ItemRequest>,
}

#[derive(Deserialize)]
struct ItemRequest {
    slot: String,
    entry: String,
}

/// `{"slots":[{"items":[...]},...]}`: each slot's listing, in the order asked.
#[derive(Serialize)]
struct ListAnswer {
    slots: Vec<Listing>,
}

/// `{"failed":[i,...]}`: the indices of the items whose files couldn't be deleted.
#[derive(Serialize)]
struct DeleteAnswer {
    failed: Vec<usize>,
}

/// A batch on `/v1/mailbox/queue/{list,delete}`, which takes the ticket of an open
/// connection, as a single queue request does.
pub(in crate::mailbox) async fn handle(
    state: &AppState,
    mailbox: &Mailbox,
    key: IpAddr,
    headers: &HeaderMap,
    uri: &Uri,
    batch: Batch,
    body: Body,
) -> Response {
    let op = batch.op();
    // For the whole request, as for a single one.
    let deadline = Instant::now() + state.config.timeouts.mailbox_body;
    let reply = match admit_ticket(state, key, headers, uri, Tickets::is_open) {
        Ok(()) => timeout_at(deadline, run(mailbox, key, headers, batch, body))
            .await
            .unwrap_or_else(|_| timed_out(op)),
        Err(reply) => *reply,
    };
    finish(mailbox, op, reply)
}

async fn run(
    mailbox: &Mailbox,
    key: IpAddr,
    headers: &HeaderMap,
    batch: Batch,
    body: Body,
) -> Reply {
    let Some(len) = content_length(headers) else {
        return Reply::bad_request();
    };
    if len > MAILBOX_BATCH_BODY_BYTES {
        return Reply::error(StatusCode::PAYLOAD_TOO_LARGE, ErrorCode::ItemTooBig);
    }
    let Ok(bytes) = to_bytes(body, len as usize).await else {
        return Reply::bad_request();
    };
    if bytes.len() as u64 != len {
        return Reply::bad_request();
    }
    match batch {
        Batch::List => match parse_list(&bytes) {
            Some(slots) => list(mailbox, key, &slots),
            None => Reply::bad_request(),
        },
        Batch::Delete => match parse_delete(&bytes) {
            Some(files) => delete(mailbox, key, files).await,
            None => Reply::bad_request(),
        },
    }
}

/// The slot keys of a list request: 1 to [`MAILBOX_BATCH_SLOTS`] distinct, well-formed
/// slot names.
fn parse_list(bytes: &[u8]) -> Option<Vec<SlotKey>> {
    let request: ListRequest = serde_json::from_slice(bytes).ok()?;
    if request.slots.is_empty() || request.slots.len() > MAILBOX_BATCH_SLOTS {
        return None;
    }
    let mut seen = HashSet::with_capacity(request.slots.len());
    request
        .slots
        .iter()
        .map(|slot| {
            let name = decode_hex::<32>(slot)?;
            seen.insert(name).then(|| slot_key(&name))
        })
        .collect()
}

/// The files of a delete request: 1 to [`MAILBOX_BATCH_ITEMS`] distinct, well-formed
/// slot and entry pairs.
fn parse_delete(bytes: &[u8]) -> Option<Vec<FileId>> {
    let request: DeleteRequest = serde_json::from_slice(bytes).ok()?;
    if request.items.is_empty() || request.items.len() > MAILBOX_BATCH_ITEMS {
        return None;
    }
    let mut seen = HashSet::with_capacity(request.items.len());
    request
        .items
        .iter()
        .map(|item| {
            let name = decode_hex::<32>(&item.slot)?;
            let entry = decode_hex::<TAG_LEN>(&item.entry)?;
            seen.insert((name, entry))
                .then(|| queue_file(&slot_key(&name), &entry))
        })
        .collect()
}

/// Charges the mailbox requests a batch of `count` names costs, `per_unit` to a request,
/// beyond the one admission took. Returns the refusal if the allowance can't pay.
fn charge(mailbox: &Mailbox, key: IpAddr, count: usize, per_unit: usize) -> Option<Reply> {
    let units = u32::try_from(count.div_ceil(per_unit)).unwrap_or(u32::MAX);
    let more = units.saturating_sub(1);
    if more == 0 {
        return None;
    }
    let refused = mailbox
        .requests
        .try_take_n(key, more, Instant::now())
        .err()?;
    // The next attempt pays for admission again.
    let retry_after = mailbox
        .requests
        .retry_after()
        .saturating_mul(u64::from(units));
    Some(Reply::error(refused.status(), ErrorCode::RateLimited).retry_after(retry_after))
}

/// `list`: each slot's live items, oldest first, in the order asked.
fn list(mailbox: &Mailbox, key: IpAddr, slots: &[SlotKey]) -> Reply {
    if let Some(reply) = charge(mailbox, key, slots.len(), MAILBOX_BATCH_SLOTS_PER_UNIT) {
        return reply;
    }
    let store = &mailbox.store;
    let Some(listed) = store.list_many(slots, store.now()) else {
        return Reply::refused(Refusal::Unavailable);
    };
    let slots = listed.iter().map(|headers| Listing::of(headers)).collect();
    Reply::ok(Json(ListAnswer { slots }).into_response())
}

/// `delete`: each item, as a single `DELETE` does it, with one directory sync.
async fn delete(mailbox: &Mailbox, key: IpAddr, files: Vec<FileId>) -> Reply {
    if let Some(reply) = charge(mailbox, key, files.len(), MAILBOX_BATCH_ITEMS_PER_UNIT) {
        return reply;
    }
    let store = Arc::clone(&mailbox.store);
    match blocking(move || store.delete_queue_many(&files)).await {
        Some(Some(failed)) => Reply::ok(Json(DeleteAnswer { failed }).into_response()),
        Some(None) | None => Reply::refused(Refusal::Unavailable),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn batch_paths_are_list_and_delete() {
        assert_eq!(Batch::of("list"), Some(Batch::List));
        assert_eq!(Batch::of("delete"), Some(Batch::Delete));
        for other in ["", "lists", "0a", "list/", "LIST"] {
            assert_eq!(Batch::of(other), None, "{other}");
        }
    }

    #[test]
    fn a_list_names_1_to_128_distinct_slots() {
        let slot = |n: u8| format!("{n:02x}").repeat(32);
        let body = |slots: &[String]| serde_json::json!({ "slots": slots }).to_string();
        assert_eq!(
            parse_list(body(&[slot(1), slot(2)]).as_bytes()).map(|s| s.len()),
            Some(2)
        );
        let full: Vec<String> = (0..=127).map(slot).collect();
        assert!(parse_list(body(&full).as_bytes()).is_some());
        let over: Vec<String> = (0..=128).map(|n| slot(n as u8)).collect();
        assert!(parse_list(body(&over).as_bytes()).is_none());
        for bad in [
            body(&[]),
            body(&[slot(1), slot(1)]),
            body(&[slot(0xab).to_uppercase()]),
            body(&["ab".to_owned()]),
            "{}".to_owned(),
            "not json".to_owned(),
        ] {
            assert!(parse_list(bad.as_bytes()).is_none(), "{bad}");
        }
    }

    #[test]
    fn a_delete_names_1_to_256_distinct_items() {
        let item = |slot: u8, entry: u8| {
            serde_json::json!({
                "slot": format!("{slot:02x}").repeat(32),
                "entry": format!("{entry:02x}").repeat(16),
            })
        };
        let body =
            |items: Vec<serde_json::Value>| serde_json::json!({ "items": items }).to_string();
        assert_eq!(
            parse_delete(body(vec![item(1, 1), item(1, 2), item(2, 1)]).as_bytes())
                .map(|f| f.len()),
            Some(3)
        );
        let full: Vec<_> = (0..=255).map(|n| item(1, n)).collect();
        assert!(parse_delete(body(full).as_bytes()).is_some());
        let mut over: Vec<_> = (0..=255).map(|n| item(1, n)).collect();
        over.push(item(2, 0));
        assert!(parse_delete(body(over).as_bytes()).is_none());
        assert!(parse_delete(body(vec![]).as_bytes()).is_none());
        assert!(parse_delete(body(vec![item(1, 1), item(1, 1)]).as_bytes()).is_none());
    }
}
