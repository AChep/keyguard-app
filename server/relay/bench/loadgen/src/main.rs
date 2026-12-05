//! Load generator for the Keyguard relay. Speaks the relay's wire protocol, simulates
//! many client addresses through `X-Forwarded-For`, records latency from the intended
//! send time, and samples the relay's memory, CPU and metrics while it runs.

mod addr;
mod report;
mod sample;
mod scenario;
mod stats;
mod wire;

use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;

use anyhow::Result;
use clap::{Args, Parser};

use crate::sample::Sampler;
use crate::stats::Stats;
use crate::wire::Target;

#[derive(Parser)]
#[command(about = "Load generator for the Keyguard relay")]
struct Cli {
    #[command(flatten)]
    common: Common,
    #[command(subcommand)]
    scenario: scenario::Scenario,
}

/// Options every scenario takes.
#[derive(Args, Clone)]
pub struct Common {
    /// Relay base URL; `ws://` and `http://` are derived from it.
    #[arg(long, global = true, default_value = "http://127.0.0.1:7400")]
    pub relay: String,
    /// `RELAY_TOKEN`, if the relay has one.
    #[arg(long, global = true, env = "RELAY_TOKEN")]
    pub token: Option<String>,
    /// The relay's private metrics URL.
    #[arg(long, global = true)]
    pub metrics: Option<String>,
    /// The relay container's cgroup v2 directory, for memory and CPU.
    #[arg(long, global = true)]
    pub cgroup: Option<PathBuf>,
    /// The relay's process id as this process sees it, for RSS, threads and fds.
    #[arg(long, global = true)]
    pub pid: Option<u32>,
    /// Where results go: summary.json, samples.csv, steps.csv.
    #[arg(long, global = true, default_value = "results")]
    pub out: PathBuf,
    /// Seconds between samples.
    #[arg(long, global = true, default_value_t = 2)]
    pub sample_secs: u64,
    /// Seed for every random choice.
    #[arg(long, global = true, default_value_t = 1)]
    pub seed: u64,
    /// Devices behind one address (a household NAT).
    #[arg(long, global = true, default_value_t = 1)]
    pub per_ip: u32,
    /// Addresses in one IPv4 /24.
    #[arg(long, global = true, default_value_t = 1)]
    pub per_net: u32,
}

/// What a scenario runs with.
pub struct Ctx {
    pub common: Common,
    pub target: Arc<Target>,
    pub stats: Arc<Stats>,
    pub sampler: Arc<Sampler>,
    /// Step records, for the summary.
    pub steps: std::sync::Mutex<Vec<serde_json::Value>>,
}

impl Ctx {
    pub fn target_handle(&self) -> Arc<Target> {
        self.target.clone()
    }

    /// The synthetic address of device `index`.
    pub fn ip(&self, index: u32) -> std::net::Ipv4Addr {
        addr::of(index, self.common.per_ip, self.common.per_net)
    }
}

fn main() -> Result<()> {
    let cli = Cli::parse();
    let runtime = tokio::runtime::Builder::new_multi_thread()
        .enable_all()
        .build()?;
    runtime.block_on(run(cli))
}

async fn run(cli: Cli) -> Result<()> {
    std::fs::create_dir_all(&cli.common.out)?;
    let target = Target::new(&cli.common.relay, cli.common.token.clone())?;
    let stats = Arc::new(Stats::default());
    let sampler = Sampler::start(
        cli.common.metrics.clone(),
        cli.common.cgroup.clone(),
        cli.common.pid,
        Duration::from_secs(cli.common.sample_secs),
        cli.common.out.join("samples.csv"),
    )?;
    let ctx = Arc::new(Ctx {
        common: cli.common.clone(),
        target: Arc::new(target),
        stats: stats.clone(),
        sampler: sampler.clone(),
        steps: Default::default(),
    });
    let name = cli.scenario.name();
    let outcome = scenario::run(cli.scenario, &ctx).await;
    sampler.stop().await;
    let steps = std::mem::take(&mut *ctx.steps.lock().expect("steps lock"));
    let summary = report::summary(name, &stats, &sampler, steps, outcome.as_ref().err());
    std::fs::write(
        cli.common.out.join("summary.json"),
        serde_json::to_vec_pretty(&summary)?,
    )?;
    report::print(&summary);
    outcome
}
