//! Queue fill and drain. Givers add items to receivers' slots on an open schedule;
//! receivers then drain them the way the app does: list (one batch or one request per
//! slot), fetch up to `ahead` items at once in slot order, delete (one batch per round,
//! or one request per item). An optional probe phase keeps light traffic going while
//! short-lived items expire.

use std::net::Ipv4Addr;
use std::sync::Arc;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::Duration;

use anyhow::Result;
use bytes::Bytes;
use futures_util::StreamExt;
use futures_util::stream;
use rand::{Rng, SeedableRng};
use serde_json::Map;
use tokio::sync::{Semaphore, watch};
use tokio::time::{Instant, sleep_until};

use super::{connect_range, spawn_hold, step};
use crate::Ctx;
use crate::wire::{Failure, Target, name};

#[derive(Clone, Copy, PartialEq, Eq, clap::ValueEnum)]
enum Mode {
    Batch,
    Single,
}

#[derive(clap::Args)]
pub struct Args {
    /// Receivers; as many givers.
    #[arg(long, default_value_t = 200)]
    receivers: u32,
    /// Incoming slots per receiver.
    #[arg(long, default_value_t = 4)]
    slots: u32,
    /// Items added to each slot.
    #[arg(long, default_value_t = 16)]
    items: u32,
    /// Bytes per item, at most 262,144.
    #[arg(long, default_value_t = 4096)]
    size: usize,
    /// Items added per second, all givers together.
    #[arg(long, default_value_t = 100.0)]
    put_rate: f64,
    /// Lifetime asked for each item, in seconds (60 or more); the relay's longest if unset.
    #[arg(long)]
    ttl: Option<u64>,
    /// How receivers list and delete.
    #[arg(long, value_enum, default_value_t = Mode::Batch)]
    mode: Mode,
    /// Fetches in flight per receiver.
    #[arg(long, default_value_t = 4)]
    ahead: usize,
    /// Skip the drain, e.g. to let items expire.
    #[arg(long)]
    no_drain: bool,
    /// Seconds of probe traffic after the drain.
    #[arg(long, default_value_t = 0)]
    probe_secs: u64,
    /// Probe batch lists per second.
    #[arg(long, default_value_t = 20.0)]
    probe_rate: f64,
    /// Connects per second.
    #[arg(long, default_value_t = 150.0)]
    rate: f64,
}

/// A device's address and ticket, for HTTP.
#[derive(Clone)]
struct Who {
    ip: Ipv4Addr,
    ticket: String,
}

pub async fn run(args: Args, ctx: &Arc<Ctx>) -> Result<()> {
    let n = args.receivers;
    let devices = connect_range(ctx, 0, 2 * n, args.rate).await;
    let (stop_tx, stop) = watch::channel(false);
    let mut who: Vec<Option<Who>> = vec![None; (2 * n) as usize];
    let mut holds = Vec::new();
    for (index, device) in devices {
        let Some(device) = device else { continue };
        who[index as usize] = device.ticket.clone().map(|ticket| Who {
            ip: device.ip,
            ticket,
        });
        holds.push(spawn_hold(ctx, device, stop.clone()));
    }
    let slot = |receiver: u32, j: u32| name(&[b"queue", &receiver.to_be_bytes(), &j.to_be_bytes()]);
    // Slot (r, j) is written by giver (r * slots + j) % n.
    let giver_of = |receiver: u32, j: u32| ((receiver * args.slots + j) % n) as usize;

    // Fill.
    let total = u64::from(n) * u64::from(args.slots) * u64::from(args.items);
    let in_flight = Arc::new(Semaphore::new(512));
    let added = Arc::new(AtomicU64::new(0));
    let fill_from = Instant::now();
    let mut puts = tokio::task::JoinSet::new();
    for k in 0..total {
        let intended = fill_from + Duration::from_secs_f64(k as f64 / args.put_rate);
        sleep_until(intended).await;
        let pair = k % (u64::from(n) * u64::from(args.slots));
        let (receiver, j) = (
            (pair / u64::from(args.slots)) as u32,
            (pair % u64::from(args.slots)) as u32,
        );
        let Some(giver) = who[giver_of(receiver, j)].clone() else {
            ctx.stats.fail("put", "giver not connected");
            continue;
        };
        let permit = in_flight
            .clone()
            .acquire_owned()
            .await
            .expect("open semaphore");
        let (ctx, added, slot) = (ctx.clone(), added.clone(), slot(receiver, j));
        let body = body(args.seed(ctx.common.seed, k), args.size);
        let ttl = args.ttl;
        puts.spawn(async move {
            let result = ctx
                .target
                .queue_put(giver.ip, &giver.ticket, &slot, body, ttl)
                .await;
            drop(permit);
            match result {
                Ok(_) => {
                    ctx.stats.ok("put", intended.elapsed());
                    added.fetch_add(1, Ordering::Relaxed);
                }
                Err(failure) => ctx.stats.fail("put", failure.reason),
            }
        });
    }
    while puts.join_next().await.is_some() {}
    let fill_to = Instant::now();
    let fill_secs = fill_to.duration_since(fill_from).as_secs_f64();
    let mut extra = Map::new();
    extra.insert("phase".into(), "fill".into());
    extra.insert("offered_puts_s".into(), args.put_rate.into());
    extra.insert("stored".into(), added.load(Ordering::Relaxed).into());
    extra.insert(
        "stored_per_s".into(),
        (added.load(Ordering::Relaxed) as f64 / fill_secs).into(),
    );
    step(ctx, fill_from, fill_to, extra);

    // Drain.
    if !args.no_drain {
        let drained = Arc::new(AtomicU64::new(0));
        let requests = Arc::new(AtomicU64::new(0));
        let from = Instant::now();
        let mut receivers = tokio::task::JoinSet::new();
        for r in 0..n {
            let Some(me) = who[(n + r) as usize].clone() else {
                continue;
            };
            let slots: Vec<String> = (0..args.slots).map(|j| slot(r, j)).collect();
            let (ctx, drained, requests) = (ctx.clone(), drained.clone(), requests.clone());
            let (mode, ahead) = (args.mode, args.ahead);
            receivers.spawn(async move {
                drain(&ctx, &me, &slots, mode, ahead, &drained, &requests).await;
            });
        }
        while receivers.join_next().await.is_some() {}
        let to = Instant::now();
        let secs = to.duration_since(from).as_secs_f64();
        let mut extra = Map::new();
        extra.insert("phase".into(), "drain".into());
        extra.insert("drained".into(), drained.load(Ordering::Relaxed).into());
        extra.insert(
            "drained_per_s".into(),
            (drained.load(Ordering::Relaxed) as f64 / secs).into(),
        );
        extra.insert(
            "http_requests".into(),
            requests.load(Ordering::Relaxed).into(),
        );
        extra.insert("drain_secs".into(), secs.into());
        step(ctx, from, to, extra);
    }

    // Probe: light lists while the sweep removes expired items.
    if args.probe_secs > 0 {
        let from = Instant::now();
        let end = from + Duration::from_secs(args.probe_secs);
        let mut k = 0u64;
        let mut probes = tokio::task::JoinSet::new();
        loop {
            let intended = from + Duration::from_secs_f64(k as f64 / args.probe_rate);
            if intended > end {
                break;
            }
            sleep_until(intended).await;
            let r = (k % u64::from(n)) as u32;
            k += 1;
            let Some(me) = who[(n + r) as usize].clone() else {
                continue;
            };
            let slots: Vec<String> = (0..args.slots).map(|j| slot(r, j)).collect();
            let ctx = ctx.clone();
            probes.spawn(async move {
                match ctx.target.queue_list_many(me.ip, &me.ticket, &slots).await {
                    Ok(_) => ctx.stats.ok("probe_list", intended.elapsed()),
                    Err(failure) => ctx.stats.fail("probe_list", failure.reason),
                }
            });
        }
        while probes.join_next().await.is_some() {}
        let mut extra = Map::new();
        extra.insert("phase".into(), "probe".into());
        step(ctx, from, Instant::now(), extra);
    }

    _ = stop_tx.send(true);
    for hold in holds {
        _ = hold.await;
    }
    Ok(())
}

impl Args {
    fn seed(&self, seed: u64, k: u64) -> u64 {
        seed.wrapping_mul(0x9e37_79b9_7f4a_7c15) ^ k
    }
}

/// `size` pseudo-random bytes, different for every `seed`.
pub fn body(seed: u64, size: usize) -> Bytes {
    let mut rng = rand::rngs::StdRng::seed_from_u64(seed);
    let mut bytes = vec![0u8; size];
    rng.fill(&mut bytes[..]);
    Bytes::from(bytes)
}

/// Runs `op`, waiting the relay's `Retry-After` (or 1 s) after a refusal, up to 20 times.
async fn retrying<T, F, Fut>(
    ctx: &Ctx,
    label: &'static str,
    requests: &AtomicU64,
    mut op: F,
) -> Option<T>
where
    F: FnMut() -> Fut,
    Fut: std::future::Future<Output = Result<T, Failure>>,
{
    for _ in 0..20 {
        let began = Instant::now();
        requests.fetch_add(1, Ordering::Relaxed);
        match op().await {
            Ok(value) => {
                ctx.stats.ok(label, began.elapsed());
                return Some(value);
            }
            Err(failure) => {
                let wait = failure.retry_after.unwrap_or(1).clamp(1, 60);
                ctx.stats.fail(label, failure.reason);
                tokio::time::sleep(Duration::from_secs(wait)).await;
            }
        }
    }
    None
}

async fn drain(
    ctx: &Ctx,
    me: &Who,
    slots: &[String],
    mode: Mode,
    ahead: usize,
    drained: &AtomicU64,
    requests: &AtomicU64,
) {
    let target: &Target = &ctx.target;
    // Items that keep failing stay listed: give up after this many rounds.
    for _ in 0..100 {
        let listing: Vec<Vec<String>> = match mode {
            Mode::Batch => {
                match retrying(ctx, "list_many", requests, || {
                    target.queue_list_many(me.ip, &me.ticket, slots)
                })
                .await
                {
                    Some(listing) => listing,
                    None => return,
                }
            }
            Mode::Single => {
                let mut listing = Vec::new();
                for slot in slots {
                    match retrying(ctx, "list", requests, || {
                        target.queue_list(me.ip, &me.ticket, slot)
                    })
                    .await
                    {
                        Some(entries) => listing.push(entries),
                        None => return,
                    }
                }
                listing
            }
        };
        if listing.iter().all(Vec::is_empty) {
            return;
        }
        let mut deletes: Vec<(String, String)> = Vec::new();
        for (slot, entries) in slots.iter().zip(listing) {
            let fetched: Vec<Option<String>> = stream::iter(entries)
                .map(|entry| async move {
                    retrying(ctx, "get", requests, || {
                        target.queue_get(me.ip, &me.ticket, slot, &entry)
                    })
                    .await
                    .map(|_| entry)
                })
                .buffered(ahead.max(1))
                .collect()
                .await;
            for entry in fetched.into_iter().flatten() {
                drained.fetch_add(1, Ordering::Relaxed);
                match mode {
                    Mode::Batch => deletes.push((slot.clone(), entry)),
                    Mode::Single => {
                        retrying(ctx, "delete", requests, || {
                            target.queue_delete(me.ip, &me.ticket, slot, &entry)
                        })
                        .await;
                    }
                }
            }
        }
        for chunk in deletes.chunks(256) {
            retrying(ctx, "delete_many", requests, || {
                target.queue_delete_many(me.ip, &me.ticket, chunk)
            })
            .await;
        }
    }
}
