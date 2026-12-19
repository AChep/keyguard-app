//! Clients past their limits next to well-behaved ones. Attackers send one kind of
//! request at a fixed rate; control devices hold connections and list their queue
//! slots. Shows what a refusal costs the relay and whether neighbours notice.

use std::sync::Arc;
use std::time::Duration;

use anyhow::Result;
use serde_json::Map;
use tokio::sync::{Semaphore, watch};
use tokio::time::{Instant, sleep_until};

use super::{connect_range, spawn_hold, step};
use crate::Ctx;
use crate::wire::name;

#[derive(Clone, Copy, PartialEq, Eq, clap::ValueEnum)]
enum Kind {
    /// WebSocket upgrades, keeping what gets through open.
    Ws,
    /// Queue lists with a live ticket, past the address's allowance.
    Mailbox,
    /// Queue lists with a ticket the relay never gave.
    Ticket,
    /// ICE requests without a ticket.
    Ice,
}

#[derive(clap::Args)]
pub struct Args {
    #[arg(long, value_enum, default_value_t = Kind::Mailbox)]
    kind: Kind,
    /// Attacking addresses.
    #[arg(long, default_value_t = 1)]
    attackers: u32,
    /// Attack requests per second, all attackers together.
    #[arg(long, default_value_t = 500.0)]
    rate: f64,
    #[arg(long, default_value_t = 30)]
    secs: u64,
    /// Well-behaved devices.
    #[arg(long, default_value_t = 100)]
    control: u32,
    /// Batch lists per second by the control devices together.
    #[arg(long, default_value_t = 20.0)]
    control_rate: f64,
}

/// Attackers' device indices start here, so their addresses differ from the control's.
const ATTACKER_BASE: u32 = 1_000_000;

pub async fn run(args: Args, ctx: &Arc<Ctx>) -> Result<()> {
    let (stop_tx, stop) = watch::channel(false);
    let mut holds = Vec::new();
    let mut control = Vec::new();
    for (index, device) in connect_range(ctx, 0, args.control, 150.0).await {
        let Some(device) = device else { continue };
        if let Some(ticket) = device.ticket.clone() {
            control.push((index, device.ip, ticket));
        }
        holds.push(spawn_hold(ctx, device, stop.clone()));
    }
    // Attackers with a live ticket, for the mailbox kind.
    let mut tickets = Vec::new();
    if args.kind == Kind::Mailbox {
        for (_, device) in
            connect_range(ctx, ATTACKER_BASE, ATTACKER_BASE + args.attackers, 150.0).await
        {
            let Some(device) = device else { continue };
            tickets.push((device.ip, device.ticket.clone().unwrap_or_default()));
            holds.push(spawn_hold(ctx, device, stop.clone()));
        }
    }
    ctx.stats.take_step();
    let from = Instant::now();
    let end = from + Duration::from_secs(args.secs);
    let control_task = {
        let ctx = ctx.clone();
        let rate = args.control_rate;
        tokio::spawn(async move {
            let mut k = 0u64;
            let mut tasks = tokio::task::JoinSet::new();
            loop {
                let intended = from + Duration::from_secs_f64(k as f64 / rate);
                if intended > end || control.is_empty() {
                    break;
                }
                sleep_until(intended).await;
                let (index, ip, ticket) = control[(k % control.len() as u64) as usize].clone();
                k += 1;
                let slots: Vec<String> = (0..15u32)
                    .map(|j| name(&[b"abuse", &index.to_be_bytes(), &j.to_be_bytes()]))
                    .collect();
                let ctx = ctx.clone();
                tasks.spawn(async move {
                    match ctx.target.queue_list_many(ip, &ticket, &slots).await {
                        Ok(_) => ctx.stats.ok("control_list", intended.elapsed()),
                        Err(failure) => ctx.stats.fail("control_list", failure.reason),
                    }
                });
            }
            while tasks.join_next().await.is_some() {}
        })
    };
    let in_flight = Arc::new(Semaphore::new(2048));
    let mut attacks = tokio::task::JoinSet::new();
    let mut k = 0u64;
    loop {
        let intended = from + Duration::from_secs_f64(k as f64 / args.rate);
        if intended > end {
            break;
        }
        sleep_until(intended).await;
        let attacker = (k % u64::from(args.attackers.max(1))) as u32;
        k += 1;
        let Ok(permit) = in_flight.clone().try_acquire_owned() else {
            ctx.stats.fail("attack", "generator backlog");
            continue;
        };
        let ctx = ctx.clone();
        let kind = args.kind;
        let ticket = tickets.get(attacker as usize).cloned();
        let mut stop = stop.clone();
        attacks.spawn(async move {
            let ip = ctx.ip(ATTACKER_BASE + attacker);
            let slot = name(&[b"attack", &attacker.to_be_bytes()]);
            let outcome = match kind {
                Kind::Ws => match ctx.target.connect(ip).await {
                    Ok(mut device) => {
                        drop(permit);
                        crate::stats::OPEN.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                        ctx.stats.ok("attack", intended.elapsed());
                        _ = super::hold(&mut device, &mut stop, &ctx, |_| {}).await;
                        crate::stats::OPEN.fetch_sub(1, std::sync::atomic::Ordering::Relaxed);
                        return;
                    }
                    Err(failure) => Err(failure),
                },
                Kind::Mailbox => match &ticket {
                    Some((ip, ticket)) => ctx.target.queue_list(*ip, ticket, &slot).await.map(drop),
                    None => return,
                },
                Kind::Ticket => {
                    let bogus = "0123456789abcdef0123456789abcdef";
                    ctx.target.queue_list(ip, bogus, &slot).await.map(drop)
                }
                Kind::Ice => ctx.target.ice(ip, None).await.map(drop),
            };
            drop(permit);
            match outcome {
                Ok(()) => ctx.stats.ok("attack", intended.elapsed()),
                Err(failure) => ctx
                    .stats
                    .record("attack", intended.elapsed(), Err(failure.reason)),
            }
        });
    }
    _ = control_task.await;
    let to = Instant::now();
    let mut extra = Map::new();
    extra.insert("attack_rate".into(), args.rate.into());
    extra.insert("attackers".into(), args.attackers.into());
    step(ctx, from, to, extra);
    _ = stop_tx.send(true);
    while attacks.join_next().await.is_some() {}
    for hold in holds {
        _ = hold.await;
    }
    Ok(())
}
