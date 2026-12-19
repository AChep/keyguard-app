//! Tickets: proof that an ICE or mailbox request comes from a device that signals on
//! this relay.
//!
//! Every connection draws a random ticket and gets it in every `joined`, and in
//! `welcome` with storage. The ticket is live while the connection is in at least one
//! room and has sent a frame within [`TICKET_ACTIVE`], and a live ticket raises the TURN
//! allowance of the ICE request that carries it. Queue requests take a ticket whose
//! connection is open and active, in a room or not: a device may have no room left. For
//! them, a reply to the relay's heartbeat counts as a frame.

use std::collections::HashMap;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Duration;

use tokio::time::Instant;

use crate::lock;

/// Length of a ticket in bytes (32 hex characters on the wire).
pub(crate) const TICKET_LEN: usize = 16;

pub(crate) type Ticket = [u8; TICKET_LEN];

/// How long a ticket stays live after its connection's last frame. Keyguard pings
/// every 20 seconds. Tests shorten it.
pub(crate) const TICKET_ACTIVE: Duration = Duration::from_mins(5);

/// When a connection last sent a frame, in [`Tickets::now_ms`].
pub(crate) type Activity = Arc<AtomicU64>;

/// The tickets of the connections that are open, and of those in a room.
pub(crate) struct Tickets {
    started: Instant,
    /// How long a ticket stays live after its connection's last frame.
    active: Duration,
    joined: Mutex<HashMap<Ticket, Activity>>,
    open: Mutex<HashMap<Ticket, Activity>>,
}

/// Which connections a set of tickets holds.
#[derive(Debug, Clone, Copy)]
enum Scope {
    Joined,
    Open,
}

impl Tickets {
    pub(crate) fn new(now: Instant, active: Duration) -> Self {
        Self {
            started: now,
            active,
            joined: Mutex::new(HashMap::new()),
            open: Mutex::new(HashMap::new()),
        }
    }

    fn lock(&self, scope: Scope) -> MutexGuard<'_, HashMap<Ticket, Activity>> {
        lock(match scope {
            Scope::Joined => &self.joined,
            Scope::Open => &self.open,
        })
    }

    /// Milliseconds since the relay started.
    pub(crate) fn now_ms(&self, now: Instant) -> u64 {
        let elapsed = now.saturating_duration_since(self.started).as_millis();
        u64::try_from(elapsed).unwrap_or(u64::MAX)
    }

    /// Makes `ticket` live while `activity` stays recent, until the returned guard drops.
    pub(crate) fn activate(self: &Arc<Self>, ticket: Ticket, activity: Activity) -> LiveTicket {
        self.add(Scope::Joined, ticket, activity)
    }

    /// Makes `ticket` open while `activity` stays recent, until the returned guard drops.
    pub(crate) fn open(self: &Arc<Self>, ticket: Ticket, activity: Activity) -> LiveTicket {
        self.add(Scope::Open, ticket, activity)
    }

    fn add(self: &Arc<Self>, scope: Scope, ticket: Ticket, activity: Activity) -> LiveTicket {
        self.lock(scope).insert(ticket, activity);
        LiveTicket {
            tickets: Arc::clone(self),
            ticket,
            scope,
        }
    }

    /// Whether `ticket` belongs to a connection in a room that sent a frame recently.
    pub(crate) fn is_live(&self, ticket: &Ticket, now: Instant) -> bool {
        self.is_active(Scope::Joined, ticket, now)
    }

    /// Whether `ticket` belongs to an open connection that sent a frame recently, in a
    /// room or not.
    pub(crate) fn is_open(&self, ticket: &Ticket, now: Instant) -> bool {
        self.is_active(Scope::Open, ticket, now)
    }

    fn is_active(&self, scope: Scope, ticket: &Ticket, now: Instant) -> bool {
        let now = self.now_ms(now);
        self.lock(scope).get(ticket).is_some_and(|activity| {
            let idle = now.saturating_sub(activity.load(Ordering::Relaxed));
            Duration::from_millis(idle) <= self.active
        })
    }
}

/// An active ticket; it stops being live, or open, when this drops.
pub(crate) struct LiveTicket {
    tickets: Arc<Tickets>,
    ticket: Ticket,
    scope: Scope,
}

impl Drop for LiveTicket {
    fn drop(&mut self) {
        self.tickets.lock(self.scope).remove(&self.ticket);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tickets_live_while_joined_and_active() {
        let start = Instant::now();
        let tickets = Arc::new(Tickets::new(start, TICKET_ACTIVE));
        let ticket: Ticket = [7; TICKET_LEN];
        let activity = Activity::default();
        assert!(!tickets.is_live(&ticket, start));

        let live = tickets.activate(ticket, Arc::clone(&activity));
        assert!(tickets.is_live(&ticket, start + TICKET_ACTIVE));
        assert!(!tickets.is_live(&[8; TICKET_LEN], start));

        // Quiet for too long, then active again.
        let late = start + TICKET_ACTIVE + Duration::from_secs(1);
        assert!(!tickets.is_live(&ticket, late));
        activity.store(tickets.now_ms(late), Ordering::Relaxed);
        assert!(tickets.is_live(&ticket, late));

        drop(live);
        assert!(!tickets.is_live(&ticket, late));
    }

    #[test]
    fn open_tickets_need_no_room() {
        let start = Instant::now();
        let tickets = Arc::new(Tickets::new(start, TICKET_ACTIVE));
        let ticket: Ticket = [7; TICKET_LEN];
        let activity = Activity::default();
        let open = tickets.open(ticket, Arc::clone(&activity));
        assert!(tickets.is_open(&ticket, start + TICKET_ACTIVE));
        assert!(!tickets.is_live(&ticket, start));
        assert!(!tickets.is_open(&ticket, start + TICKET_ACTIVE + Duration::from_secs(1)));

        let joined = tickets.activate(ticket, Arc::clone(&activity));
        drop(joined);
        assert!(tickets.is_open(&ticket, start));
        drop(open);
        assert!(!tickets.is_open(&ticket, start));
    }
}
