//! Samples only, without load: for the relay host while the load comes from another
//! machine, or for a process next to the relay, such as its reverse proxy.

use std::sync::Arc;
use std::time::Duration;

use anyhow::Result;
use serde_json::Map;
use tokio::time::Instant;

use super::{step, wait};
use crate::Ctx;

#[derive(clap::Args)]
pub struct Args {
    /// Seconds to sample.
    #[arg(long, default_value_t = 600)]
    secs: u64,
    /// Seconds per report step.
    #[arg(long, default_value_t = 60)]
    report_secs: u64,
}

pub async fn run(args: Args, ctx: &Arc<Ctx>) -> Result<()> {
    let began = Instant::now();
    while began.elapsed() < Duration::from_secs(args.secs) {
        let from = Instant::now();
        wait(Duration::from_secs(args.report_secs)).await;
        let mut extra = Map::new();
        extra.insert("t".into(), began.elapsed().as_secs().into());
        step(ctx, from, Instant::now(), extra);
        if super::INTERRUPTED.load(std::sync::atomic::Ordering::Relaxed) {
            break;
        }
    }
    Ok(())
}
