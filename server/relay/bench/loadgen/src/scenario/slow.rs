//! Receivers that stop reading. Each stuck receiver shares a room with a sender that
//! sends it large frames as fast as the relay takes them, so the relay's frame queue for
//! the receiver fills. Control pairs measure delivery latency meanwhile. Shows how much
//! memory stuck receivers can hold and how fast the relay lets go of them.

use std::sync::Arc;
use std::sync::atomic::Ordering;
use std::time::Duration;

use anyhow::Result;
use futures_util::{SinkExt, StreamExt};
use serde_json::Map;
use tokio::sync::watch;
use tokio::time::Instant;
use tokio_tungstenite::tungstenite::Message;

use super::{connect_range, step, wait};
use crate::Ctx;
use crate::stats::OPEN;
use crate::wire::{Device, epoch, name, unhex};

#[derive(clap::Args)]
pub struct Args {
    /// Receivers that stop reading.
    #[arg(long, default_value_t = 32)]
    stuck: u32,
    /// Pairs that keep reading and measure latency.
    #[arg(long, default_value_t = 10)]
    control: u32,
    /// Payload bytes of the senders' frames.
    #[arg(long, default_value_t = 60_000)]
    size: usize,
    /// Frames per second each control device sends.
    #[arg(long, default_value_t = 10.0)]
    control_rate: f64,
    /// Seconds to run, reported in 10 s steps.
    #[arg(long, default_value_t = 60)]
    secs: u64,
}

pub async fn run(args: Args, ctx: &Arc<Ctx>) -> Result<()> {
    let pairs = args.stuck + args.control;
    let devices = connect_range(ctx, 0, pairs * 2, 150.0).await;
    let mut devices: Vec<Option<Device>> = devices.into_iter().map(|(_, d)| d).collect();
    let (stop_tx, stop) = watch::channel(false);
    let mut tasks = Vec::new();
    let mut stuck = Vec::new();
    for pair in 0..pairs {
        let (Some(mut a), Some(mut b)) = (
            devices[(2 * pair) as usize].take(),
            devices[(2 * pair + 1) as usize].take(),
        ) else {
            continue;
        };
        let room = name(&[b"slow", &pair.to_be_bytes()]);
        for device in [&mut a, &mut b] {
            if let Err(failure) = device.join(&room).await {
                ctx.stats.fail("join", failure.reason);
            }
        }
        let room_bytes: [u8; 32] = unhex(&room)?;
        let (a_peer, b_peer): ([u8; 16], [u8; 16]) = (unhex(&a.peer)?, unhex(&b.peer)?);
        if pair < args.stuck {
            // `b` never reads again; `a` floods it.
            stuck.push(b);
            tasks.push(tokio::spawn(pair_loop(
                ctx.clone(),
                a,
                room_bytes,
                b_peer,
                args.size,
                None,
                stop.clone(),
            )));
        } else {
            let rate = Some(args.control_rate);
            tasks.push(tokio::spawn(pair_loop(
                ctx.clone(),
                a,
                room_bytes,
                b_peer,
                256,
                rate,
                stop.clone(),
            )));
            tasks.push(tokio::spawn(pair_loop(
                ctx.clone(),
                b,
                room_bytes,
                a_peer,
                256,
                rate,
                stop.clone(),
            )));
        }
    }
    let began = Instant::now();
    while began.elapsed() < Duration::from_secs(args.secs) {
        let from = Instant::now();
        wait(Duration::from_secs(10)).await;
        let mut extra = Map::new();
        extra.insert("t".into(), began.elapsed().as_secs().into());
        extra.insert("stuck".into(), stuck.len().into());
        step(ctx, from, Instant::now(), extra);
    }
    _ = stop_tx.send(true);
    for task in tasks {
        _ = task.await;
    }
    OPEN.fetch_sub(stuck.len() as i64, Ordering::Relaxed);
    drop(stuck);
    Ok(())
}

/// Sends to `to` at `rate` frames/s (as fast as possible when `None`) and reads.
async fn pair_loop(
    ctx: Arc<Ctx>,
    mut device: Device,
    room: [u8; 32],
    to: [u8; 16],
    size: usize,
    rate: Option<f64>,
    mut stop: watch::Receiver<bool>,
) {
    let mut payload = vec![0u8; size.max(8)];
    let period = rate.map(|r| Duration::from_secs_f64(1.0 / r));
    let mut next = Instant::now();
    let mut ping = tokio::time::interval(super::PING_EVERY);
    loop {
        tokio::select! {
            _ = stop.changed() => break,
            () = tokio::time::sleep_until(next) => {
                let intended = next;
                next = match period {
                    Some(period) => next + period,
                    None => Instant::now(),
                };
                let stamp = intended.into_std().duration_since(epoch()).as_nanos() as u64;
                payload[..8].copy_from_slice(&stamp.to_be_bytes());
                let label = if rate.is_some() { "control_send" } else { "flood_send" };
                let began = Instant::now();
                match device.forward(&room, &to, &payload).await {
                    Ok(()) => ctx.stats.ok(label, began.elapsed()),
                    Err(failure) => {
                        ctx.stats.fail(label, failure.reason);
                        break;
                    }
                }
            }
            _ = ping.tick() => {
                if device.ping().await.is_err() {
                    break;
                }
            }
            frame = device.ws.next() => match frame {
                None | Some(Err(_)) | Some(Ok(Message::Close(_))) => {
                    ctx.stats.fail("drop", if rate.is_some() { "control" } else { "flooder" });
                    break;
                }
                Some(Ok(Message::Binary(bytes))) if bytes.len() >= 57 => {
                    let stamp = u64::from_be_bytes(bytes[49..57].try_into().expect("8 bytes"));
                    ctx.stats.ok("deliver", (epoch() + Duration::from_nanos(stamp)).elapsed());
                }
                Some(Ok(Message::Ping(_))) => _ = device.ws.flush().await,
                Some(Ok(_)) => {}
            },
        }
    }
    OPEN.fetch_sub(1, Ordering::Relaxed);
}
