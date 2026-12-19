//! A population that behaves like the app. Each account has `devices`; each device
//! alternates online and offline periods. Online, it holds a connection, joins one room
//! per other device of its account, lists its incoming queue slots every 15 min ±20%,
//! and on each edit either forwards a live frame to an online peer (for the share of
//! pairs that use the relay rather than a direct connection) or leaves a queue item for
//! an offline one. `--speed` compresses every period but the ping.

use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;

use anyhow::Result;
use futures_util::{SinkExt, StreamExt, stream};
use rand::Rng;
use serde_json::Map;
use tokio::sync::{Mutex, watch};
use tokio::time::Instant;
use tokio_tungstenite::tungstenite::Message;

use super::queue::body;
use super::{PING_EVERY, backoff, step, wait};
use crate::Ctx;
use crate::stats::OPEN;
use crate::wire::{Device, epoch, name, unhex};

#[derive(Clone, clap::Args)]
pub struct Args {
    /// Accounts.
    #[arg(long, default_value_t = 1000)]
    accounts: u32,
    /// Devices per account (at most 16).
    #[arg(long, default_value_t = 3)]
    devices: u32,
    /// Share of time a device is online.
    #[arg(long, default_value_t = 0.5)]
    online: f64,
    /// Mean hours of one online + offline cycle.
    #[arg(long, default_value_t = 8.0)]
    cycle_hours: f64,
    /// Edits per online device per day.
    #[arg(long, default_value_t = 4.0)]
    edits_per_day: f64,
    /// Share of online pairs whose live sync goes through the relay.
    #[arg(long, default_value_t = 0.1)]
    fallback: f64,
    /// Bytes of one live-sync frame.
    #[arg(long, default_value_t = 2048)]
    live_bytes: usize,
    /// Share of offline peers an edit leaves a queue item for.
    #[arg(long, default_value_t = 1.0)]
    leave_share: f64,
    /// Bytes of one queue item.
    #[arg(long, default_value_t = 4096)]
    item_bytes: usize,
    /// Seconds between queue rounds, before ±20%.
    #[arg(long, default_value_t = 900.0)]
    poll_secs: f64,
    /// ICE requests per online device per hour.
    #[arg(long, default_value_t = 0.5)]
    ice_per_hour: f64,
    /// How much faster than real time every period runs (pings excepted).
    #[arg(long, default_value_t = 1.0)]
    speed: f64,
    /// Seconds to run.
    #[arg(long, default_value_t = 600)]
    secs: u64,
    /// Seconds per report step.
    #[arg(long, default_value_t = 60)]
    report_secs: u64,
    /// Connects per second, all devices together.
    #[arg(long, default_value_t = 150.0)]
    rate: f64,
}

struct Peer {
    online: AtomicBool,
    id: Mutex<Option<[u8; 16]>>,
}

/// Spaces connects `1/rate` apart, all devices together.
struct Pacer {
    next: Mutex<Instant>,
    gap: Duration,
}

impl Pacer {
    async fn wait(&self) {
        let at = {
            let mut next = self.next.lock().await;
            let at = (*next).max(Instant::now());
            *next = at + self.gap;
            at
        };
        tokio::time::sleep_until(at).await;
    }
}

fn exp(rng: &mut impl Rng, mean_secs: f64) -> Duration {
    let u: f64 = rng.random_range(f64::EPSILON..1.0);
    Duration::from_secs_f64((-u.ln() * mean_secs).min(1e7))
}

pub async fn run(args: Args, ctx: &Arc<Ctx>) -> Result<()> {
    let devices = args.devices.clamp(2, 16);
    let pacer = Arc::new(Pacer {
        next: Mutex::new(Instant::now()),
        gap: Duration::from_secs_f64(1.0 / args.rate),
    });
    let (stop_tx, stop) = watch::channel(false);
    let mut tasks = Vec::new();
    for account in 0..args.accounts {
        let peers: Arc<Vec<Peer>> = Arc::new(
            (0..devices)
                .map(|_| Peer {
                    online: AtomicBool::new(false),
                    id: Mutex::new(None),
                })
                .collect(),
        );
        for me in 0..devices {
            tasks.push(tokio::spawn(device(
                ctx.clone(),
                args.clone(),
                account,
                me,
                devices,
                peers.clone(),
                pacer.clone(),
                stop.clone(),
            )));
        }
    }
    let began = Instant::now();
    while began.elapsed() < Duration::from_secs(args.secs) {
        let from = Instant::now();
        wait(Duration::from_secs(args.report_secs)).await;
        let mut extra = Map::new();
        extra.insert("t".into(), began.elapsed().as_secs().into());
        extra.insert("devices".into(), (args.accounts * devices).into());
        step(ctx, from, Instant::now(), extra);
    }
    _ = stop_tx.send(true);
    for task in tasks {
        _ = task.await;
    }
    Ok(())
}

#[allow(clippy::too_many_arguments)]
async fn device(
    ctx: Arc<Ctx>,
    args: Args,
    account: u32,
    me: u32,
    devices: u32,
    peers: Arc<Vec<Peer>>,
    pacer: Arc<Pacer>,
    mut stop: watch::Receiver<bool>,
) {
    let index = account * devices + me;
    let speed = args.speed.max(0.001);
    let cycle = args.cycle_hours * 3600.0 / speed;
    let (on_mean, off_mean) = (cycle * args.online, cycle * (1.0 - args.online));
    let mut online_now = rand::rng().random_bool(args.online.clamp(0.0, 1.0));
    if !online_now {
        // Start somewhere in an offline period.
        let pause = exp(&mut rand::rng(), off_mean);
        if sleep_or_stop(pause, &mut stop).await {
            return;
        }
        online_now = true;
    }
    let others: Vec<u32> = (0..devices).filter(|&o| o != me).collect();
    let room_of = |other: u32| {
        name(&[
            b"mix",
            &account.to_be_bytes(),
            &me.min(other).to_be_bytes(),
            &me.max(other).to_be_bytes(),
        ])
    };
    let slot_of = |from: u32, to: u32| {
        name(&[
            b"mix-slot",
            &account.to_be_bytes(),
            &from.to_be_bytes(),
            &to.to_be_bytes(),
        ])
    };
    let incoming: Vec<String> = others.iter().map(|&o| slot_of(o, me)).collect();
    while online_now && !*stop.borrow() {
        // Connect, with the app's backoff.
        let mut attempt = 0;
        let mut device = loop {
            pacer.wait().await;
            match ctx.target.connect(ctx.ip(index)).await {
                Ok(device) => break device,
                Err(failure) => {
                    ctx.stats.fail("connect", failure.reason);
                    if sleep_or_stop(backoff(attempt), &mut stop).await {
                        return;
                    }
                    attempt += 1;
                }
            }
        };
        OPEN.fetch_add(1, Ordering::Relaxed);
        ctx.stats.ok("connect", Duration::ZERO);
        for &other in &others {
            let began = Instant::now();
            match device.join(&room_of(other)).await {
                Ok(_) => ctx.stats.ok("join", began.elapsed()),
                Err(failure) => ctx.stats.fail("join", failure.reason),
            }
        }
        if let Ok(id) = unhex::<16>(&device.peer) {
            *peers[me as usize].id.lock().await = Some(id);
        }
        peers[me as usize].online.store(true, Ordering::Relaxed);
        let online_for = exp(&mut rand::rng(), on_mean);
        let ended = online(
            &ctx,
            &args,
            &mut device,
            account,
            me,
            &others,
            &incoming,
            &peers,
            online_for,
            &mut stop,
            &slot_of,
            &room_of,
        )
        .await;
        peers[me as usize].online.store(false, Ordering::Relaxed);
        *peers[me as usize].id.lock().await = None;
        OPEN.fetch_sub(1, Ordering::Relaxed);
        _ = device.ws.close(None).await;
        match ended {
            Ended::Stopped => return,
            Ended::Dropped => continue,
            Ended::WentOffline => {
                let pause = exp(&mut rand::rng(), off_mean);
                if sleep_or_stop(pause, &mut stop).await {
                    return;
                }
            }
        }
        online_now = true;
    }
}

enum Ended {
    Stopped,
    Dropped,
    WentOffline,
}

#[allow(clippy::too_many_arguments)]
async fn online(
    ctx: &Arc<Ctx>,
    args: &Args,
    device: &mut Device,
    account: u32,
    me: u32,
    others: &[u32],
    incoming: &[String],
    peers: &[Peer],
    online_for: Duration,
    stop: &mut watch::Receiver<bool>,
    slot_of: &impl Fn(u32, u32) -> String,
    room_of: &impl Fn(u32) -> String,
) -> Ended {
    let speed = args.speed.max(0.001);
    let until = Instant::now() + online_for;
    // The first round runs at once, like a cold start.
    let mut next_round = Instant::now();
    let mut next_edit = Instant::now()
        + exp(
            &mut rand::rng(),
            86_400.0 / args.edits_per_day.max(1e-9) / speed,
        );
    let mut next_ice = Instant::now()
        + exp(
            &mut rand::rng(),
            3_600.0 / args.ice_per_hour.max(1e-9) / speed,
        );
    let mut ping = tokio::time::interval_at(Instant::now() + PING_EVERY, PING_EVERY);
    let ticket = device.ticket.clone().unwrap_or_default();
    let mut live = vec![0u8; args.live_bytes.max(8)];
    // HTTP work runs beside the socket, as in the app, so pings and frames keep flowing.
    let mut round_task: Option<tokio::task::JoinHandle<()>> = None;
    let mut http = tokio::task::JoinSet::new();
    let incoming: Arc<Vec<String>> = Arc::new(incoming.to_vec());
    loop {
        while http.try_join_next().is_some() {}
        tokio::select! {
            _ = stop.changed() => return Ended::Stopped,
            () = tokio::time::sleep_until(until) => return Ended::WentOffline,
            _ = ping.tick() => {
                if device.ping().await.is_err() {
                    ctx.stats.fail("drop", "ping");
                    return Ended::Dropped;
                }
            }
            () = tokio::time::sleep_until(next_round) => {
                if round_task.as_ref().is_none_or(|t| t.is_finished()) {
                    let (ctx, ticket, incoming, ip) = (ctx.clone(), ticket.clone(), incoming.clone(), device.ip);
                    round_task = Some(tokio::spawn(async move { round(&ctx, ip, &ticket, &incoming).await }));
                } else {
                    ctx.stats.fail("list_many", "previous round still running");
                }
                let jitter = rand::rng().random_range(0.8..1.2);
                next_round = Instant::now() + Duration::from_secs_f64(args.poll_secs * jitter / speed);
            }
            () = tokio::time::sleep_until(next_ice) => {
                let (ctx, ticket, ip) = (ctx.clone(), ticket.clone(), device.ip);
                http.spawn(async move {
                    let began = Instant::now();
                    match ctx.target.ice(ip, Some(&ticket)).await {
                        Ok(_) => ctx.stats.ok("ice", began.elapsed()),
                        Err(failure) => ctx.stats.fail("ice", failure.reason),
                    }
                });
                next_ice = Instant::now() + exp(&mut rand::rng(), 3_600.0 / args.ice_per_hour.max(1e-9) / speed);
            }
            () = tokio::time::sleep_until(next_edit) => {
                next_edit = Instant::now() + exp(&mut rand::rng(), 86_400.0 / args.edits_per_day.max(1e-9) / speed);
                for &other in others {
                    let peer = &peers[other as usize];
                    if peer.online.load(Ordering::Relaxed) {
                        // Pairs on the relay are a fixed share, by pair.
                        let pair = name(&[b"fallback", &account.to_be_bytes(), &me.min(other).to_be_bytes(), &me.max(other).to_be_bytes()]);
                        let draw = u8::from_str_radix(&pair[..2], 16).unwrap_or(255) as f64 / 256.0;
                        if draw >= args.fallback {
                            continue;
                        }
                        let Some(id) = *peer.id.lock().await else { continue };
                        let Ok(room) = unhex::<32>(&room_of(other)) else { continue };
                        let stamp = Instant::now().into_std().duration_since(epoch()).as_nanos() as u64;
                        live[..8].copy_from_slice(&stamp.to_be_bytes());
                        if let Err(failure) = device.forward(&room, &id, &live).await {
                            ctx.stats.fail("live_send", failure.reason);
                        }
                    } else if rand::rng().random_bool(args.leave_share.clamp(0.0, 1.0)) {
                        let slot = slot_of(me, other);
                        let item = body(rand::rng().random(), args.item_bytes);
                        let (ctx, ticket, ip) = (ctx.clone(), ticket.clone(), device.ip);
                        http.spawn(async move {
                            let began = Instant::now();
                            match ctx.target.queue_put(ip, &ticket, &slot, item, None).await {
                                Ok(_) => ctx.stats.ok("put", began.elapsed()),
                                Err(failure) => ctx.stats.fail("put", failure.reason),
                            }
                        });
                    }
                }
            }
            frame = device.ws.next() => match frame {
                None | Some(Err(_)) | Some(Ok(Message::Close(_))) => {
                    ctx.stats.fail("drop", "closed");
                    return Ended::Dropped;
                }
                Some(Ok(Message::Binary(bytes))) if bytes.len() >= 57 => {
                    let stamp = u64::from_be_bytes(bytes[49..57].try_into().expect("8 bytes"));
                    ctx.stats.ok("live", (epoch() + Duration::from_nanos(stamp)).elapsed());
                }
                Some(Ok(Message::Ping(_))) => _ = device.ws.flush().await,
                Some(Ok(_)) => {}
            },
        }
    }
}

/// One receive round: batch list, fetch up to 4 ahead per slot, batch delete.
async fn round(ctx: &Ctx, ip: std::net::Ipv4Addr, ticket: &str, slots: &[String]) {
    let began = Instant::now();
    let listing = match ctx.target.queue_list_many(ip, ticket, slots).await {
        Ok(listing) => {
            ctx.stats.ok("list_many", began.elapsed());
            listing
        }
        Err(failure) => {
            ctx.stats.fail("list_many", failure.reason);
            return;
        }
    };
    let mut deletes = Vec::new();
    for (slot, entries) in slots.iter().zip(listing) {
        let fetched: Vec<Option<String>> = stream::iter(entries)
            .map(|entry| async move {
                let began = Instant::now();
                match ctx.target.queue_get(ip, ticket, slot, &entry).await {
                    Ok(_) => {
                        ctx.stats.ok("get", began.elapsed());
                        Some(entry)
                    }
                    Err(failure) => {
                        ctx.stats.fail("get", failure.reason);
                        None
                    }
                }
            })
            .buffered(4)
            .collect()
            .await;
        deletes.extend(
            fetched
                .into_iter()
                .flatten()
                .map(|entry| (slot.clone(), entry)),
        );
    }
    for chunk in deletes.chunks(256) {
        let began = Instant::now();
        match ctx.target.queue_delete_many(ip, ticket, chunk).await {
            Ok(_) => ctx.stats.ok("delete_many", began.elapsed()),
            Err(failure) => ctx.stats.fail("delete_many", failure.reason),
        }
    }
}

/// Sleeps `duration`; true if `stop` turned true first.
async fn sleep_or_stop(duration: Duration, stop: &mut watch::Receiver<bool>) -> bool {
    tokio::select! {
        () = tokio::time::sleep(duration) => *stop.borrow(),
        _ = stop.changed() => true,
    }
}
