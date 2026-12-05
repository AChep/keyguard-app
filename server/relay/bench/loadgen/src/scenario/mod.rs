//! Scenarios and the pieces they share: connecting many devices at a paced rate,
//! holding connections the way the app does, and client-like reconnect backoff.

mod abuse;
mod fanout;
mod idle;
mod mixed;
mod queue;
mod sample;
mod slow;
mod smoke;
mod storm;

use std::sync::Arc;
use std::sync::atomic::Ordering;
use std::time::Duration;

use anyhow::Result;
use clap::Subcommand;
use futures_util::StreamExt;
use rand::Rng;
use serde_json::Value;
use tokio::sync::{Semaphore, watch};
use tokio::time::{Instant, sleep_until};
use tokio_tungstenite::tungstenite::Message;

use crate::Ctx;
use crate::stats::OPEN;
use crate::wire::{Device, Failure};

#[derive(Subcommand)]
pub enum Scenario {
    /// Idle holds in steps: memory per connection and the idle ceiling.
    Idle(idle::Args),
    /// Many holds, a relay restart (by the runner), and the reconnect storm after it.
    Storm(storm::Args),
    /// Pairs forwarding frames to each other at stepped rates.
    Fanout(fanout::Args),
    /// Queue fill and drain, singles or batches, with an optional expiry probe.
    Queue(queue::Args),
    /// Receivers that stop reading while senders keep sending to them.
    Slow(slow::Args),
    /// Clients past their limits, next to well-behaved ones.
    Abuse(abuse::Args),
    /// A population of accounts that behaves like the app.
    Mixed(mixed::Args),
    /// A short functional check of every path, for CI.
    Smoke(smoke::Args),
    /// Samples only, without load.
    Sample(sample::Args),
}

impl Scenario {
    pub fn name(&self) -> &'static str {
        match self {
            Self::Idle(_) => "idle",
            Self::Storm(_) => "storm",
            Self::Fanout(_) => "fanout",
            Self::Queue(_) => "queue",
            Self::Slow(_) => "slow",
            Self::Abuse(_) => "abuse",
            Self::Mixed(_) => "mixed",
            Self::Smoke(_) => "smoke",
            Self::Sample(_) => "sample",
        }
    }
}

pub async fn run(scenario: Scenario, ctx: &Arc<Ctx>) -> Result<()> {
    match scenario {
        Scenario::Idle(args) => idle::run(args, ctx).await,
        Scenario::Storm(args) => storm::run(args, ctx).await,
        Scenario::Fanout(args) => fanout::run(args, ctx).await,
        Scenario::Queue(args) => queue::run(args, ctx).await,
        Scenario::Slow(args) => slow::run(args, ctx).await,
        Scenario::Abuse(args) => abuse::run(args, ctx).await,
        Scenario::Mixed(args) => mixed::run(args, ctx).await,
        Scenario::Smoke(args) => smoke::run(args, ctx).await,
        Scenario::Sample(args) => sample::run(args, ctx).await,
    }
}

/// The client's JSON ping period at the default 60 s idle timeout (`RelayHub.kt`).
pub const PING_EVERY: Duration = Duration::from_secs(20);

/// Connects devices `from..to` at `rate` per second on an open schedule; the latency
/// of each connect counts from its intended start. Failed devices come back as `None`.
pub async fn connect_range(ctx: &Ctx, from: u32, to: u32, rate: f64) -> Vec<(u32, Option<Device>)> {
    let in_flight = Arc::new(Semaphore::new(1024));
    let start = Instant::now();
    let mut tasks = tokio::task::JoinSet::new();
    for (n, index) in (from..to).enumerate() {
        let intended = start + Duration::from_secs_f64(n as f64 / rate);
        sleep_until(intended).await;
        let permit = in_flight
            .clone()
            .acquire_owned()
            .await
            .expect("open semaphore");
        let target = ctx.target_handle();
        let stats = ctx.stats.clone();
        let ip = ctx.ip(index);
        tasks.spawn(async move {
            let result = target.connect(ip).await;
            drop(permit);
            match result {
                Ok(device) => {
                    stats.ok("connect", intended.elapsed());
                    OPEN.fetch_add(1, Ordering::Relaxed);
                    (index, Some(device))
                }
                Err(failure) => {
                    stats.fail("connect", failure.reason);
                    (index, None)
                }
            }
        });
    }
    let mut out = Vec::with_capacity((to - from) as usize);
    while let Some(result) = tasks.join_next().await {
        if let Ok(pair) = result {
            out.push(pair);
        }
    }
    out.sort_by_key(|(index, _)| *index);
    out
}

/// Keeps `device` open like the app's hold: a JSON ping every 20 s (first one at a
/// random point of the period), control pings answered, frames passed to `on_frame`.
/// Returns when `stop` turns true, or with the reason the connection ended.
pub async fn hold(
    device: &mut Device,
    stop: &mut watch::Receiver<bool>,
    ctx: &Ctx,
    mut on_frame: impl FnMut(Message),
) -> Result<(), Failure> {
    let first = rand::rng().random_range(Duration::ZERO..PING_EVERY);
    let mut tick = tokio::time::interval_at(Instant::now() + first, PING_EVERY);
    let mut ping_sent: Option<Instant> = None;
    loop {
        if *stop.borrow() {
            return Ok(());
        }
        tokio::select! {
            changed = stop.changed() => {
                if changed.is_err() || *stop.borrow() {
                    return Ok(());
                }
            }
            _ = tick.tick() => {
                device.ping().await?;
                ping_sent = Some(Instant::now());
            }
            frame = device.ws.next() => match frame {
                None => return Err(Failure::new("closed")),
                Some(Err(error)) => return Err(Failure::new(format!("read {error}"))),
                Some(Ok(Message::Ping(_))) => {
                    use futures_util::SinkExt;
                    _ = device.ws.flush().await;
                }
                Some(Ok(Message::Close(frame))) => {
                    let code = frame.map(|f| u16::from(f.code)).unwrap_or(0);
                    return Err(Failure::new(format!("close {code}")));
                }
                Some(Ok(Message::Text(text))) if text.as_str() == r#"{"t":"pong"}"# => {
                    if let Some(sent) = ping_sent.take() {
                        ctx.stats.ok("pong", sent.elapsed());
                    }
                }
                Some(Ok(message)) => on_frame(message),
            },
        }
    }
}

/// Holds `device` in its own task until `stop`; a connection that ends early counts as
/// a `drop` with its reason.
pub fn spawn_hold(
    ctx: &Arc<Ctx>,
    mut device: Device,
    mut stop: watch::Receiver<bool>,
) -> tokio::task::JoinHandle<()> {
    let ctx = ctx.clone();
    tokio::spawn(async move {
        let result = hold(&mut device, &mut stop, &ctx, |_| {}).await;
        OPEN.fetch_sub(1, Ordering::Relaxed);
        if let Err(failure) = result {
            ctx.stats.fail("drop", failure.reason);
        }
    })
}

/// The app's socket backoff: 1, 2, 4 … 60 s, ±20% after the cap (`ReconnectBackoff.kt`).
pub fn backoff(attempt: u32) -> Duration {
    let base = 2f64.powi(attempt.min(6) as i32).min(60.0);
    Duration::from_secs_f64(base * rand::rng().random_range(0.8..1.2))
}

/// Records a step: the stats since the last step, the sampler's averages over
/// `[from, to]`, and `extra`.
pub fn step(
    ctx: &Ctx,
    from: Instant,
    to: Instant,
    mut extra: serde_json::Map<String, Value>,
) -> Value {
    let window = ctx.sampler.window(from.into_std(), to.into_std());
    extra.insert("relay".into(), serde_json::to_value(window).expect("json"));
    extra.insert(
        "ops".into(),
        serde_json::to_value(ctx.stats.take_step()).expect("json"),
    );
    extra.insert("gen_open".into(), OPEN.load(Ordering::Relaxed).into());
    let unix = |at: Instant| {
        let ago = Instant::now().saturating_duration_since(at);
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|now| (now - ago).as_secs_f64())
            .unwrap_or_default()
    };
    extra.insert("unix_from".into(), unix(from).into());
    extra.insert("unix_to".into(), unix(to).into());
    let value = Value::Object(extra);
    ctx.steps.lock().expect("steps lock").push(value.clone());
    crate::report::print_step(&value);
    value
}

/// Set once Ctrl-C (SIGINT) arrives.
pub static INTERRUPTED: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

/// Waits `duration`, or less when interrupted with Ctrl-C.
pub async fn wait(duration: Duration) {
    if INTERRUPTED.load(Ordering::Relaxed) {
        return;
    }
    tokio::select! {
        () = tokio::time::sleep(duration) => {}
        _ = tokio::signal::ctrl_c() => INTERRUPTED.store(true, Ordering::Relaxed),
    }
}
