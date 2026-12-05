//! A reconnect storm. Devices connect and hold; the runner restarts the relay once
//! `ready` appears in the results directory. Each dropped device reconnects with the
//! app's backoff, waits the app's 0–60 s, then lists its queue slots in one batch.
//! Reports how long it took until 50/95/99% were back and had listed.

use std::sync::Arc;
use std::sync::atomic::{AtomicU32, Ordering};
use std::time::Duration;

use anyhow::{Result, bail};
use rand::Rng;
use serde_json::{Map, json};
use tokio::sync::{Mutex, watch};
use tokio::time::Instant;

use super::{backoff, connect_range, hold, step, wait};
use crate::Ctx;
use crate::stats::OPEN;
use crate::wire::{Device, name};

#[derive(clap::Args)]
pub struct Args {
    /// Devices.
    #[arg(long, default_value_t = 2000)]
    devices: u32,
    /// Connects per second for the first connection.
    #[arg(long, default_value_t = 150.0)]
    rate: f64,
    /// Queue slots each device lists after it is back.
    #[arg(long, default_value_t = 15)]
    slots: usize,
    /// The longest wait for the restart and the recovery after it.
    #[arg(long, default_value_t = 600)]
    max_secs: u64,
    /// The app's random wait before the first round after a drop, in seconds.
    #[arg(long, default_value_t = 60.0)]
    round_jitter_secs: f64,
}

#[derive(Default)]
struct Times {
    dropped: Option<Instant>,
    back: Vec<Duration>,
    listed: Vec<Duration>,
}

pub async fn run(args: Args, ctx: &Arc<Ctx>) -> Result<()> {
    let devices = connect_range(ctx, 0, args.devices, args.rate).await;
    let times = Arc::new(Mutex::new(Times::default()));
    let dropped = Arc::new(AtomicU32::new(0));
    let (stop_tx, stop) = watch::channel(false);
    let mut tasks = Vec::new();
    for (index, device) in devices {
        let Some(device) = device else { continue };
        let ctx = ctx.clone();
        let times = times.clone();
        let dropped = dropped.clone();
        let mut stop = stop.clone();
        let slots: Vec<String> = (0..args.slots)
            .map(|s| name(&[b"storm", &index.to_be_bytes(), &(s as u32).to_be_bytes()]))
            .collect();
        let jitter = args.round_jitter_secs;
        tasks.push(tokio::spawn(async move {
            let mut device: Device = device;
            // Hold until the restart drops the connection.
            if hold(&mut device, &mut stop, &ctx, |_| {}).await.is_ok() {
                return;
            }
            OPEN.fetch_sub(1, Ordering::Relaxed);
            let at = Instant::now();
            dropped.fetch_add(1, Ordering::Relaxed);
            times.lock().await.dropped.get_or_insert(at);
            let mut attempt = 0;
            let mut device = loop {
                tokio::time::sleep(backoff(attempt)).await;
                attempt += 1;
                if *stop.borrow() {
                    return;
                }
                match ctx.target.connect(ctx.ip(index)).await {
                    Ok(device) => break device,
                    Err(failure) => ctx.stats.fail("reconnect", failure.reason),
                }
            };
            OPEN.fetch_add(1, Ordering::Relaxed);
            ctx.stats.ok("reconnect", at.elapsed());
            times.lock().await.back.push(at.elapsed());
            let delay = rand::rng().random_range(0.0..=jitter);
            let ticket = device.ticket.clone().unwrap_or_default();
            let ip = device.ip;
            let list = async {
                tokio::time::sleep(Duration::from_secs_f64(delay)).await;
                loop {
                    let began = Instant::now();
                    match ctx.target.queue_list_many(ip, &ticket, &slots).await {
                        Ok(_) => {
                            ctx.stats.ok("first_list", began.elapsed());
                            times.lock().await.listed.push(at.elapsed());
                            return;
                        }
                        Err(failure) => {
                            ctx.stats.fail("first_list", failure.reason.clone());
                            let wait = failure.retry_after.unwrap_or(60).max(1);
                            tokio::time::sleep(Duration::from_secs(wait)).await;
                        }
                    }
                }
            };
            let mut hold_stop = stop.clone();
            tokio::select! {
                () = list => {}
                _ = hold(&mut device, &mut hold_stop, &ctx, |_| {}) => {}
            }
            _ = hold(&mut device, &mut stop, &ctx, |_| {}).await;
            OPEN.fetch_sub(1, Ordering::Relaxed);
        }));
    }
    let held = tasks.len();
    std::fs::write(ctx.common.out.join("ready"), held.to_string())?;
    println!("ready: {held} devices hold; restart the relay now");
    let began = Instant::now();
    let deadline = began + Duration::from_secs(args.max_secs);
    loop {
        wait(Duration::from_secs(1)).await;
        let times = times.lock().await;
        let done = times.listed.len();
        if times.dropped.is_some() && done >= dropped.load(Ordering::Relaxed) as usize && done > 0 {
            break;
        }
        if Instant::now() > deadline {
            break;
        }
    }
    let to = Instant::now();
    let times = times.lock().await;
    if times.dropped.is_none() {
        bail!("the relay was never restarted");
    }
    let mut extra = Map::new();
    extra.insert("devices".into(), held.into());
    extra.insert("dropped".into(), dropped.load(Ordering::Relaxed).into());
    extra.insert("back".into(), json!(quantiles(&times.back, held)));
    extra.insert("listed".into(), json!(quantiles(&times.listed, held)));
    step(ctx, began, to, extra);
    _ = stop_tx.send(true);
    for task in tasks {
        _ = task.await;
    }
    Ok(())
}

/// Seconds until 50, 95 and 99% of `of` devices got there; `null` if they didn't.
fn quantiles(durations: &[Duration], of: usize) -> serde_json::Value {
    let mut sorted: Vec<f64> = durations.iter().map(Duration::as_secs_f64).collect();
    sorted.sort_by(f64::total_cmp);
    let at = |q: f64| {
        let k = ((of as f64) * q).ceil() as usize;
        sorted.get(k.saturating_sub(1)).copied()
    };
    json!({ "count": sorted.len(), "p50_secs": at(0.5), "p95_secs": at(0.95), "p99_secs": at(0.99), "all_secs": at(1.0) })
}
