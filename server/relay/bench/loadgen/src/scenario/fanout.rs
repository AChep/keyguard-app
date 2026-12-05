//! Live-sync forwarding. Devices sit in rooms of `seats`; in pairs each sends binary
//! frames to the other, in larger rooms each broadcasts text frames to the rest. The
//! offered rate steps up; delivery latency counts from the intended send time.

use std::sync::Arc;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::Duration;

use anyhow::Result;
use base64::Engine;
use base64::engine::general_purpose::STANDARD;
use futures_util::{SinkExt, StreamExt};
use serde_json::{Map, Value, json};
use tokio::sync::watch;
use tokio::time::Instant;
use tokio_tungstenite::tungstenite::Message;

use super::{connect_range, step, wait};
use crate::Ctx;
use crate::stats::OPEN;
use crate::wire::{Device, epoch, name, unhex};

#[derive(clap::Args)]
pub struct Args {
    /// Rooms.
    #[arg(long, default_value_t = 100)]
    rooms: u32,
    /// Devices per room: 2 forwards binary frames, more broadcasts text frames.
    #[arg(long, default_value_t = 2)]
    seats: u32,
    /// Frames per second offered by all devices together, per step.
    #[arg(long, value_delimiter = ',', default_value = "500,1000,2000,4000")]
    rates: Vec<f64>,
    /// Payload bytes per frame.
    #[arg(long, default_value_t = 1024)]
    size: usize,
    /// Seconds per step.
    #[arg(long, default_value_t = 30)]
    step_secs: u64,
    /// Connects per second.
    #[arg(long, default_value_t = 150.0)]
    rate: f64,
}

struct Counters {
    sent: AtomicU64,
    received: AtomicU64,
    /// Frames each device should send per second, in thousandths.
    per_device_milli: AtomicU64,
}

pub async fn run(args: Args, ctx: &Arc<Ctx>) -> Result<()> {
    let total = args.rooms * args.seats;
    let devices = connect_range(ctx, 0, total, args.rate).await;
    let mut seated: Vec<Vec<Device>> = (0..args.rooms).map(|_| Vec::new()).collect();
    for (index, device) in devices {
        if let Some(device) = device {
            seated[(index / args.seats) as usize].push(device);
        }
    }
    let counters = Arc::new(Counters {
        sent: AtomicU64::new(0),
        received: AtomicU64::new(0),
        per_device_milli: AtomicU64::new(0),
    });
    let (stop_tx, stop) = watch::channel(false);
    let mut tasks = Vec::new();
    for (room_index, mut room) in seated.into_iter().enumerate() {
        if room.len() < 2 {
            continue;
        }
        let id = name(&[b"fanout", &(room_index as u32).to_be_bytes()]);
        let peers: Vec<String> = room.iter().map(|d| d.peer.clone()).collect();
        for device in &mut room {
            match device.join(&id).await {
                Ok(_) => ctx.stats.ok("join", Duration::ZERO),
                Err(failure) => ctx.stats.fail("join", failure.reason),
            }
        }
        let room_bytes: [u8; 32] = unhex(&id)?;
        for (seat, device) in room.into_iter().enumerate() {
            let other = peers[(seat + 1) % peers.len()].clone();
            let target: [u8; 16] = unhex(&other)?;
            let broadcast = args.seats > 2;
            tasks.push(tokio::spawn(device_loop(
                ctx.clone(),
                device,
                id.clone(),
                room_bytes,
                target,
                broadcast,
                args.size,
                counters.clone(),
                stop.clone(),
            )));
        }
    }
    let senders = tasks.len().max(1) as f64;
    for &rate in &args.rates {
        counters
            .per_device_milli
            .store((rate / senders * 1000.0) as u64, Ordering::Relaxed);
        let sent0 = counters.sent.load(Ordering::Relaxed);
        let received0 = counters.received.load(Ordering::Relaxed);
        // The first seconds of a step carry the previous rate's backlog.
        wait(Duration::from_secs(3)).await;
        ctx.stats.take_step();
        let from = Instant::now();
        wait(Duration::from_secs(args.step_secs)).await;
        let to = Instant::now();
        let secs = to.duration_since(from).as_secs_f64() + 3.0;
        let sent = counters.sent.load(Ordering::Relaxed) - sent0;
        let received = counters.received.load(Ordering::Relaxed) - received0;
        let copies = if args.seats > 2 {
            args.seats as f64 - 1.0
        } else {
            1.0
        };
        let mut extra = Map::new();
        extra.insert("offered_fps".into(), rate.into());
        extra.insert("sent_fps".into(), (sent as f64 / secs).into());
        extra.insert("delivered_fps".into(), (received as f64 / secs).into());
        extra.insert(
            "delivered_mib_s".into(),
            (received as f64 * args.size as f64 / secs / 1048576.0).into(),
        );
        extra.insert(
            "delivery_ratio".into(),
            (received as f64 / (sent as f64 * copies).max(1.0)).into(),
        );
        step(ctx, from, to, extra);
    }
    _ = stop_tx.send(true);
    for task in tasks {
        _ = task.await;
    }
    Ok(())
}

#[allow(clippy::too_many_arguments)]
async fn device_loop(
    ctx: Arc<Ctx>,
    mut device: Device,
    room: String,
    room_bytes: [u8; 32],
    target: [u8; 16],
    broadcast: bool,
    size: usize,
    counters: Arc<Counters>,
    mut stop: watch::Receiver<bool>,
) {
    let mut payload = vec![0u8; size.max(8)];
    let mut next = Instant::now();
    let mut ping = tokio::time::interval(super::PING_EVERY);
    loop {
        let milli = counters.per_device_milli.load(Ordering::Relaxed);
        let period = if milli == 0 {
            Duration::from_millis(200)
        } else {
            Duration::from_secs_f64(1000.0 / milli as f64)
        };
        tokio::select! {
            _ = stop.changed() => break,
            () = tokio::time::sleep_until(next) => {
                if milli == 0 {
                    next = Instant::now() + period;
                    continue;
                }
                let intended = next;
                next += period;
                let stamp = intended.into_std().duration_since(epoch()).as_nanos() as u64;
                payload[..8].copy_from_slice(&stamp.to_be_bytes());
                let result = if broadcast {
                    let data = STANDARD.encode(&payload);
                    device.send_json(&json!({"t": "pub", "room": room, "to": "*", "data": data})).await
                } else {
                    device.forward(&room_bytes, &target, &payload).await
                };
                match result {
                    Ok(()) => _ = counters.sent.fetch_add(1, Ordering::Relaxed),
                    Err(failure) => {
                        ctx.stats.fail("send", failure.reason);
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
                None | Some(Err(_)) => {
                    ctx.stats.fail("drop", "closed");
                    break;
                }
                Some(Ok(Message::Binary(bytes))) if bytes.len() >= 57 => {
                    delivered(&ctx, &counters, &bytes[49..57]);
                }
                Some(Ok(Message::Text(text))) => {
                    if let Ok(frame) = serde_json::from_str::<Value>(&text) {
                        match frame["t"].as_str() {
                            Some("msg") => {
                                if let Some(data) = frame["data"].as_str().and_then(|d| STANDARD.decode(d).ok())
                                    && data.len() >= 8
                                {
                                    delivered(&ctx, &counters, &data[..8]);
                                }
                            }
                            Some("err") => ctx.stats.fail("relay_err", frame["code"].as_str().unwrap_or("?").to_owned()),
                            _ => {}
                        }
                    }
                }
                Some(Ok(Message::Ping(_))) => _ = device.ws.flush().await,
                Some(Ok(Message::Close(_))) => {
                    ctx.stats.fail("drop", "close");
                    break;
                }
                Some(Ok(_)) => {}
            },
        }
    }
    OPEN.fetch_sub(1, Ordering::Relaxed);
}

fn delivered(ctx: &Ctx, counters: &Counters, stamp: &[u8]) {
    let stamp = u64::from_be_bytes(stamp.try_into().expect("8 bytes"));
    let sent = epoch() + Duration::from_nanos(stamp);
    ctx.stats.ok("deliver", sent.elapsed());
    counters.received.fetch_add(1, Ordering::Relaxed);
}
