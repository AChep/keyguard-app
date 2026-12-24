//! Samples the relay while a scenario runs: its private metrics, its container's cgroup
//! v2 memory and CPU, and its process's RSS, threads and fds. Rows go to a CSV file and
//! stay in memory for per-step averages.

use std::collections::BTreeMap;
use std::io::Write;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use anyhow::Result;
use tokio::sync::Notify;

/// The CSV columns, in order. A value the run can't read is left empty.
pub const COLUMNS: &[&str] = &[
    "t",
    "unix",
    "gen_open",
    "gen_cpu_pct",
    "gen_rss_mib",
    "ws_conns",
    "http_conns",
    "rooms",
    "joined_peers",
    "queue_items",
    "stored_mib",
    "refusals",
    "http_rate_limits",
    "ws_rate_limits",
    "send_failures",
    "write_failures",
    "evictions",
    "cg_mem_mib",
    "cg_anon_mib",
    "cg_file_mib",
    "cg_sock_mib",
    "cg_kernel_mib",
    "cg_cpu_pct",
    "cg_throttled_pct",
    "rss_mib",
    "rss_anon_mib",
    "threads",
    "fds",
];

/// One row.
pub type Row = BTreeMap<&'static str, f64>;

pub struct Sampler {
    rows: Mutex<Vec<(Instant, Row)>>,
    started: Instant,
    stop: Notify,
    done: Notify,
    enabled: bool,
}

const MIB: f64 = 1024.0 * 1024.0;

impl Sampler {
    pub fn start(
        metrics: Option<String>,
        cgroup: Option<PathBuf>,
        pid: Option<u32>,
        every: Duration,
        csv: PathBuf,
    ) -> Result<Arc<Self>> {
        let cgroup = cgroup.or_else(|| pid.and_then(cgroup_of));
        if let Some(dir) = &cgroup {
            println!("sampling cgroup {}", dir.display());
        }
        let sampler = Arc::new(Self {
            rows: Mutex::new(Vec::new()),
            started: Instant::now(),
            stop: Notify::new(),
            done: Notify::new(),
            enabled: true,
        });
        let mut file = std::fs::File::create(csv)?;
        writeln!(file, "{}", COLUMNS.join(","))?;
        let this = sampler.clone();
        tokio::spawn(async move {
            let client = crate::wire::plain_client();
            let mut cpu = CpuDelta::default();
            let mut own = CpuDelta::default();
            let mut ticks = tokio::time::interval(every);
            loop {
                tokio::select! {
                    _ = ticks.tick() => {}
                    () = this.stop.notified() => break,
                }
                let now = Instant::now();
                let mut row = Row::new();
                row.insert("t", now.duration_since(this.started).as_secs_f64());
                if let Ok(unix) = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)
                {
                    row.insert("unix", unix.as_secs_f64());
                }
                if let Some(url) = &metrics
                    && let Ok(text) = crate::wire::get_text(&client, url).await
                {
                    metric_columns(&text, &mut row);
                }
                if let Some(dir) = &cgroup {
                    cgroup_columns(dir, now, &mut cpu, &mut row);
                }
                if let Some(pid) = pid {
                    proc_columns(&format!("/proc/{pid}"), &mut row, "");
                }
                own_columns(now, &mut own, &mut row);
                let line: Vec<String> = COLUMNS
                    .iter()
                    .map(|column| {
                        row.get(column)
                            .map(|v| format!("{v:.3}"))
                            .unwrap_or_default()
                    })
                    .collect();
                _ = writeln!(file, "{}", line.join(","));
                this.rows.lock().expect("rows lock").push((now, row));
            }
            this.done.notify_one();
        });
        Ok(sampler)
    }

    pub async fn stop(&self) {
        if self.enabled {
            let done = self.done.notified();
            self.stop.notify_one();
            _ = tokio::time::timeout(Duration::from_secs(5), done).await;
        }
    }

    /// Means of every column over rows in `[from, to]`, plus `max_<column>` for memory.
    pub fn window(&self, from: Instant, to: Instant) -> BTreeMap<String, f64> {
        let rows = self.rows.lock().expect("rows lock");
        let picked: Vec<&Row> = rows
            .iter()
            .filter(|(at, _)| *at >= from && *at <= to)
            .map(|(_, row)| row)
            .collect();
        let mut out = BTreeMap::new();
        for column in COLUMNS {
            let values: Vec<f64> = picked
                .iter()
                .filter_map(|row| row.get(column).copied())
                .collect();
            if values.is_empty() {
                continue;
            }
            out.insert(
                (*column).to_owned(),
                values.iter().sum::<f64>() / values.len() as f64,
            );
            if column.ends_with("_mib") || column.ends_with("_pct") {
                let max = values.iter().copied().fold(f64::MIN, f64::max);
                out.insert(format!("max_{column}"), max);
            }
        }
        out.insert("samples".to_owned(), picked.len() as f64);
        out
    }

    /// The highest value of `column` over the run.
    pub fn peak(&self, column: &str) -> Option<f64> {
        let rows = self.rows.lock().expect("rows lock");
        rows.iter()
            .filter_map(|(_, row)| row.get(column).copied())
            .reduce(f64::max)
    }

    pub fn latest(&self) -> Option<Row> {
        self.rows
            .lock()
            .expect("rows lock")
            .last()
            .map(|(_, row)| row.clone())
    }
}

/// The cgroup v2 directory of process `pid`, with the host's cgroupfs at /sys/fs/cgroup.
fn cgroup_of(pid: u32) -> Option<PathBuf> {
    let text = std::fs::read_to_string(format!("/proc/{pid}/cgroup")).ok()?;
    let relative = text.lines().find_map(|line| line.strip_prefix("0::"))?;
    let dir = PathBuf::from(format!("/sys/fs/cgroup{relative}"));
    dir.join("memory.current").exists().then_some(dir)
}

/// Sums of the relay's metrics, by name without the prefix, plus `<name>.<kind>`.
pub fn parse_metrics(text: &str) -> BTreeMap<String, f64> {
    let mut out = BTreeMap::new();
    for line in text.lines() {
        if line.starts_with('#') || line.is_empty() {
            continue;
        }
        let Some((series, value)) = line.rsplit_once(' ') else {
            continue;
        };
        let Ok(value) = value.parse::<f64>() else {
            continue;
        };
        let (name, labels) = match series.split_once('{') {
            Some((name, labels)) => (name, labels),
            None => (series, ""),
        };
        let name = name.strip_prefix("keyguard_relay_").unwrap_or(name);
        *out.entry(name.to_owned()).or_default() += value;
        if let Some(kind) = label(labels, "kind") {
            *out.entry(format!("{name}.{kind}")).or_default() += value;
        }
    }
    out
}

fn label<'a>(labels: &'a str, key: &str) -> Option<&'a str> {
    let start = labels.find(&format!("{key}=\""))? + key.len() + 2;
    let rest = &labels[start..];
    Some(&rest[..rest.find('"')?])
}

fn metric_columns(text: &str, row: &mut Row) {
    let metrics = parse_metrics(text);
    let get = |name: &str| metrics.get(name).copied();
    let mut put = |column: &'static str, value: Option<f64>| {
        if let Some(value) = value {
            row.insert(column, value);
        }
    };
    put("ws_conns", get("websocket_connections"));
    put("http_conns", get("http_connections"));
    put("rooms", get("rooms"));
    put("joined_peers", get("joined_peers"));
    put("queue_items", get("mailbox_items.queue"));
    put("stored_mib", get("mailbox_bytes").map(|b| b / MIB));
    put("refusals", get("connection_refusals_total"));
    put("http_rate_limits", get("http_rate_limits_total"));
    put("ws_rate_limits", get("rate_limits_total"));
    put("send_failures", get("websocket_send_failures_total"));
    put("write_failures", get("mailbox_write_failures_total"));
    put("evictions", get("mailbox_evictions_total"));
}

#[derive(Default)]
struct CpuDelta {
    last: Option<(Instant, f64, f64)>,
}

impl CpuDelta {
    /// Percent of one CPU used since the last call, and throttled time likewise.
    fn update(&mut self, now: Instant, busy_us: f64, throttled_us: f64) -> Option<(f64, f64)> {
        let previous = self.last.replace((now, busy_us, throttled_us));
        let (then, busy0, throttled0) = previous?;
        let wall = now.duration_since(then).as_micros() as f64;
        (wall > 0.0).then(|| {
            (
                100.0 * (busy_us - busy0) / wall,
                100.0 * (throttled_us - throttled0) / wall,
            )
        })
    }
}

fn read_keyed(path: PathBuf) -> BTreeMap<String, f64> {
    std::fs::read_to_string(path)
        .unwrap_or_default()
        .lines()
        .filter_map(|line| {
            let mut parts = line.split_whitespace();
            Some((parts.next()?.to_owned(), parts.next()?.parse().ok()?))
        })
        .collect()
}

fn cgroup_columns(dir: &std::path::Path, now: Instant, cpu: &mut CpuDelta, row: &mut Row) {
    if let Some(current) = std::fs::read_to_string(dir.join("memory.current"))
        .ok()
        .and_then(|text| text.trim().parse::<f64>().ok())
    {
        row.insert("cg_mem_mib", current / MIB);
    }
    let memory = read_keyed(dir.join("memory.stat"));
    for (column, key) in [
        ("cg_anon_mib", "anon"),
        ("cg_file_mib", "file"),
        ("cg_sock_mib", "sock"),
        ("cg_kernel_mib", "kernel"),
    ] {
        if let Some(value) = memory.get(key) {
            row.insert(column, value / MIB);
        }
    }
    let stat = read_keyed(dir.join("cpu.stat"));
    if let Some(busy) = stat.get("usage_usec") {
        let throttled = stat.get("throttled_usec").copied().unwrap_or(0.0);
        if let Some((busy, throttled)) = cpu.update(now, *busy, throttled) {
            row.insert("cg_cpu_pct", busy);
            row.insert("cg_throttled_pct", throttled);
        }
    }
}

/// RSS, anonymous RSS, threads and fds of a process from its `/proc` directory.
fn proc_columns(dir: &str, row: &mut Row, prefix: &str) {
    let status = std::fs::read_to_string(format!("{dir}/status")).unwrap_or_default();
    for line in status.lines() {
        let mut parts = line.split_whitespace();
        let (Some(key), Some(value)) = (parts.next(), parts.next()) else {
            continue;
        };
        let Ok(value) = value.parse::<f64>() else {
            continue;
        };
        match (prefix, key) {
            ("", "VmRSS:") => _ = row.insert("rss_mib", value / 1024.0),
            ("", "RssAnon:") => _ = row.insert("rss_anon_mib", value / 1024.0),
            ("", "Threads:") => _ = row.insert("threads", value),
            ("gen", "VmRSS:") => _ = row.insert("gen_rss_mib", value / 1024.0),
            _ => {}
        }
    }
    if prefix.is_empty()
        && let Ok(entries) = std::fs::read_dir(format!("{dir}/fd"))
    {
        row.insert("fds", entries.count() as f64);
    }
}

fn own_columns(now: Instant, own: &mut CpuDelta, row: &mut Row) {
    row.insert(
        "gen_open",
        crate::stats::OPEN.load(std::sync::atomic::Ordering::Relaxed) as f64,
    );
    proc_columns("/proc/self", row, "gen");
    // utime and stime are fields 14 and 15 of /proc/self/stat, in clock ticks (100 Hz).
    let stat = std::fs::read_to_string("/proc/self/stat").unwrap_or_default();
    let after_name = stat.rsplit_once(')').map(|(_, rest)| rest).unwrap_or("");
    let fields: Vec<&str> = after_name.split_whitespace().collect();
    if let (Some(user), Some(system)) = (fields.get(11), fields.get(12))
        && let (Ok(user), Ok(system)) = (user.parse::<f64>(), system.parse::<f64>())
    {
        let busy_us = (user + system) * 10_000.0;
        if let Some((pct, _)) = own.update(now, busy_us, 0.0) {
            row.insert("gen_cpu_pct", pct);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn metrics_sum_by_name_and_kind() {
        let text = "# HELP x\nkeyguard_relay_mailbox_items{kind=\"queue\"} 3\n\
                    keyguard_relay_mailbox_items{kind=\"blob\"} 2\nkeyguard_relay_rooms 7\n";
        let metrics = parse_metrics(text);
        assert_eq!(metrics["mailbox_items"], 5.0);
        assert_eq!(metrics["mailbox_items.queue"], 3.0);
        assert_eq!(metrics["rooms"], 7.0);
    }
}
