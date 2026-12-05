//! A short check of every path the other scenarios use, against a real relay. Fails
//! on the first thing that doesn't work, so CI catches a generator that drifted from
//! the protocol before anyone trusts its numbers.

use std::sync::Arc;
use std::time::Duration;

use anyhow::{Context, Result, bail, ensure};
use futures_util::StreamExt;
use tokio::time::{Instant, timeout};
use tokio_tungstenite::tungstenite::Message;

use super::connect_range;
use super::queue::body;
use crate::Ctx;
use crate::wire::{entry_of, name, next_json, unhex};

#[derive(clap::Args)]
pub struct Args {
    /// Devices, in pairs.
    #[arg(long, default_value_t = 16)]
    devices: u32,
}

pub async fn run(args: Args, ctx: &Arc<Ctx>) -> Result<()> {
    let pairs = args.devices.max(2) / 2;
    let devices = connect_range(ctx, 0, pairs * 2, 50.0).await;
    let mut devices: Vec<_> = devices
        .into_iter()
        .map(|(index, device)| device.with_context(|| format!("device {index} didn't connect")))
        .collect::<Result<_>>()?;
    for device in &mut devices {
        device.ping().await.map_err(anyhow::Error::msg)?;
        let pong = timeout(Duration::from_secs(5), next_json(&mut device.ws)).await??;
        ensure!(pong["t"] == "pong", "expected pong, got {pong}");
        ensure!(
            device.ticket.is_some(),
            "welcome has no ticket: is storage on?"
        );
    }
    let mut it = devices.into_iter();
    let mut pair = 0u32;
    while let (Some(mut a), Some(mut b)) = (it.next(), it.next()) {
        let room = name(&[b"smoke", &pair.to_be_bytes()]);
        a.join(&room).await.map_err(anyhow::Error::msg)?;
        let peers = b.join(&room).await.map_err(anyhow::Error::msg)?;
        ensure!(peers == vec![a.peer.clone()], "joined lists {peers:?}");
        let presence = timeout(Duration::from_secs(5), next_json(&mut a.ws)).await??;
        ensure!(
            presence["t"] == "presence",
            "expected presence, got {presence}"
        );

        // Forwarded binary frame.
        let payload = format!("hello {pair}");
        a.forward(&unhex(&room)?, &unhex(&b.peer)?, payload.as_bytes())
            .await
            .map_err(anyhow::Error::msg)?;
        let frame = timeout(Duration::from_secs(5), async {
            loop {
                match b.ws.next().await {
                    Some(Ok(Message::Binary(bytes))) => return Ok(bytes),
                    Some(Ok(_)) => {}
                    other => bail!("no forwarded frame: {other:?}"),
                }
            }
        })
        .await??;
        ensure!(
            &frame[49..] == payload.as_bytes(),
            "forwarded payload differs"
        );
        ensure!(frame[33..49] == unhex::<16>(&a.peer)?, "sender id differs");

        // Queue: single requests, then batches.
        let slot = name(&[b"smoke-slot", &pair.to_be_bytes()]);
        let (a_ticket, b_ticket) = (
            a.ticket.clone().unwrap_or_default(),
            b.ticket.clone().unwrap_or_default(),
        );
        let bodies: Vec<_> = (0..3)
            .map(|i| body(u64::from(pair) * 10 + i, 1000 + i as usize))
            .collect();
        for item in &bodies {
            let began = Instant::now();
            let entry = ctx
                .target
                .queue_put(a.ip, &a_ticket, &slot, item.clone(), None)
                .await
                .map_err(anyhow::Error::msg)?;
            ctx.stats.ok("put", began.elapsed());
            ensure!(
                entry == entry_of(item),
                "entry {entry} isn't the body's hash"
            );
        }
        let listed = ctx
            .target
            .queue_list(b.ip, &b_ticket, &slot)
            .await
            .map_err(anyhow::Error::msg)?;
        let expected: Vec<String> = bodies.iter().map(|b| entry_of(b)).collect();
        ensure!(listed == expected, "list {listed:?}, expected {expected:?}");
        let many = ctx
            .target
            .queue_list_many(b.ip, &b_ticket, std::slice::from_ref(&slot))
            .await
            .map_err(anyhow::Error::msg)?;
        ensure!(many == vec![expected.clone()], "batch list {many:?}");
        let got = ctx
            .target
            .queue_get(b.ip, &b_ticket, &slot, &expected[0])
            .await
            .map_err(anyhow::Error::msg)?;
        ensure!(got == bodies[0], "fetched body differs");
        ctx.target
            .queue_delete(b.ip, &b_ticket, &slot, &expected[0])
            .await
            .map_err(anyhow::Error::msg)?;
        let rest: Vec<(String, String)> = expected[1..]
            .iter()
            .map(|e| (slot.clone(), e.clone()))
            .collect();
        let failed = ctx
            .target
            .queue_delete_many(b.ip, &b_ticket, &rest)
            .await
            .map_err(anyhow::Error::msg)?;
        ensure!(failed == 0, "{failed} deletes failed");
        let left = ctx
            .target
            .queue_list(b.ip, &b_ticket, &slot)
            .await
            .map_err(anyhow::Error::msg)?;
        ensure!(left.is_empty(), "slot not empty after deletes: {left:?}");

        // ICE with the joined ticket.
        ctx.target
            .ice(a.ip, Some(&a_ticket))
            .await
            .map_err(anyhow::Error::msg)?;
        pair += 1;
    }
    println!("smoke: {pair} pairs passed");
    Ok(())
}
