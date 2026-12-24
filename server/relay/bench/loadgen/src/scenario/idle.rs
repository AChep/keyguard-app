//! Idle holds in steps. Each step adds connections at a paced rate, lets them settle,
//! then averages the relay's memory and CPU. A line through (connections, memory)
//! gives the cost of one connection.

use std::sync::Arc;
use std::time::Duration;

use anyhow::Result;
use serde_json::{Map, json};
use tokio::sync::watch;
use tokio::time::Instant;

use super::{connect_range, spawn_hold, step, wait};
use crate::Ctx;
use crate::wire::name;

#[derive(clap::Args)]
pub struct Args {
    /// Total connections after each step.
    #[arg(long, value_delimiter = ',', default_value = "500,1000,2000,4000")]
    steps: Vec<u32>,
    /// Connects per second; the relay admits 200/s by default (`RELAY_WS_TOTAL_PER_SEC`).
    #[arg(long, default_value_t = 150.0)]
    rate: f64,
    /// Seconds to wait after a step's last connect before measuring.
    #[arg(long, default_value_t = 15)]
    settle_secs: u64,
    /// Seconds to measure each step.
    #[arg(long, default_value_t = 45)]
    hold_secs: u64,
    /// Rooms each connection joins; pairs of connections share them.
    #[arg(long, default_value_t = 0)]
    rooms: u32,
}

pub async fn run(args: Args, ctx: &Arc<Ctx>) -> Result<()> {
    let (stop_tx, stop) = watch::channel(false);
    let mut holds = Vec::new();
    let mut points = Vec::new();
    let mut have = 0u32;
    for &target in &args.steps {
        if target <= have {
            continue;
        }
        let began = Instant::now();
        let devices = connect_range(ctx, have, target, args.rate).await;
        let connected = devices.iter().filter(|(_, d)| d.is_some()).count();
        for (index, device) in devices {
            let Some(mut device) = device else { continue };
            for room in 0..args.rooms {
                let id = name(&[b"idle", &room.to_be_bytes(), &(index / 2).to_be_bytes()]);
                match device.join(&id).await {
                    Ok(_) => ctx.stats.ok("join", Duration::ZERO),
                    Err(failure) => ctx.stats.fail("join", failure.reason),
                }
            }
            holds.push(spawn_hold(ctx, device, stop.clone()));
        }
        let ramp = began.elapsed();
        wait(Duration::from_secs(args.settle_secs)).await;
        let from = Instant::now();
        wait(Duration::from_secs(args.hold_secs)).await;
        let to = Instant::now();
        have = target;
        let mut extra = Map::new();
        extra.insert("target".into(), target.into());
        extra.insert("added".into(), connected.into());
        extra.insert("ramp_secs".into(), ramp.as_secs_f64().into());
        let record = step(ctx, from, to, extra);
        let open = record["gen_open"].as_f64().unwrap_or(0.0);
        if let (Some(cg), Some(rss)) = (
            record["relay"]["cg_mem_mib"].as_f64(),
            record["relay"]["rss_mib"].as_f64(),
        ) {
            points.push((open, cg, rss));
        }
    }
    if points.len() >= 2 {
        let cg = fit(points.iter().map(|&(n, cg, _)| (n, cg)));
        let rss = fit(points.iter().map(|&(n, _, rss)| (n, rss)));
        let line = json!({
            "fit": {
                "cgroup_kib_per_conn": cg.0 * 1024.0,
                "cgroup_base_mib": cg.1,
                "rss_kib_per_conn": rss.0 * 1024.0,
                "rss_base_mib": rss.1,
            }
        });
        println!("fit: {line}");
        ctx.steps.lock().expect("steps lock").push(line);
    }
    _ = stop_tx.send(true);
    for hold in holds {
        _ = hold.await;
    }
    Ok(())
}

/// Least-squares slope and intercept.
fn fit(points: impl Iterator<Item = (f64, f64)>) -> (f64, f64) {
    let points: Vec<(f64, f64)> = points.collect();
    let n = points.len() as f64;
    let (sx, sy) = points
        .iter()
        .fold((0.0, 0.0), |(sx, sy), (x, y)| (sx + x, sy + y));
    let (mx, my) = (sx / n, sy / n);
    let (num, den) = points.iter().fold((0.0, 0.0), |(num, den), (x, y)| {
        (num + (x - mx) * (y - my), den + (x - mx) * (x - mx))
    });
    let slope = if den == 0.0 { 0.0 } else { num / den };
    (slope, my - slope * mx)
}
