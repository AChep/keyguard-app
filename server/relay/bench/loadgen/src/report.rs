//! The run's summary: totals per operation, step records, and the relay's peaks.

use serde_json::{Value, json};

use crate::sample::Sampler;
use crate::stats::Stats;

pub fn summary(
    scenario: &str,
    stats: &Stats,
    sampler: &Sampler,
    steps: Vec<Value>,
    error: Option<&anyhow::Error>,
) -> Value {
    json!({
        "scenario": scenario,
        "error": error.map(|e| format!("{e:#}")),
        "ops": stats.totals(),
        "steps": steps,
        "peak": {
            "cg_mem_mib": sampler.peak("cg_mem_mib"),
            "rss_mib": sampler.peak("rss_mib"),
            "cg_cpu_pct": sampler.peak("cg_cpu_pct"),
            "gen_cpu_pct": sampler.peak("gen_cpu_pct"),
            "fds": sampler.peak("fds"),
        },
        "last_sample": sampler.latest(),
    })
}

/// One line per operation: count, failures, and percentiles in ms.
fn print_ops(ops: &Value) {
    let Some(ops) = ops.as_object() else { return };
    for (name, op) in ops {
        let failed: u64 = op["failed"]
            .as_object()
            .map(|f| f.values().filter_map(Value::as_u64).sum())
            .unwrap_or(0);
        let reasons = op["failed"]
            .as_object()
            .filter(|f| !f.is_empty())
            .map(|f| format!(" {}", Value::Object(f.clone())))
            .unwrap_or_default();
        println!(
            "  {name:<14} ok {:>8} failed {failed:>6}  p50 {:>8.2}  p99 {:>8.2}  p99.9 {:>8.2}  max {:>8.2} ms{reasons}",
            op["ok"],
            num(&op["p50_ms"]),
            num(&op["p99_ms"]),
            num(&op["p999_ms"]),
            num(&op["max_ms"]),
        );
    }
}

fn num(value: &Value) -> f64 {
    value.as_f64().unwrap_or(f64::NAN)
}

pub fn print_step(step: &Value) {
    let relay = &step["relay"];
    let mut head = Vec::new();
    if let Some(object) = step.as_object() {
        for (key, value) in object {
            if !matches!(key.as_str(), "relay" | "ops" | "unix_from" | "unix_to") {
                head.push(format!("{key}={value}"));
            }
        }
    }
    println!("step {}", head.join(" "));
    println!(
        "  relay: cg_mem {:.1} MiB (max {:.1}) rss {:.1} anon {:.1} sock {:.1} cpu {:.1}% (max {:.1}) thr {:.1}% ws {} rooms {} fds {}",
        num(&relay["cg_mem_mib"]),
        num(&relay["max_cg_mem_mib"]),
        num(&relay["rss_mib"]),
        num(&relay["rss_anon_mib"]),
        num(&relay["cg_sock_mib"]),
        num(&relay["cg_cpu_pct"]),
        num(&relay["max_cg_cpu_pct"]),
        num(&relay["cg_throttled_pct"]),
        relay["ws_conns"],
        relay["rooms"],
        relay["fds"],
    );
    print_ops(&step["ops"]);
}

pub fn print(summary: &Value) {
    println!("== {} totals", summary["scenario"].as_str().unwrap_or("?"));
    print_ops(&summary["ops"]);
    println!("  peak: {}", summary["peak"]);
    if let Some(error) = summary["error"].as_str() {
        println!("  error: {error}");
    }
}
