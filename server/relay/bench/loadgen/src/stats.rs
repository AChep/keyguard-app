//! Latency histograms and outcome counts per operation, for the whole run and for the
//! current step.

use std::collections::BTreeMap;
use std::sync::Mutex;
use std::sync::atomic::AtomicI64;
use std::time::Duration;

use hdrhistogram::Histogram;
use serde::Serialize;

/// One operation's results.
#[derive(Clone)]
pub struct Op {
    /// Microseconds from the intended start to completion, successes only.
    pub hist: Histogram<u64>,
    pub ok: u64,
    /// Failures by reason, e.g. `429 rate_limited` or `timeout`.
    pub failed: BTreeMap<String, u64>,
}

impl Default for Op {
    fn default() -> Self {
        Self {
            // 1 µs to 10 min at 3 significant digits.
            hist: Histogram::new_with_bounds(1, 600_000_000, 3).expect("valid bounds"),
            ok: 0,
            failed: BTreeMap::new(),
        }
    }
}

/// A summary of one operation.
#[derive(Serialize, Clone)]
pub struct OpSummary {
    pub ok: u64,
    pub failed: BTreeMap<String, u64>,
    pub p50_ms: f64,
    pub p90_ms: f64,
    pub p99_ms: f64,
    pub p999_ms: f64,
    pub max_ms: f64,
}

impl Op {
    pub fn summary(&self) -> OpSummary {
        let ms = |q: f64| self.hist.value_at_quantile(q) as f64 / 1000.0;
        OpSummary {
            ok: self.ok,
            failed: self.failed.clone(),
            p50_ms: ms(0.5),
            p90_ms: ms(0.9),
            p99_ms: ms(0.99),
            p999_ms: ms(0.999),
            max_ms: self.hist.max() as f64 / 1000.0,
        }
    }
}

#[derive(Default)]
struct Maps {
    total: BTreeMap<&'static str, Op>,
    step: BTreeMap<&'static str, Op>,
}

/// WebSockets the generator holds open and welcomed right now.
pub static OPEN: AtomicI64 = AtomicI64::new(0);

/// Every operation's results.
#[derive(Default)]
pub struct Stats {
    maps: Mutex<Maps>,
}

impl Stats {
    /// Records one operation that took `latency` from its intended start.
    pub fn record(&self, op: &'static str, latency: Duration, outcome: Result<(), String>) {
        let micros = (latency.as_micros() as u64).clamp(1, 600_000_000);
        let mut maps = self.maps.lock().expect("stats lock");
        let Maps { total, step } = &mut *maps;
        for map in [total, step] {
            let entry = map.entry(op).or_default();
            match &outcome {
                Ok(()) => {
                    entry.ok += 1;
                    entry.hist.record(micros).expect("clamped");
                }
                Err(reason) => *entry.failed.entry(reason.clone()).or_default() += 1,
            }
        }
    }

    pub fn ok(&self, op: &'static str, latency: Duration) {
        self.record(op, latency, Ok(()));
    }

    pub fn fail(&self, op: &'static str, reason: impl Into<String>) {
        self.record(op, Duration::ZERO, Err(reason.into()));
    }

    /// The results of the step so far, and starts a new step.
    pub fn take_step(&self) -> BTreeMap<String, OpSummary> {
        let mut maps = self.maps.lock().expect("stats lock");
        std::mem::take(&mut maps.step)
            .into_iter()
            .map(|(op, results)| (op.to_owned(), results.summary()))
            .collect()
    }

    pub fn totals(&self) -> BTreeMap<String, OpSummary> {
        let maps = self.maps.lock().expect("stats lock");
        maps.total
            .iter()
            .map(|(op, results)| ((*op).to_owned(), results.summary()))
            .collect()
    }
}
