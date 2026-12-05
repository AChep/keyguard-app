//! The wait before retrying something that failed: it doubles after each
//! failure, up to a bound, and starts over after a success.
use std::time::Duration;

pub(crate) struct Backoff {
    initial: Duration,
    max: Duration,
    current: Duration,
}

impl Backoff {
    pub(crate) const fn new(initial: Duration, max: Duration) -> Self {
        Self {
            initial,
            max,
            current: initial,
        }
    }

    /// The wait after a failure. The one after it is twice as long, up to
    /// the bound.
    pub(crate) fn next_wait(&mut self) -> Duration {
        let wait = self.current;
        self.current = (wait * 2).min(self.max);
        wait
    }

    /// Starts over, after a success.
    pub(crate) fn reset(&mut self) {
        self.current = self.initial;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_wait_doubles_up_to_the_bound_until_reset() {
        let second = Duration::from_secs(1);
        let mut backoff = Backoff::new(second, 5 * second);
        let waits: Vec<_> = (0..5).map(|_| backoff.next_wait()).collect();
        assert_eq!(waits, [1, 2, 4, 5, 5].map(Duration::from_secs));
        backoff.reset();
        assert_eq!(backoff.next_wait(), second);
    }
}
