//! Relay storage on disk: one file per mailbox item, an index in memory, expiry and
//! trimming under disk pressure.
//!
//! An item is `items/<hex sha256(item id)>`: a [`Header`], then the opaque body. The disk
//! holds no item ids, which are capabilities, and no client addresses. Quota attribution
//! lives in memory only, so items restored after a restart count toward the totals but
//! toward no client key.
//!
//! A queue item is `queue/<hex sha256(slot key | entry)>`, where the slot key is a hash of
//! the slot's name ([`slot_key`]) and the entry a hash of the body. Its header goes on
//! with the slot key and the item's place in the slot ([`QueuePlace`]), so a restart
//! finds every slot's list again. Queue items have a directory of their own: a relay of
//! the version before reads `items/` and deletes every file it doesn't know. Trimming
//! never deletes a live queue item, and a broken disk never deletes one.
//!
//! Locks: `files` is held while an item file is renamed or deleted, while items leave
//! the index and while the limits change, so a commit sees the item it replaces stay or
//! go. It also serializes temp creation and deletion with recovery and the cleanup
//! queue. It comes before `index`. Async code takes `index` only, and never across I/O.
//! Eviction takes items out of the index first, then deletes their files one lock at a
//! time. A queue reservation does so too for the expired items of its slot, without
//! `files`: a queue commit looks only for a live item of its name.

use std::collections::{BTreeMap, BTreeSet, HashMap, VecDeque};
use std::fs::{self, File, OpenOptions};
use std::io::{self, Read, Write};
use std::net::{IpAddr, Ipv4Addr};
use std::ops::{Add, AddAssign, SubAssign};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, MutexGuard};

use sha2::{Digest, Sha256};

use crate::config::MailboxConfig;
use crate::limits::{KEYS_PER_NETWORK, network_of};
use crate::metrics::Counter;
use crate::protocol::{decode_hex, encode_hex};
use crate::{
    MAILBOX_MAX_BLOB_BYTES, MAILBOX_MAX_QUEUE_BYTES, MAILBOX_MAX_STATE_BYTES,
    MAILBOX_QUEUE_SLOT_BYTES, MAILBOX_QUEUE_SLOT_ITEMS, lock, unix_now,
};

/// Length of an item tag in bytes (32 hex characters on the wire).
pub(crate) const TAG_LEN: usize = 16;
pub(crate) type Tag = [u8; TAG_LEN];
/// SHA-256 of an item id: the file name of the item.
pub(crate) type FileId = [u8; 32];

const MAGIC: &[u8; 4] = b"KGMB";
const VERSION: u8 = 1;
/// Magic, version, kind, tag, creation time, expiry time and body length.
pub(crate) const HEADER_LEN: usize = 4 + 1 + 1 + TAG_LEN + 8 + 8 + 8;
/// The header of a queue item goes on with its slot key and its place in the slot.
pub(crate) const QUEUE_HEADER_LEN: usize = HEADER_LEN + 32 + 8;

/// What the relay keeps of a queue slot's name: a hash, so the disk never shows it.
pub(crate) type SlotKey = [u8; 32];

/// The slot key of the slot named `name`.
pub(crate) fn slot_key(name: &[u8; 32]) -> SlotKey {
    Sha256::new()
        .chain_update(b"keyguard-relay queue slot\0")
        .chain_update(name)
        .finalize()
        .into()
}

/// The file of the queue item `entry` in the slot `slot`. Its preimage is longer than an
/// item id, so it never names a state or blob item.
pub(crate) fn queue_file(slot: &SlotKey, entry: &Tag) -> FileId {
    Sha256::new()
        .chain_update(slot)
        .chain_update(entry)
        .finalize()
        .into()
}

/// Where a queue item belongs: its slot, and its order there, oldest first. The order
/// grows across restarts.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) struct QueuePlace {
    pub(crate) slot: SlotKey,
    pub(crate) order: u64,
}

/// Trimming goes this far below the limit, so the next write doesn't trim again.
const TRIM_TO_PERCENT: u64 = 90;

/// What an item holds. It sets the size cap and the eviction order: blobs go first, and
/// live queue items never.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Kind {
    State = 0,
    Blob = 1,
    Queue = 2,
}

impl Kind {
    pub(crate) const ALL: [Self; 3] = [Self::State, Self::Blob, Self::Queue];

    /// The kinds a path names whole: `state` and `blob`. The queue has its own paths.
    pub(crate) fn parse(text: &str) -> Option<Self> {
        match text {
            "state" => Some(Self::State),
            "blob" => Some(Self::Blob),
            _ => None,
        }
    }

    pub(crate) fn as_str(self) -> &'static str {
        match self {
            Self::State => "state",
            Self::Blob => "blob",
            Self::Queue => "queue",
        }
    }

    /// The largest body of an item of this kind.
    pub(crate) fn max_bytes(self) -> u64 {
        match self {
            Self::State => MAILBOX_MAX_STATE_BYTES,
            Self::Blob => MAILBOX_MAX_BLOB_BYTES,
            Self::Queue => MAILBOX_MAX_QUEUE_BYTES,
        }
    }

    fn from_byte(byte: u8) -> Option<Self> {
        Self::ALL.into_iter().find(|kind| *kind as u8 == byte)
    }
}

/// What the relay knows of an item, stored in front of its body.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) struct Header {
    pub(crate) kind: Kind,
    pub(crate) tag: Tag,
    /// Unix seconds.
    pub(crate) created_at: u64,
    /// Unix seconds.
    pub(crate) expires_at: u64,
    /// Length of the body in bytes.
    pub(crate) len: u64,
}

impl Header {
    pub(crate) fn encode(&self) -> [u8; HEADER_LEN] {
        let mut out = [0; HEADER_LEN];
        let mut at = 0;
        let mut put = |bytes: &[u8]| {
            out[at..at + bytes.len()].copy_from_slice(bytes);
            at += bytes.len();
        };
        put(MAGIC);
        put(&[VERSION, self.kind as u8]);
        put(&self.tag);
        put(&self.created_at.to_be_bytes());
        put(&self.expires_at.to_be_bytes());
        put(&self.len.to_be_bytes());
        out
    }

    /// The header of a queue item: [`Self::encode`], the slot key and the order.
    pub(crate) fn encode_queue(&self, place: &QueuePlace) -> [u8; QUEUE_HEADER_LEN] {
        let mut out = [0; QUEUE_HEADER_LEN];
        let (header, rest) = out.split_at_mut(HEADER_LEN);
        header.copy_from_slice(&self.encode());
        let (slot, order) = rest.split_at_mut(32);
        slot.copy_from_slice(&place.slot);
        order.copy_from_slice(&place.order.to_be_bytes());
        out
    }

    /// The header of a state or blob item. A queue item's header is longer, see
    /// [`Self::decode_queue`].
    pub(crate) fn decode(bytes: &[u8; HEADER_LEN]) -> Option<Self> {
        Self::decode_any(bytes).filter(|header| header.kind != Kind::Queue)
    }

    pub(crate) fn decode_queue(bytes: &[u8; QUEUE_HEADER_LEN]) -> Option<(Self, QueuePlace)> {
        let (header, rest) = bytes.split_first_chunk::<HEADER_LEN>()?;
        let (slot, rest) = rest.split_first_chunk::<32>()?;
        let (order, _) = rest.split_first_chunk::<8>()?;
        let header = Self::decode_any(header).filter(|header| header.kind == Kind::Queue)?;
        let place = QueuePlace {
            slot: *slot,
            order: u64::from_be_bytes(*order),
        };
        Some((header, place))
    }

    fn decode_any(bytes: &[u8; HEADER_LEN]) -> Option<Self> {
        let (magic, rest) = bytes.split_first_chunk::<4>()?;
        let ([version, kind], rest) = rest.split_first_chunk::<2>()?;
        let (tag, rest) = rest.split_first_chunk::<TAG_LEN>()?;
        let (created_at, rest) = rest.split_first_chunk::<8>()?;
        let (expires_at, rest) = rest.split_first_chunk::<8>()?;
        let (len, _) = rest.split_first_chunk::<8>()?;
        if magic != MAGIC || *version != VERSION {
            return None;
        }
        Some(Self {
            kind: Kind::from_byte(*kind)?,
            tag: *tag,
            created_at: u64::from_be_bytes(*created_at),
            expires_at: u64::from_be_bytes(*expires_at),
            len: u64::from_be_bytes(*len),
        })
    }

    pub(crate) fn is_expired(&self, now: u64) -> bool {
        now >= self.expires_at
    }
}

/// Why the relay deleted an item before a client did. Fixed values label metrics.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Eviction {
    Expired = 0,
    /// Over the byte limit, which shrinks with free disk space.
    Pressure = 1,
    /// Over the item limit.
    Items = 2,
}

impl Eviction {
    pub(crate) const LABELS: [&str; 3] = ["expired", "pressure", "items"];
}

/// The effective byte limit: `max` while the disk has room, less once storing up to it
/// would leave under `min_free` bytes free. `used` are the bytes stored now.
pub(crate) fn effective_limit(max: u64, min_free: u64, used: u64, free: u64) -> u64 {
    max.min(used.saturating_add(free).saturating_sub(min_free))
}

/// Inodes always left free on the volume, for uploads in flight and the storage probe.
const MIN_FREE_INODES: u64 = 1024;

/// Free space on the volume of the data directory.
#[derive(Clone, Copy)]
struct Free {
    bytes: u64,
    /// `None` on a volume that doesn't count inodes.
    inodes: Option<u64>,
}

/// `quota` scaled down by `limit / max`.
pub(crate) fn scaled(quota: u64, limit: u64, max: u64) -> u64 {
    if limit >= max {
        return quota;
    }
    let scaled = u128::from(quota) * u128::from(limit) / u128::from(max.max(1));
    u64::try_from(scaled).unwrap_or(u64::MAX)
}

/// The bits of an IPv4 address that name its network for queue quotas: its /24.
const IPV4_NETWORK_MASK: u32 = 0xffff_ff00;

/// The network whose keys share [`KEYS_PER_NETWORK`] times the storage quotas of one key:
/// the IPv6 /48 of [`network_of`], and for a `queue` item also the /24 of an IPv4 key.
/// Queue items are never trimmed, so the addresses of one IPv4 block count together for
/// them; state and blob items, and rate limits, count each IPv4 address alone.
pub(crate) fn quota_network_of(key: IpAddr, queue: bool) -> Option<IpAddr> {
    match key {
        IpAddr::V4(v4) if queue => Some(IpAddr::V4(Ipv4Addr::from(
            u32::from(v4) & IPV4_NETWORK_MASK,
        ))),
        IpAddr::V4(_) => None,
        IpAddr::V6(_) => network_of(key),
    }
}

/// Whether `used` is over `permille` thousandths of a share of `bytes` or of `items`.
fn exceeds(used: Usage, bytes: u64, items: usize, permille: u64) -> bool {
    let over = |used: u128, max: u128| used * 1000 > max * u128::from(permille);
    over(u128::from(used.bytes), u128::from(bytes)) || over(used.items as u128, items as u128)
}

/// From this fill of the queue's share, in thousandths, new queue items live shorter: down
/// to `RELAY_MAILBOX_QUEUE_MIN_TTL_SECONDS` at a full share.
const QUEUE_SHORTER_FROM_PERMILLE: u64 = 500;

/// Past this fill of the queue's share, in thousandths, a network may add queue items only
/// within its fair part of the share.
const QUEUE_FAIR_FROM_PERMILLE: u64 = 800;

/// How full `used` makes a share of `bytes` and `items`, in thousandths: the fuller of
/// the two, at most 1000. A share of nothing is full.
fn permille(used: Usage, bytes: u64, items: usize) -> u64 {
    let of = |used: u128, max: u128| {
        (used * 1000)
            .checked_div(max)
            .map_or(1000, |fill| u64::try_from(fill.min(1000)).unwrap_or(1000))
    };
    of(u128::from(used.bytes), u128::from(bytes)).max(of(used.items as u128, items as u128))
}

/// Bytes and items, stored or held.
#[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
pub(crate) struct Usage {
    pub(crate) bytes: u64,
    pub(crate) items: usize,
}

impl Usage {
    fn fits(self, grow: Self, max_bytes: u64, max_items: usize) -> bool {
        self.bytes.saturating_add(grow.bytes) <= max_bytes
            && self.items.saturating_add(grow.items) <= max_items
    }

    fn saturating_sub(self, other: Self) -> Self {
        Self {
            bytes: self.bytes.saturating_sub(other.bytes),
            items: self.items.saturating_sub(other.items),
        }
    }
}

impl AddAssign for Usage {
    fn add_assign(&mut self, other: Self) {
        self.bytes += other.bytes;
        self.items += other.items;
    }
}

impl SubAssign for Usage {
    fn sub_assign(&mut self, other: Self) {
        self.bytes -= other.bytes;
        self.items -= other.items;
    }
}

impl Add for Usage {
    type Output = Self;

    fn add(mut self, other: Self) -> Self {
        self += other;
        self
    }
}

/// Use per client key or network. A key that uses nothing is removed.
#[derive(Debug, Default)]
struct UsageMap(HashMap<IpAddr, Usage>);

impl UsageMap {
    fn get(&self, key: IpAddr) -> Usage {
        self.0.get(&key).copied().unwrap_or_default()
    }

    fn add(&mut self, key: IpAddr, usage: Usage) {
        *self.0.entry(key).or_default() += usage;
    }

    fn sub(&mut self, key: IpAddr, usage: Usage) {
        if let Some(entry) = self.0.get_mut(&key) {
            *entry = entry.saturating_sub(usage);
            if *entry == Usage::default() {
                self.0.remove(&key);
            }
        }
    }
}

struct Entry {
    header: Header,
    /// The client key that stored it; `None` for an item restored at startup.
    owner: Option<IpAddr>,
    /// Commit order, which breaks ties between items created in the same second.
    seq: u64,
    /// The slot of a queue item.
    place: Option<QueuePlace>,
}

/// The exact commit a cleanup job may remove within one store generation.
#[derive(Clone, Copy)]
struct Removal {
    file: FileId,
    seq: u64,
}

impl Entry {
    fn usage(&self) -> Usage {
        Usage {
            bytes: self.header.len,
            items: 1,
        }
    }
}

/// The items of a queue slot, by order, and the uploads to it in flight.
#[derive(Default)]
struct Slot {
    items: BTreeSet<(u64, FileId)>,
    pending: Usage,
}

struct Index {
    available: bool,
    /// Changes whenever the index is dropped, invalidating old reservations and
    /// pending file deletions.
    generation: u64,
    entries: HashMap<FileId, Entry>,
    /// Hidden from readers and slots, but charged until deleted or replaced.
    /// While unavailable we keep only the records, without charges or owners.
    /// Recovery charges any files still awaiting deletion.
    retired: BTreeMap<FileId, Entry>,
    next_seq: u64,
    /// Stored state and blob bytes and items, per [`Kind`].
    per_kind: [Usage; 2],
    /// Stored queue bytes and items, which hold at most a share of the limits.
    queue: Usage,
    /// How much uploads in flight may add to the totals.
    pending: Usage,
    /// How much queue uploads in flight may add to `queue`, within `pending`.
    queue_pending: Usage,
    slots: HashMap<SlotKey, Slot>,
    /// The order of the next queue item.
    next_order: u64,
    /// Bytes reserved for uploads until their files are committed or deleted.
    staging: u64,
    /// Failed temp deletions, oldest first. Their bytes are still in `staging`.
    temp_cleanup: VecDeque<(PathBuf, u64)>,
    /// Stored and pending use per client key and per network ([`quota_network_of`]).
    keys: UsageMap,
    networks: UsageMap,
    /// Stored and pending queue use per network, for the fair part of a nearly full share.
    queue_networks: UsageMap,
    limit_bytes: u64,
    limit_items: usize,
}

impl Index {
    fn new(limit_bytes: u64, limit_items: usize) -> Self {
        Self {
            available: false,
            generation: 0,
            entries: HashMap::new(),
            retired: BTreeMap::new(),
            next_seq: 0,
            per_kind: [Usage::default(); 2],
            queue: Usage::default(),
            pending: Usage::default(),
            queue_pending: Usage::default(),
            slots: HashMap::new(),
            next_order: 0,
            staging: 0,
            temp_cleanup: VecDeque::new(),
            keys: UsageMap::default(),
            networks: UsageMap::default(),
            queue_networks: UsageMap::default(),
            limit_bytes,
            limit_items,
        }
    }

    fn used(&self) -> Usage {
        self.per_kind.into_iter().fold(Usage::default(), Add::add) + self.queue
    }

    fn account(&mut self, entry: &Entry, add: bool) {
        let usage = entry.usage();
        let stored = match entry.header.kind {
            Kind::Queue => &mut self.queue,
            kind => &mut self.per_kind[kind as usize],
        };
        if add {
            *stored += usage;
        } else {
            *stored -= usage;
        }
        if let Some(owner) = entry.owner {
            let queue = entry.header.kind == Kind::Queue;
            let network = quota_network_of(owner, queue);
            let queue_network = network.filter(|_| queue);
            let maps = [Some(owner), network, queue_network];
            let all = [&mut self.keys, &mut self.networks, &mut self.queue_networks];
            for (map, key) in all.into_iter().zip(maps) {
                match key {
                    Some(key) if add => map.add(key, usage),
                    Some(key) => map.sub(key, usage),
                    None => {}
                }
            }
        }
    }

    fn insert(&mut self, file: FileId, header: Header, owner: Option<IpAddr>) {
        self.insert_entry(file, header, owner, None);
    }

    fn insert_entry(
        &mut self,
        file: FileId,
        header: Header,
        owner: Option<IpAddr>,
        place: Option<QueuePlace>,
    ) {
        let entry = self.charge(file, header, owner, place);
        if let Some(place) = place {
            let slot = self.slots.entry(place.slot).or_default();
            slot.items.insert((place.order, file));
            self.next_order = self.next_order.max(place.order.saturating_add(1));
        }
        self.entries.insert(file, entry);
    }

    /// Accounts for a file without publishing it to readers or queue slots.
    fn charge(
        &mut self,
        file: FileId,
        header: Header,
        owner: Option<IpAddr>,
        place: Option<QueuePlace>,
    ) -> Entry {
        self.remove(&file);
        let entry = Entry {
            header,
            owner,
            seq: self.next_seq,
            place,
        };
        self.next_seq += 1;
        self.account(&entry, true);
        entry
    }

    /// A replacement can reuse the charge even if the old file awaits deletion.
    fn stored(&self, file: &FileId) -> Option<&Entry> {
        self.entries.get(file).or_else(|| self.retired.get(file))
    }

    fn detach(&mut self, file: &FileId) -> Option<Entry> {
        let entry = self.entries.remove(file)?;
        if let Some(place) = entry.place {
            self.change_slot(&place.slot, |slot| {
                slot.items.remove(&(place.order, *file));
            });
        }
        Some(entry)
    }

    /// Releases the charge once the file is gone or a replacement is in place.
    fn remove(&mut self, file: &FileId) {
        if let Some(entry) = self.detach(file).or_else(|| self.retired.remove(file)) {
            self.account(&entry, false);
        }
    }

    fn retire(&mut self, file: FileId) -> Removal {
        let entry = self.detach(&file).expect("retiring an indexed item");
        let seq = entry.seq;
        self.retired.insert(file, entry);
        Removal { file, seq }
    }

    /// Changes the slot `key`, which is forgotten once it holds nothing.
    fn change_slot(&mut self, key: &SlotKey, change: impl FnOnce(&mut Slot)) {
        if let Some(slot) = self.slots.get_mut(key) {
            change(slot);
            if slot.items.is_empty() && slot.pending == Usage::default() {
                self.slots.remove(key);
            }
        }
    }

    /// The live items of the slot `key`, oldest first.
    fn slot_items(&self, key: &SlotKey, now: u64) -> impl Iterator<Item = &Entry> {
        self.slots
            .get(key)
            .into_iter()
            .flat_map(|slot| &slot.items)
            .filter_map(|(_, file)| self.entries.get(file))
            .filter(move |entry| !entry.header.is_expired(now))
    }

    /// Retires expired items in the slot `key` and returns their pending removals.
    fn retire_expired(&mut self, key: &SlotKey, now: u64) -> Vec<Removal> {
        let expired: Vec<FileId> = self
            .slots
            .get(key)
            .into_iter()
            .flat_map(|slot| &slot.items)
            .map(|(_, file)| *file)
            .filter(|file| {
                self.entries
                    .get(file)
                    .is_some_and(|entry| entry.header.is_expired(now))
            })
            .collect();
        expired.into_iter().map(|file| self.retire(file)).collect()
    }

    /// An empty generation that invalidates old reservations and removals.
    fn cleared(&self) -> Self {
        Self {
            generation: self.generation + 1,
            ..Self::new(self.limit_bytes, self.limit_items)
        }
    }

    /// Removes items until the index is within [`TRIM_TO_PERCENT`] of each limit it is
    /// over: expired items first, then blobs, then state, oldest first. Live queue items
    /// stay. Files already awaiting deletion count toward admission, but must
    /// not cause another round of evictions on each probe.
    fn trim(&mut self, now: u64) -> Vec<(Removal, Eviction)> {
        let mut used = self.used();
        for entry in self.retired.values() {
            used -= entry.usage();
        }
        let over_bytes = used.bytes > self.limit_bytes;
        let over_items = used.items > self.limit_items;
        if !over_bytes && !over_items {
            return Vec::new();
        }
        let target_bytes = if over_bytes {
            scaled(self.limit_bytes, TRIM_TO_PERCENT, 100)
        } else {
            u64::MAX
        };
        let target_items = if over_items {
            self.limit_items * TRIM_TO_PERCENT as usize / 100
        } else {
            usize::MAX
        };
        let mut order: Vec<_> = self
            .entries
            .iter()
            .filter(|(_, entry)| entry.header.kind != Kind::Queue || entry.header.is_expired(now))
            .map(|(file, entry)| {
                let header = &entry.header;
                // Only expired queue items are here.
                let kind_order = match header.kind {
                    Kind::Blob | Kind::Queue => 0,
                    Kind::State => 1,
                };
                (
                    !header.is_expired(now),
                    kind_order,
                    header.created_at,
                    entry.seq,
                    *file,
                )
            })
            .collect();
        order.sort_unstable();
        let mut removed = Vec::new();
        for (live, _, _, _, file) in order {
            let bytes_over = used.bytes > target_bytes;
            if live && !bytes_over && used.items <= target_items {
                break;
            }
            let reason = match (live, bytes_over) {
                (false, _) => Eviction::Expired,
                (true, true) => Eviction::Pressure,
                (true, false) => Eviction::Items,
            };
            used -= self.entries[&file].usage();
            removed.push((self.retire(file), reason));
        }
        removed
    }
}

/// Why a write can't start.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Refusal {
    /// A limit or quota has no room for it.
    Full,
    /// Its queue slot has no room for it.
    SlotFull,
    Unavailable,
}

/// Pending quotas for an upload. Its disk charge can outlive the request.
pub(crate) struct Reservation {
    store: Arc<Store>,
    generation: u64,
    file: FileId,
    /// The commit order of the item it replaces, which sized it.
    replaces: Option<u64>,
    /// The place of a queue item, which holds room in its slot and in the share of the
    /// kind. Its file is known once the body is in.
    queue: Option<QueuePlace>,
    key: IpAddr,
    /// How much the upload may add to the totals, to the key and to its network.
    total: Usage,
    own: Usage,
    network: Usage,
    /// Moves to the blocking creator. The pending quotas stay here.
    staging: Option<Staging>,
    settled: bool,
}

impl Reservation {
    /// Transfer the staging charge to the job creating the temporary file.
    pub(crate) fn take_staging(&mut self) -> Staging {
        self.staging.take().expect("an upload starts once")
    }

    pub(crate) fn generation(&self) -> u64 {
        self.generation
    }

    /// The place of a queue item.
    pub(crate) fn queue_place(&self) -> Option<QueuePlace> {
        self.queue
    }

    /// What it adds to the totals, to its key and to its network.
    fn growth(&self) -> Growth {
        Growth {
            total: self.total,
            own: self.own,
            network: self.network,
        }
    }

    /// Gives the room back to `index`, once.
    fn settle(&mut self, index: &mut Index) {
        if std::mem::replace(&mut self.settled, true) || index.generation != self.generation {
            return;
        }
        index.pending -= self.total;
        if let Some(place) = self.queue {
            index.queue_pending -= self.total;
            let total = self.total;
            index.change_slot(&place.slot, |slot| slot.pending -= total);
            if let Some(network) = quota_network_of(self.key, true) {
                index.queue_networks.sub(network, total);
            }
        }
        index.keys.sub(self.key, self.own);
        if let Some(network) = quota_network_of(self.key, self.queue.is_some()) {
            index.networks.sub(network, self.network);
        }
    }
}

impl Drop for Reservation {
    fn drop(&mut self) {
        if !self.settled {
            let store = Arc::clone(&self.store);
            self.settle(&mut lock(&store.index));
        }
    }
}

/// What an upload adds: to the totals, to its key and to its network.
#[derive(Debug, Default, Clone, Copy)]
struct Growth {
    total: Usage,
    own: Usage,
    network: Usage,
}

/// A temporary file, deleted when dropped unless it became an item.
pub(crate) struct TempFile {
    path: PathBuf,
    armed: bool,
    /// Storage probes have no charge.
    charge: Option<Staging>,
}

impl TempFile {
    /// The rename succeeded. Transfer the charge under the same lock as insertion.
    fn committed(&mut self, files: &mut Files, index: &mut Index) {
        self.armed = false;
        files.uploads.remove(&self.path);
        let mut charge = self
            .charge
            .take()
            .expect("an upload owns its staging charge");
        debug_assert_eq!(index.generation, charge.generation);
        index.staging -= std::mem::take(&mut charge.bytes);
    }

    /// Deletes the file now. Blocks.
    pub(crate) fn remove(mut self) {
        self.armed = false;
        delete_temp(std::mem::take(&mut self.path), self.charge.take());
    }
}

impl Drop for TempFile {
    /// Deletes the file on the blocking pool: a disk that hangs must not stall the async
    /// workers, which drop it when an upload is cancelled.
    fn drop(&mut self) {
        if !self.armed {
            return;
        }
        let path = std::mem::take(&mut self.path);
        let charge = self.charge.take();
        match tokio::runtime::Handle::try_current() {
            Ok(runtime) => _ = runtime.spawn_blocking(move || delete_temp(path, charge)),
            Err(_) => delete_temp(path, charge),
        }
    }
}

/// The bytes held for a temporary upload in one generation of the store.
pub(crate) struct Staging {
    store: Arc<Store>,
    generation: u64,
    bytes: u64,
}

impl Staging {
    /// Register the declared length before recovery can see the file. A writer
    /// whose request is cancelled during creation still gets a cleanup guard.
    pub(crate) fn create_temp(self) -> Result<(TempFile, File), Refusal> {
        let mut files = lock(&self.store.files);
        if lock(&self.store.index).generation != self.generation {
            return Err(Refusal::Unavailable);
        }
        let (mut temp, file) = match self.store.create_temp() {
            Ok(created) => created,
            Err(error) => {
                drop(files);
                return Err(self.store.on_io_error(self.generation, &error));
            }
        };
        files.uploads.insert(temp.path.clone(), self.bytes);
        drop(files);
        temp.charge = Some(self);
        Ok((temp, file))
    }
}

impl Drop for Staging {
    fn drop(&mut self) {
        // Before creation there is no file to unlink. Commit and cleanup
        // take the bytes before dropping the guard.
        if self.bytes != 0 {
            let mut index = lock(&self.store.index);
            if index.generation == self.generation {
                index.staging -= self.bytes;
            }
        }
    }
}

/// A new generation takes over any files left on disk during recovery.
fn delete_temp(path: PathBuf, charge: Option<Staging>) {
    let Some(mut charge) = charge else {
        // Probes may already hold `files`.
        _ = remove_existing(&path);
        return;
    };
    let store = &charge.store;
    let mut files = lock(&store.files);
    files.uploads.remove(&path);
    if lock(&store.index).generation == charge.generation {
        store.unlink_temp(path, std::mem::take(&mut charge.bytes));
    }
}

/// The answer of [`Store::lookup`].
pub(crate) enum Lookup {
    Found(Header),
    Missing,
    /// Expired but not swept yet: missing to clients.
    Expired,
    Unavailable,
}

/// The answer of [`Store::read_queue`].
pub(crate) enum QueueRead {
    /// The header and the body, which matches the item's entry.
    Found(Header, Vec<u8>),
    Missing,
    Unavailable,
}

/// What became of one queue item [`Store::remove_queue_item`] deleted.
enum Removed {
    Missing,
    Deleted {
        expired: bool,
    },
    /// Its file couldn't be deleted: it stays.
    Failed,
    Unavailable,
}

/// The answer of [`Store::delete`].
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Deleted {
    Yes,
    Missing,
    TagMismatch,
    Unavailable,
}

/// Why an upload could not become an item.
pub(crate) enum CommitError {
    Refused(Refusal),
    /// A write-once upload found a live item of its kind.
    Exists,
    Io(io::Error),
}

/// Totals for metrics.
pub(crate) struct Stats {
    /// Stored bytes and items per [`Kind`].
    pub(crate) per_kind: [Usage; 3],
    pub(crate) limit_bytes: u64,
    pub(crate) available: bool,
}

#[derive(Default)]
struct Files {
    /// These writers can outlive a storage reset. A partial file that survives
    /// recovery can still grow to the declared length.
    uploads: HashMap<PathBuf, u64>,
}

pub(crate) struct Store {
    pub(crate) config: MailboxConfig,
    items: PathBuf,
    /// Queue items, apart from the state and blob items in `items`.
    queue: PathBuf,
    tmp: PathBuf,
    files: Mutex<Files>,
    index: Mutex<Index>,
    pub(crate) evictions: [Counter; 3],
    pub(crate) write_failures: Counter,
}

impl Store {
    /// A store that is unavailable until [`Self::retry`] restores the data directory.
    pub(crate) fn new(config: &MailboxConfig) -> Self {
        Self {
            items: config.dir.join("items"),
            queue: config.dir.join("queue"),
            tmp: config.dir.join("tmp"),
            files: Mutex::new(Files::default()),
            index: Mutex::new(Index::new(config.max_bytes, config.max_items)),
            evictions: Default::default(),
            write_failures: Counter::default(),
            config: config.clone(),
        }
    }

    /// Unix seconds.
    pub(crate) fn now(&self) -> u64 {
        self.config
            .hooks
            .clock
            .as_ref()
            .map_or_else(unix_now, |clock| clock())
    }

    /// The file of a state or blob item.
    pub(crate) fn item_path(&self, file: &FileId) -> PathBuf {
        self.items.join(encode_hex(file))
    }

    /// The file of a queue item.
    pub(crate) fn queue_path(&self, file: &FileId) -> PathBuf {
        self.queue.join(encode_hex(file))
    }

    /// The file of an item of `kind`.
    fn path_of(&self, file: &FileId, kind: Kind) -> PathBuf {
        match kind {
            Kind::Queue => self.queue_path(file),
            Kind::State | Kind::Blob => self.item_path(file),
        }
    }

    /// Creates an empty temp file with the guard that deletes it. Both come out of one
    /// blocking job, so a request cancelled meanwhile can't leave the file behind.
    /// Blocks.
    fn create_temp(&self) -> io::Result<(TempFile, File)> {
        let path = self.tmp.join(encode_hex(&rand::random::<[u8; 16]>()));
        let file = OpenOptions::new()
            .write(true)
            .create_new(true)
            .open(&path)?;
        let temp = TempFile {
            path,
            armed: true,
            charge: None,
        };
        Ok((temp, file))
    }

    pub(crate) fn stats(&self) -> Stats {
        let index = lock(&self.index);
        let [state, blob] = index.per_kind;
        Stats {
            per_kind: [state, blob, index.queue],
            limit_bytes: index.limit_bytes,
            available: index.available,
        }
    }

    pub(crate) fn is_available(&self) -> bool {
        lock(&self.index).available
    }

    /// Holds room for `len` bytes of `file` from `key`, checked against the relay's
    /// limits, then the network's quotas, then the key's. Replacing an item needs room
    /// only for what it grows by, toward the totals and toward a key or network that
    /// owns the old one. Its file sits beside the old one until it commits: uploads in
    /// flight may go over the byte limit by half the free space kept on the volume.
    pub(crate) fn reserve(
        self: &Arc<Self>,
        key: IpAddr,
        file: FileId,
        len: u64,
    ) -> Result<Reservation, Refusal> {
        let mut index = lock(&self.index);
        if !index.available {
            return Err(Refusal::Unavailable);
        }
        self.hold(&mut index, key, file, len, None, None)
    }

    /// Holds room for a queue item of `len` bytes in the slot `slot`, checked against
    /// the slot's caps, then the share of the kind, then as [`Self::reserve`] does for a
    /// new item. Its live items count toward the slot, and uploads to it in flight.
    ///
    /// The expired items of the slot leave first, so a clock set back can't bring them
    /// back past the slot's caps.
    pub(crate) fn reserve_queue(
        self: &Arc<Self>,
        key: IpAddr,
        slot: SlotKey,
        len: u64,
    ) -> Result<Reservation, Refusal> {
        let now = self.now();
        let (reserved, retired, generation) = {
            let mut index = lock(&self.index);
            if !index.available {
                return Err(Refusal::Unavailable);
            }
            let retired = index.retire_expired(&slot, now);
            let reserved = self.hold_queue(&mut index, key, slot, len, now);
            (reserved, retired, index.generation)
        };
        if !retired.is_empty() {
            self.evictions[Eviction::Expired as usize].add(retired.len() as u64);
            let store = Arc::clone(self);
            let unlink = move || {
                store.unlink_removed(generation, retired);
            };
            match tokio::runtime::Handle::try_current() {
                Ok(runtime) => _ = runtime.spawn_blocking(unlink),
                Err(_) => unlink(),
            }
        }
        reserved
    }

    /// [`Self::reserve_queue`] in `index`, whose slot holds no expired items.
    fn hold_queue(
        self: &Arc<Self>,
        index: &mut Index,
        key: IpAddr,
        slot: SlotKey,
        len: u64,
        now: u64,
    ) -> Result<Reservation, Refusal> {
        let grow = Usage {
            bytes: len,
            items: 1,
        };
        let pending = index
            .slots
            .get(&slot)
            .map_or(Usage::default(), |slot| slot.pending);
        let in_slot = index
            .slot_items(&slot, now)
            .map(Entry::usage)
            .fold(pending, Add::add);
        if !in_slot.fits(grow, MAILBOX_QUEUE_SLOT_BYTES, MAILBOX_QUEUE_SLOT_ITEMS) {
            return Err(Refusal::SlotFull);
        }
        // The order of an item must be followed by the next one's.
        if index.next_order.checked_add(1).is_none() {
            return Err(Refusal::Full);
        }
        if !self.queue_share_has_room(index, grow, None)
            || !self.queue_fair_part_has_room(index, key, grow, None)
        {
            return Err(Refusal::Full);
        }
        // Its order is set when it is stored, so the slot lists items as they were stored.
        let place = QueuePlace {
            slot,
            order: index.next_order,
        };
        // The file is known once the body is in.
        let reservation = self.hold(index, key, [0; 32], len, Some(place), None)?;
        index.queue_pending += grow;
        index.slots.entry(slot).or_default().pending += grow;
        if let Some(network) = quota_network_of(key, true) {
            index.queue_networks.add(network, grow);
        }
        Ok(reservation)
    }

    /// Whether the share of the queue kind has room for `grow`, under the limits in
    /// effect. The room `held` holds already doesn't count against it.
    fn queue_share_has_room(&self, index: &Index, grow: Usage, held: Option<&Reservation>) -> bool {
        let (share_bytes, share_items) = self.queue_share(index);
        let queued = (index.queue + index.queue_pending)
            .saturating_sub(held.map_or(Usage::default(), |held| held.total));
        queued.fits(grow, share_bytes, share_items)
    }

    /// The bytes and items of the queue kind's share, under the limits in effect.
    fn queue_share(&self, index: &Index) -> (u64, usize) {
        let percent = self.config.queue_percent;
        let share_items = index.limit_items.saturating_mul(percent as usize) / 100;
        (scaled(index.limit_bytes, percent, 100), share_items)
    }

    /// Whether the network of `key` may add `grow` to the queue. Past
    /// [`QUEUE_FAIR_FROM_PERMILLE`] of the share with it, stored and in flight, a network may
    /// hold no more than its fair part: the share split evenly between the networks that
    /// hold queue items, itself included, and one more part kept for a network that holds
    /// none. So the last of the share goes to the networks that hold little, not to one
    /// that filled the rest. The room `held` holds already doesn't count against it. Items
    /// restored at startup count toward no network.
    fn queue_fair_part_has_room(
        &self,
        index: &Index,
        key: IpAddr,
        grow: Usage,
        held: Option<&Reservation>,
    ) -> bool {
        let (share_bytes, share_items) = self.queue_share(index);
        let reserved = held.map_or(Usage::default(), |held| held.total);
        let queued = (index.queue + index.queue_pending).saturating_sub(reserved) + grow;
        if !exceeds(queued, share_bytes, share_items, QUEUE_FAIR_FROM_PERMILLE) {
            return true;
        }
        let Some(network) = quota_network_of(key, true) else {
            return true;
        };
        let holds = index.queue_networks.get(network).saturating_sub(reserved);
        let holders = index.queue_networks.0.len()
            + usize::from(index.queue_networks.get(network) == Usage::default());
        let parts = holders + 1;
        // Rounded up, so a part is never empty.
        holds.fits(
            grow,
            share_bytes.div_ceil(parts as u64),
            share_items.div_ceil(parts),
        )
    }

    /// The longest lifetime of a queue item, in seconds: `RELAY_MAILBOX_TTL_SECONDS`, or
    /// `RELAY_MAILBOX_QUEUE_MIN_TTL_SECONDS` where that is longer.
    pub(crate) fn queue_max_ttl(&self) -> u64 {
        self.config
            .ttl_seconds
            .max(self.config.queue_min_ttl_seconds)
    }

    /// The lifetime of a queue item that asked for `ttl` seconds. Up to
    /// [`QUEUE_SHORTER_FROM_PERMILLE`] of the share used by the stored items, it gets that;
    /// from there it gets less, falling evenly to `RELAY_MAILBOX_QUEUE_MIN_TTL_SECONDS` at a
    /// full share.
    /// A flood then holds the share for less time. Uploads in flight don't count: one that
    /// never ends shortens nobody's. An item that asked for less keeps its own.
    fn queue_ttl(&self, index: &Index, ttl: u64) -> u64 {
        let (share_bytes, share_items) = self.queue_share(index);
        let queued = index.queue;
        let over =
            permille(queued, share_bytes, share_items).saturating_sub(QUEUE_SHORTER_FROM_PERMILLE);
        let max = self.queue_max_ttl();
        let cut = (max - self.config.queue_min_ttl_seconds).saturating_mul(over)
            / (1000 - QUEUE_SHORTER_FROM_PERMILLE);
        ttl.min(max - cut)
    }

    /// [`Self::reserve`] in `index`. A queue item always counts as new.
    /// When rechecking an upload, replace only its pending quotas. Its file
    /// already holds the staging bytes.
    fn hold(
        self: &Arc<Self>,
        index: &mut Index,
        key: IpAddr,
        file: FileId,
        len: u64,
        queue: Option<QueuePlace>,
        held: Option<&mut Reservation>,
    ) -> Result<Reservation, Refusal> {
        let network = quota_network_of(key, queue.is_some());
        let old = index.stored(&file).filter(|_| queue.is_none());
        let replaces = old.map(|old| old.seq);
        let grow = |replaces: bool| match old {
            Some(old) if replaces => Usage {
                bytes: len.saturating_sub(old.header.len),
                items: 0,
            },
            _ => Usage {
                bytes: len,
                items: 1,
            },
        };
        let old_owner = old.and_then(|old| old.owner);
        let total = grow(true);
        let own = grow(old_owner == Some(key));
        let network_grow = grow(
            network.is_some() && old_owner.and_then(|old| quota_network_of(old, false)) == network,
        );
        let growth = Growth {
            total,
            own,
            network: network_grow,
        };
        if !self.has_room(index, key, len, growth, held.as_deref(), queue.is_some()) {
            return Err(Refusal::Full);
        }
        let staging = if let Some(previous) = held {
            previous.settle(index);
            None
        } else {
            index.staging += len;
            Some(Staging {
                store: Arc::clone(self),
                generation: index.generation,
                bytes: len,
            })
        };
        index.pending += total;
        index.keys.add(key, own);
        if let Some(network) = network {
            index.networks.add(network, network_grow);
        }
        Ok(Reservation {
            store: Arc::clone(self),
            generation: index.generation,
            file,
            replaces,
            queue,
            key,
            total,
            own,
            network: network_grow,
            staging,
            settled: false,
        })
    }

    /// Whether `index` has room for an upload from `key` that adds `growth`, with a file
    /// of `len` bytes beside the items: the relay's limits, then the network's quotas,
    /// then the key's. The room `held` holds already doesn't count against it. `queue` for
    /// a queue item, whose network is wider ([`quota_network_of`]).
    fn has_room(
        &self,
        index: &Index,
        key: IpAddr,
        len: u64,
        growth: Growth,
        held: Option<&Reservation>,
        queue: bool,
    ) -> bool {
        let network = quota_network_of(key, queue);
        // Even empty files consume the inode headroom for uploads. Stop
        // admitting new ones if failed deletions fill it.
        if held.is_none() && index.temp_cleanup.len() >= MIN_FREE_INODES as usize {
            return false;
        }
        let additional = if held.is_some() { 0 } else { len };
        let held = held.map_or_else(Growth::default, Reservation::growth);
        let limit = index.limit_bytes;
        let used = index.used();
        let held_now = (used + index.pending).saturating_sub(held.total);
        let on_disk = used
            .bytes
            .saturating_add(index.staging)
            .saturating_add(additional);
        let config = &self.config;
        // With no bytes left, even an empty item doesn't fit.
        limit > 0
            && held_now.fits(growth.total, limit, index.limit_items)
            && on_disk <= limit.saturating_add(config.min_free_bytes / 2)
            && network.is_none_or(|network| {
                let per_network = u64::from(KEYS_PER_NETWORK);
                index
                    .networks
                    .get(network)
                    .saturating_sub(held.network)
                    .fits(
                        growth.network,
                        scaled(
                            config.bytes_per_ip.saturating_mul(per_network),
                            limit,
                            config.max_bytes,
                        ),
                        config
                            .items_per_ip
                            .saturating_mul(KEYS_PER_NETWORK as usize),
                    )
            })
            && index.keys.get(key).saturating_sub(held.own).fits(
                growth.own,
                scaled(config.bytes_per_ip, limit, config.max_bytes),
                config.items_per_ip,
            )
    }

    /// Moves an uploaded and synced `temp` file in place of the item, and counts it
    /// toward the key of `reservation`. Blocks.
    pub(crate) fn commit(
        self: &Arc<Self>,
        mut reservation: Reservation,
        mut temp: TempFile,
        header: Header,
        create_only: bool,
    ) -> Result<(), CommitError> {
        let now = self.now();
        let mut files = lock(&self.files);
        {
            let mut index = lock(&self.index);
            if !index.available || index.generation != reservation.generation {
                return Err(CommitError::Refused(Refusal::Unavailable));
            }
            let entry = index.entries.get(&reservation.file);
            // Write-once: another upload stored the item first.
            let live =
                |entry: &Entry| entry.header.kind == header.kind && !entry.header.is_expired(now);
            if create_only && entry.is_some_and(live) {
                return Err(CommitError::Exists);
            }
            if entry.map(|entry| entry.seq) != reservation.replaces
                || index.retired.contains_key(&reservation.file)
            {
                // The item changed or was retired under a lower limit. Check room
                // again, crediting any file the upload will replace.
                let (key, file) = (reservation.key, reservation.file);
                reservation = self
                    .hold(
                        &mut index,
                        key,
                        file,
                        header.len,
                        None,
                        Some(&mut reservation),
                    )
                    .map_err(CommitError::Refused)?;
            }
        }
        let path = self.item_path(&reservation.file);
        fs::rename(&temp.path, &path).map_err(CommitError::Io)?;
        {
            let mut index = lock(&self.index);
            temp.committed(&mut files, &mut index);
            reservation.settle(&mut index);
            index.insert(reservation.file, header, Some(reservation.key));
        }
        drop(files);
        self.sync_dir(&self.items);
        Ok(())
    }

    /// Moves an uploaded queue item in place, unless its slot holds a live item of the
    /// same body: then it keeps that one. A new item is published now: it gets its
    /// times, a lifetime of `ttl` seconds, and must still fit the limits in effect,
    /// which may have fallen during the upload. Returns the header of the item the slot
    /// holds. Blocks.
    pub(crate) fn commit_queue(
        self: &Arc<Self>,
        mut reservation: Reservation,
        mut temp: TempFile,
        mut header: Header,
        ttl: u64,
    ) -> Result<Header, CommitError> {
        let mut place = reservation
            .queue
            .expect("a queue item has a queue reservation");
        let file = queue_file(&place.slot, &header.tag);
        // The limits change under it, and no other commit runs.
        let mut files = lock(&self.files);
        let now = self.now();
        let held = {
            let index = lock(&self.index);
            if !index.available || index.generation != reservation.generation {
                return Err(CommitError::Refused(Refusal::Unavailable));
            }
            index
                .entries
                .get(&file)
                .map(|entry| entry.header)
                .filter(|held| held.kind == Kind::Queue && !held.is_expired(now))
        };
        // A copy it holds is kept only if its file is whole; a damaged one is replaced.
        let held = match held {
            Some(held) => match read_checked(&self.queue_path(&file), &header.tag, now) {
                Ok(Checked::Good(..)) => Some(held),
                Ok(_) => None,
                Err(error) => return Err(CommitError::Io(error)),
            },
            None => None,
        };
        if let Some(held) = held {
            reservation.settle(&mut lock(&self.index));
            drop(files);
            temp.remove();
            return Ok(held);
        }
        let ttl = {
            let mut index = lock(&self.index);
            if !index.available || index.generation != reservation.generation {
                return Err(CommitError::Refused(Refusal::Unavailable));
            }
            // A damaged copy is replaced by one of the same size: it needs no more room.
            let replaces = index.entries.contains_key(&file);
            let fits = replaces
                || (self.queue_share_has_room(&index, reservation.total, Some(&reservation))
                    && self.queue_fair_part_has_room(
                        &index,
                        reservation.key,
                        reservation.total,
                        Some(&reservation),
                    )
                    && self.has_room(
                        &index,
                        reservation.key,
                        header.len,
                        reservation.growth(),
                        Some(&reservation),
                        true,
                    ));
            if !fits {
                return Err(CommitError::Refused(Refusal::Full));
            }
            // Stored now, so it lists after every item stored before it.
            let Some(next_order) = index.next_order.checked_add(1) else {
                return Err(CommitError::Refused(Refusal::Full));
            };
            place.order = index.next_order;
            index.next_order = next_order;
            self.queue_ttl(&index, ttl)
        };
        header.created_at = now;
        header.expires_at = now.saturating_add(ttl);
        write_header(&temp.path, &header.encode_queue(&place)).map_err(CommitError::Io)?;
        fs::rename(&temp.path, self.queue_path(&file)).map_err(CommitError::Io)?;
        {
            let mut index = lock(&self.index);
            temp.committed(&mut files, &mut index);
            reservation.settle(&mut index);
            index.insert_entry(file, header, Some(reservation.key), Some(place));
        }
        drop(files);
        self.sync_dir(&self.queue);
        Ok(header)
    }

    /// The headers of the live items of the slot `slot`, oldest first. `None` while the
    /// store is unavailable.
    pub(crate) fn list(&self, slot: &SlotKey, now: u64) -> Option<Vec<Header>> {
        let index = lock(&self.index);
        if !index.available {
            return None;
        }
        Some(
            index
                .slot_items(slot, now)
                .map(|entry| entry.header)
                .collect(),
        )
    }

    /// The headers of the live items of each slot of `slots`, as [`Self::list`] gives them,
    /// in the same order. `None` while the store is unavailable.
    pub(crate) fn list_many(&self, slots: &[SlotKey], now: u64) -> Option<Vec<Vec<Header>>> {
        let index = lock(&self.index);
        if !index.available {
            return None;
        }
        Some(
            slots
                .iter()
                .map(|slot| {
                    index
                        .slot_items(slot, now)
                        .map(|entry| entry.header)
                        .collect()
                })
                .collect(),
        )
    }

    /// Makes a rename or deletion in `dir` durable. Best effort: some platforms can't
    /// sync a directory.
    fn sync_dir(&self, dir: &Path) {
        if let Err(error) = File::open(dir).and_then(|dir| dir.sync_all()) {
            tracing::debug!(%error, "could not sync the mailbox item directory");
        }
    }

    /// Reads the live queue item `file`, whose entry is `entry`, and checks its body
    /// against the entry. A damaged item is deleted, and missing: one whose file is gone,
    /// short or doesn't match its entry. Blocks.
    pub(crate) fn read_queue(&self, file: &FileId, entry: &Tag, now: u64) -> QueueRead {
        let path = self.queue_path(file);
        let checked = |path: &Path| match read_checked(path, entry, now) {
            Ok(Checked::Good(header, body)) => Some(QueueRead::Found(header, body)),
            Ok(Checked::Expired) => Some(QueueRead::Missing),
            Ok(Checked::Damaged) => None,
            Err(error) => {
                tracing::debug!(%error, "could not read a mailbox item");
                Some(QueueRead::Unavailable)
            }
        };
        if let Some(read) = checked(&path) {
            return read;
        }
        // Again where no commit or deletion changes it.
        let files = lock(&self.files);
        if let Some(read) = checked(&path) {
            return read;
        }
        if !lock(&self.index).entries.contains_key(file) {
            // Deleted meanwhile.
            return QueueRead::Missing;
        }
        tracing::warn!("a stored queue item is missing or doesn't match its entry; deleting it");
        if let Err(error) = remove_existing(&path) {
            tracing::debug!(%error, "could not delete a damaged mailbox item");
            return QueueRead::Unavailable;
        }
        lock(&self.index).remove(file);
        drop(files);
        self.sync_dir(&self.queue);
        QueueRead::Missing
    }

    pub(crate) fn lookup(&self, file: &FileId, kind: Kind, now: u64) -> Lookup {
        let index = lock(&self.index);
        if !index.available {
            return Lookup::Unavailable;
        }
        match index.entries.get(file) {
            Some(entry) if entry.header.kind != kind => Lookup::Missing,
            Some(entry) if entry.header.is_expired(now) => Lookup::Expired,
            Some(entry) => Lookup::Found(entry.header),
            None => Lookup::Missing,
        }
    }

    /// Deletes `file` if it is a live item of `kind` whose tag is `if_match`, when given.
    /// Blocks.
    pub(crate) fn delete(
        &self,
        file: &FileId,
        kind: Kind,
        if_match: Option<Option<Tag>>,
    ) -> Deleted {
        if kind == Kind::Queue {
            return self.delete_queue(file);
        }
        let now = self.now();
        let _files = lock(&self.files);
        let mut index = lock(&self.index);
        if !index.available {
            return Deleted::Unavailable;
        }
        let answer = match index.entries.get(file) {
            None => return Deleted::Missing,
            Some(entry) if entry.header.kind != kind => return Deleted::Missing,
            Some(entry) if entry.header.is_expired(now) => {
                index.retire(*file);
                self.evictions[Eviction::Expired as usize].inc();
                Deleted::Missing
            }
            Some(entry) if if_match.is_some_and(|tag| tag != Some(entry.header.tag)) => {
                return Deleted::TagMismatch;
            }
            Some(_) => Deleted::Yes,
        };
        drop(index);
        if self.unlink(file, kind) || answer == Deleted::Missing {
            answer
        } else {
            Deleted::Unavailable
        }
    }

    /// Deletes the queue item `file`. Its file goes first: the index and the counts
    /// follow a removal that worked, or a file that was gone. One that fails leaves the
    /// item as it was. Blocks.
    fn delete_queue(&self, file: &FileId) -> Deleted {
        let now = self.now();
        let answer = match self.remove_queue_item(file, now) {
            Removed::Missing => return Deleted::Missing,
            Removed::Failed | Removed::Unavailable => return Deleted::Unavailable,
            Removed::Deleted { expired } => {
                if expired {
                    self.evictions[Eviction::Expired as usize].inc();
                    Deleted::Missing
                } else {
                    Deleted::Yes
                }
            }
        };
        self.sync_dir(&self.queue);
        answer
    }

    /// Deletes the queue items `files`, each as [`Self::delete`] does, and syncs the
    /// directory once. Returns the indices of the items whose file couldn't be deleted:
    /// they stay. An item that is gone counts as deleted. `None` once the store is
    /// unavailable: the items before may be deleted. Blocks.
    pub(crate) fn delete_queue_many(&self, files: &[FileId]) -> Option<Vec<usize>> {
        let now = self.now();
        let mut failed = Vec::new();
        let (mut deleted, mut expired) = (false, 0);
        let mut unavailable = false;
        for (at, file) in files.iter().enumerate() {
            match self.remove_queue_item(file, now) {
                Removed::Missing => {}
                Removed::Failed => failed.push(at),
                Removed::Unavailable => {
                    unavailable = true;
                    break;
                }
                Removed::Deleted {
                    expired: was_expired,
                } => {
                    deleted = true;
                    expired += u64::from(was_expired);
                }
            }
        }
        if deleted {
            self.sync_dir(&self.queue);
        }
        self.evictions[Eviction::Expired as usize].add(expired);
        (!unavailable).then_some(failed)
    }

    /// Deletes the file of the queue item `file`, then its entry, without syncing the
    /// directory. Blocks.
    fn remove_queue_item(&self, file: &FileId, now: u64) -> Removed {
        // A known miss waits for no commit, nor for the disk.
        {
            let index = lock(&self.index);
            if !index.available {
                return Removed::Unavailable;
            }
            if !index.entries.contains_key(file) {
                return Removed::Missing;
            }
        }
        let _files = lock(&self.files);
        let expired = {
            let index = lock(&self.index);
            if !index.available {
                return Removed::Unavailable;
            }
            match index.entries.get(file) {
                Some(entry) if entry.header.kind == Kind::Queue => entry.header.is_expired(now),
                _ => return Removed::Missing,
            }
        };
        if let Err(error) = remove_existing(&self.queue_path(file)) {
            tracing::debug!(%error, "could not delete a mailbox item");
            return Removed::Failed;
        }
        let mut index = lock(&self.index);
        // A reservation can retire and count an expired queue item during the unlink.
        let expired = expired && index.entries.contains_key(file);
        index.remove(file);
        Removed::Deleted { expired }
    }

    /// Deletes `file` if it is still in the index and expired. Blocks.
    pub(crate) fn expire(&self, file: &FileId) {
        let now = self.now();
        let _files = lock(&self.files);
        let mut index = lock(&self.index);
        if !index.available {
            return;
        }
        let expired = index
            .entries
            .get(file)
            .filter(|entry| entry.header.is_expired(now))
            .map(|entry| entry.header.kind);
        if let Some(kind) = expired {
            index.retire(*file);
            drop(index);
            self.evictions[Eviction::Expired as usize].inc();
            self.unlink(file, kind);
        }
    }

    /// The caller holds `files` from validation through deletion and settlement.
    fn unlink(&self, file: &FileId, kind: Kind) -> bool {
        if let Err(error) = remove_existing(&self.path_of(file, kind)) {
            tracing::debug!(%error, "could not delete a mailbox item");
            return false;
        }
        lock(&self.index).remove(file);
        true
    }

    /// A replacement or a later retirement invalidates delayed work for the same file.
    /// One file per lock, so uploads and deletions don't wait for a batch.
    /// Returns how many deletions failed.
    fn unlink_removed(&self, generation: u64, removed: impl IntoIterator<Item = Removal>) -> usize {
        let mut failed = 0;
        for Removal { file, seq } in removed {
            let _files = lock(&self.files);
            let index = lock(&self.index);
            if !index.available || index.generation != generation {
                break;
            }
            let Some(entry) = index.retired.get(&file).filter(|entry| entry.seq == seq) else {
                continue;
            };
            let kind = entry.header.kind;
            drop(index);
            if !self.unlink(&file, kind) {
                failed += 1;
            }
        }
        failed
    }

    /// The caller holds `files` across deletion and settlement. A failed unlink
    /// moves the existing charge to the end of the retry queue.
    fn unlink_temp(&self, path: PathBuf, bytes: u64) -> bool {
        if let Err(error) = remove_existing(&path) {
            tracing::debug!(%error, "could not delete a mailbox upload");
            lock(&self.index).temp_cleanup.push_back((path, bytes));
            return false;
        }
        lock(&self.index).staging -= bytes;
        true
    }

    /// Retires expired items and retries outstanding deletions. Blocks.
    pub(crate) fn sweep(&self) {
        let now = self.now();
        let (generation, removals, temps) = {
            let _files = lock(&self.files);
            let mut index = lock(&self.index);
            if !index.available {
                return;
            }
            let expired: Vec<_> = index
                .entries
                .iter()
                .filter(|(_, entry)| entry.header.is_expired(now))
                .map(|(file, _)| *file)
                .collect();
            self.evictions[Eviction::Expired as usize].add(expired.len() as u64);
            for file in expired {
                index.retire(file);
            }
            let removals: Vec<_> = index
                .retired
                .iter()
                .map(|(&file, entry)| Removal {
                    file,
                    seq: entry.seq,
                })
                .collect();
            (index.generation, removals, index.temp_cleanup.len())
        };
        let mut failed = self.unlink_removed(generation, removals);
        // At most one attempt per file in a bounded batch, one lock at a time.
        for _ in 0..temps.min(MIN_FREE_INODES as usize) {
            let _files = lock(&self.files);
            let index = lock(&self.index);
            if index.generation != generation {
                break;
            }
            // Keep it in the backlog while the unlink is in progress. Only
            // the holder of `files` can change the queue.
            let Some((path, bytes)) = index.temp_cleanup.front().cloned() else {
                break;
            };
            drop(index);
            if !self.unlink_temp(path, bytes) {
                failed += 1;
            }
            lock(&self.index).temp_cleanup.pop_front();
        }
        if failed > 0 {
            tracing::warn!(
                failed,
                "mailbox deletions failed; the next sweep will retry"
            );
        }
    }

    /// Recomputes the limits from free disk space and trims down to them. A directory
    /// that can't be probed makes the store unavailable; a full one doesn't. Blocks.
    pub(crate) fn probe(&self) {
        self.probe_locked(lock(&self.files));
    }

    fn probe_locked(&self, files: MutexGuard<'_, Files>) {
        // Match the free-space sample to the charges used by limit(). An unlink
        // between them would subtract the same space twice.
        if !self.is_available() {
            return;
        }
        let free = match self.check_writable().and_then(|()| self.free()) {
            Ok(free) => free,
            Err(error) => return self.fail_locked(files, &error),
        };
        let now = self.now();
        let (generation, removed) = {
            let mut index = lock(&self.index);
            (index.generation, self.limit(&mut index, free, now))
        };
        drop(files);
        self.evict(generation, removed);
    }

    /// Sets the limits of `index` from `free` disk space and trims it down to them.
    /// Returns the removed items, whose files [`Self::evict`] deletes.
    fn limit(&self, index: &mut Index, free: Free, now: u64) -> Vec<(Removal, Eviction)> {
        let used = index.used();
        let limit = effective_limit(
            self.config.max_bytes,
            self.config.min_free_bytes,
            used.bytes,
            free.bytes,
        );
        if limit < index.limit_bytes {
            tracing::debug!(limit, "free disk space lowered the mailbox limit");
        }
        // Each item is a file: the items follow free inodes as the bytes follow free space.
        let max_items = self.config.max_items;
        let items = match free.inodes {
            Some(inodes) => usize::try_from(effective_limit(
                u64::try_from(max_items).unwrap_or(u64::MAX),
                MIN_FREE_INODES,
                used.items as u64,
                inodes,
            ))
            .unwrap_or(max_items),
            None => max_items,
        };
        if items < index.limit_items {
            tracing::debug!(items, "free inodes lowered the mailbox item limit");
        }
        index.limit_bytes = limit;
        index.limit_items = if limit == 0 { 0 } else { items };
        index.trim(now)
    }

    fn evict(&self, generation: u64, removed: Vec<(Removal, Eviction)>) {
        if !removed.is_empty() {
            tracing::info!(
                items = removed.len(),
                "trimmed the mailbox under disk pressure"
            );
        }
        for (_, reason) in &removed {
            self.evictions[*reason as usize].inc();
        }
        self.unlink_removed(generation, removed.into_iter().map(|(removal, _)| removal));
    }

    /// Answers a failed create, write, sync or rename of an upload. On a full disk,
    /// probes at once. If the directory no longer works, drops the store. Blocks.
    pub(crate) fn on_io_error(&self, generation: u64, error: &io::Error) -> Refusal {
        self.write_failures.inc();
        let files = lock(&self.files);
        if lock(&self.index).generation != generation {
            return Refusal::Unavailable;
        }
        if is_full(error) {
            self.probe_locked(files);
            return Refusal::Full;
        }
        if let Err(error) = self.check_writable() {
            self.fail_locked(files, &error);
        }
        Refusal::Unavailable
    }

    /// Free bytes and inodes on the volume. A volume that reports no inodes at all, such
    /// as btrfs, makes them as many as needed.
    fn free(&self) -> io::Result<Free> {
        let hooks = &self.config.hooks;
        let stat = match (&hooks.free_space, &hooks.free_inodes) {
            (Some(_), Some(_)) => None,
            _ => Some(rustix::fs::statvfs(&self.config.dir)?),
        };
        let bytes = match &hooks.free_space {
            Some(free_space) => free_space()?,
            None => stat
                .as_ref()
                .map_or(0, |s| s.f_bavail.saturating_mul(s.f_frsize)),
        };
        let inodes = match &hooks.free_inodes {
            Some(free_inodes) => free_inodes()?,
            None => stat.filter(|s| s.f_files > 0).map(|s| s.f_favail),
        };
        Ok(Free { bytes, inodes })
    }

    /// [`Self::check_usable`], but a volume out of space or inodes counts as usable: the
    /// directory works, and deletes and expiry make room again. Refusing every request
    /// instead would keep anything from freeing it.
    fn check_writable(&self) -> io::Result<()> {
        self.check_probe(self.check_usable())
    }

    fn check_probe(&self, checked: io::Result<()>) -> io::Result<()> {
        match checked {
            Err(error) if is_full(&error) => {
                tracing::debug!(%error, "the storage volume is full");
                // The probe may have failed before it reached these directories.
                for dir in [&self.tmp, &self.items, &self.queue] {
                    fs::read_dir(dir)?.next().transpose()?;
                }
                Ok(())
            }
            checked => checked,
        }
    }

    /// Whether a file can be created in `tmp`, moved into `items`, then into `queue`, and
    /// deleted there, as uploads and evictions do. A probe left in either isn't named like
    /// an item, so the next restore deletes it.
    fn check_usable(&self) -> io::Result<()> {
        let (mut probe, _) = self.create_temp()?;
        let name = probe.path.file_name().unwrap_or_default();
        let (in_items, in_queue) = (self.items.join(name), self.queue.join(name));
        let checked = (|| {
            for path in [in_items, in_queue] {
                fs::rename(&probe.path, &path)?;
                probe.path = path;
            }
            fs::remove_file(&probe.path)
        })();
        if checked.is_err() {
            probe.remove();
        } else {
            probe.armed = false;
        }
        checked
    }

    #[cfg(test)]
    fn fail(&self, error: &io::Error) {
        self.fail_locked(lock(&self.files), error);
    }

    /// Drops the index and, best effort, the files of state and blob items and uploads:
    /// they no longer count toward anything. Retirements survive without client
    /// addresses. Queue items stay on disk, and the next [`Self::retry`] that
    /// succeeds finds them again. Requests get 503 until then.
    fn fail_locked(&self, _files: MutexGuard<'_, Files>, error: &io::Error) {
        let was_available = {
            let mut index = lock(&self.index);
            let was_available = index.available;
            let mut retired = std::mem::take(&mut index.retired);
            for entry in retired.values_mut() {
                entry.owner = None;
            }
            *index = index.cleared();
            index.retired = retired;
            was_available
        };
        if was_available {
            tracing::warn!(%error, "relay storage stopped working; mailbox requests get 503 until it works again");
        }
        for dir in [&self.items, &self.tmp] {
            if let Ok(entries) = fs::read_dir(dir) {
                for entry in entries.flatten() {
                    _ = fs::remove_file(entry.path());
                }
            }
        }
    }

    /// Restores the store from the directory while it is unavailable. Blocks.
    pub(crate) fn retry(&self) {
        let files = lock(&self.files);
        if self.is_available() {
            return;
        }
        let (mut restored, now, free) = match self.restore(&files) {
            Ok(restored) => restored,
            Err(error) => {
                tracing::warn!(%error, "relay storage is unusable; mailbox requests get 503 until it works");
                // Its items count toward nothing, and deleting them may make room, such
                // as inodes on a full volume, for the next try.
                return self.fail_locked(files, &error);
            }
        };
        // Within its limits before the first request.
        let removed = self.limit(&mut restored, free, now);
        let generation = restored.generation;
        let used = restored.used();
        restored.available = true;
        *lock(&self.index) = restored;
        drop(files);
        tracing::info!(
            items = used.items,
            bytes = used.bytes,
            "relay storage ready"
        );
        self.evict(generation, removed);
    }

    /// Builds the next generation privately under `files`. Reclaim expired files
    /// before measuring free space: their headers and padding also take space.
    fn restore(&self, files: &Files) -> io::Result<(Index, u64, Free)> {
        let mut restored = lock(&self.index).cleared();
        let found = self.scan(files, &mut restored)?;
        let now = self.now();
        let retired = std::mem::take(&mut lock(&self.index).retired);
        for (file, header, place) in found {
            // A clock rollback must not revive a retired file. A replacement
            // at the same path has its own header or queue order.
            let already_retired = retired
                .get(&file)
                .is_some_and(|old| old.header == header && old.place == place);
            if !already_retired && !header.is_expired(now) {
                restored.insert_entry(file, header, None, place);
                continue;
            }
            if !already_retired {
                self.evictions[Eviction::Expired as usize].inc();
            }
            if let Err(error) = remove_existing(&self.path_of(&file, header.kind)) {
                tracing::debug!(%error, "could not delete a mailbox item");
                // Charge it without advancing the recovered queue order.
                let entry = restored.charge(file, header, None, place);
                restored.retired.insert(file, entry);
            }
        }
        match self.check_writable().and_then(|()| self.free()) {
            Ok(free) => Ok((restored, now, free)),
            Err(error) => {
                // Keep failed deletions for the next retry, even after a clock rollback.
                lock(&self.index).retired = restored.retired;
                Err(error)
            }
        }
    }

    /// Creates the directories, deletes temp files and reads the headers of the
    /// items. Returns valid files oldest first, including expired items.
    fn scan(
        &self,
        files: &Files,
        restored: &mut Index,
    ) -> io::Result<Vec<(FileId, Header, Option<QueuePlace>)>> {
        fs::create_dir_all(&self.items)?;
        fs::create_dir_all(&self.queue)?;
        fs::create_dir_all(&self.tmp)?;
        for entry in fs::read_dir(&self.tmp)? {
            let entry = entry?;
            let path = entry.path();
            if let Err(error) = remove_existing(&path) {
                tracing::debug!(%error, "could not delete a mailbox upload");
                // A pre-reset writer may still extend a short file. After a
                // restart, only the on-disk size remains.
                let bytes = match files.uploads.get(&path) {
                    Some(&declared) => declared,
                    None => match entry.metadata() {
                        Ok(metadata) => metadata.len(),
                        Err(error) if error.kind() == io::ErrorKind::NotFound => continue,
                        Err(error) => return Err(error),
                    },
                };
                restored.staging = restored
                    .staging
                    .checked_add(bytes)
                    .ok_or_else(|| io::Error::other("mailbox staging size overflow"))?;
                restored.temp_cleanup.push_back((path, bytes));
            }
        }
        let mut found = Vec::new();
        for entry in fs::read_dir(&self.items)? {
            let entry = entry?;
            let Some(file) = entry.file_name().to_str().and_then(decode_hex::<32>) else {
                _ = fs::remove_file(entry.path());
                continue;
            };
            match open_item(&entry.path()) {
                Ok(Some((header, None, _))) => found.push((file, header, None)),
                _ => self.discard_invalid(&file, &entry.path())?,
            }
        }
        self.scan_queue(&mut found)?;
        found.sort_by_key(|(_, header, _)| header.created_at);
        Ok(found)
    }

    /// Reads the headers of the queue items into `found`. Drops items with the
    /// wrong file name and orders that can't be followed.
    /// A file that can't be read fails the scan and stays.
    fn scan_queue(&self, found: &mut Vec<(FileId, Header, Option<QueuePlace>)>) -> io::Result<()> {
        for entry in fs::read_dir(&self.queue)? {
            let entry = entry?;
            let Some(file) = entry.file_name().to_str().and_then(decode_hex::<32>) else {
                // Not a queue item.
                _ = fs::remove_file(entry.path());
                continue;
            };
            let item = open_item(&entry.path())?.and_then(|(header, place, _)| {
                let place = place?;
                let named = queue_file(&place.slot, &header.tag) == file;
                let followed = place.order.checked_add(1).is_some();
                (named && followed).then_some((header, place))
            });
            match item {
                Some((header, place)) => {
                    found.push((file, header, Some(place)));
                }
                None => self.discard_invalid(&file, &entry.path())?,
            }
        }
        Ok(())
    }

    /// A scan may skip an invalid file, but it must not lose a known retirement
    /// if it can neither verify the header nor delete the file.
    fn discard_invalid(&self, file: &FileId, path: &Path) -> io::Result<()> {
        if let Err(error) = remove_existing(path)
            && lock(&self.index).retired.contains_key(file)
        {
            return Err(error);
        }
        Ok(())
    }
}

/// The header of the item file at `path`, the place of a queue item, and the file,
/// positioned at the body. `None` for a file that is missing, malformed or not as long
/// as its header says. Blocks.
pub(crate) fn open_item(path: &Path) -> io::Result<Option<(Header, Option<QueuePlace>, File)>> {
    let mut file = match File::open(path) {
        Ok(file) => file,
        Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(None),
        Err(error) => return Err(error),
    };
    let len = file.metadata()?.len();
    let mut raw = [0; QUEUE_HEADER_LEN];
    let (common, rest) = raw.split_at_mut(HEADER_LEN);
    // Shorter than a header: malformed, not a broken disk.
    if !read_exact(&mut file, common)? {
        return Ok(None);
    }
    let common: &[u8; HEADER_LEN] = (&*common).try_into().expect("split at HEADER_LEN");
    let (header, place, header_len) = match Header::decode(common) {
        Some(header) => (header, None, HEADER_LEN),
        None => {
            if !read_exact(&mut file, rest)? {
                return Ok(None);
            }
            match Header::decode_queue(&raw) {
                Some((header, place)) => (header, Some(place), QUEUE_HEADER_LEN),
                None => return Ok(None),
            }
        }
    };
    Ok((len == header_len as u64 + header.len).then_some((header, place, file)))
}

/// What [`read_checked`] found.
enum Checked {
    Good(Header, Vec<u8>),
    Expired,
    /// Missing, malformed, short, or a body or header that doesn't match the entry.
    Damaged,
}

/// Reads the queue item file at `path` and checks it against `entry`: its header names
/// the entry, and the entry is the start of the SHA-256 of its body. Blocks.
fn read_checked(path: &Path, entry: &Tag, now: u64) -> io::Result<Checked> {
    let Some((header, place, file)) = open_item(path)? else {
        return Ok(Checked::Damaged);
    };
    if header.is_expired(now) {
        return Ok(Checked::Expired);
    }
    if place.is_none() || header.tag != *entry || header.len > MAILBOX_MAX_QUEUE_BYTES {
        return Ok(Checked::Damaged);
    }
    let mut body = Vec::with_capacity(header.len as usize);
    file.take(header.len).read_to_end(&mut body)?;
    let digest = Sha256::digest(&body);
    let matches = body.len() as u64 == header.len && digest.starts_with(entry);
    Ok(if matches {
        Checked::Good(header, body)
    } else {
        Checked::Damaged
    })
}

/// Deletes the file at `path`; one that is gone already counts as deleted. Blocks.
fn remove_existing(path: &Path) -> io::Result<()> {
    match fs::remove_file(path) {
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(()),
        removed => removed,
    }
}

/// Writes `header` over the start of the file at `path`, and syncs the file. Blocks.
fn write_header(path: &Path, header: &[u8]) -> io::Result<()> {
    let mut file = OpenOptions::new().write(true).open(path)?;
    file.write_all(header)?;
    file.sync_all()
}

/// Fills `buf` from `file`. `false` if the file ends first. Blocks.
fn read_exact(file: &mut File, buf: &mut [u8]) -> io::Result<bool> {
    match file.read_exact(buf) {
        Ok(()) => Ok(true),
        Err(error) if error.kind() == io::ErrorKind::UnexpectedEof => Ok(false),
        Err(error) => Err(error),
    }
}

/// Whether `error` means the disk or a quota on it is full.
fn is_full(error: &io::Error) -> bool {
    matches!(
        error.kind(),
        io::ErrorKind::StorageFull | io::ErrorKind::QuotaExceeded
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    fn header(kind: Kind, created_at: u64, len: u64) -> Header {
        Header {
            kind,
            tag: [7; TAG_LEN],
            created_at,
            expires_at: created_at + 600,
            len,
        }
    }

    #[test]
    fn headers_round_trip_and_reject_other_files() {
        let header = Header {
            kind: Kind::Blob,
            tag: *b"0123456789abcdef",
            created_at: 1_767_225_600,
            expires_at: 1_767_830_400,
            len: 17_825_792,
        };
        let raw = header.encode();
        // Files on disk have this layout.
        assert_eq!(
            encode_hex(&raw),
            concat!(
                "4b474d42",
                "01",
                "01",
                "30313233343536373839616263646566",
                "000000006955b900",
                "00000000695ef380",
                "0000000001100000",
            )
        );
        assert_eq!(Header::decode(&raw), Some(header));
        let state = Header {
            kind: Kind::State,
            ..header
        };
        assert_eq!(Header::decode(&state.encode()), Some(state));
        for (at, byte) in [(0, b'X'), (4, 2), (5, 2)] {
            let mut bad = raw;
            bad[at] = byte;
            assert_eq!(Header::decode(&bad), None, "byte {at}");
        }
    }

    #[test]
    fn items_expire_at_their_expiry_second() {
        let header = header(Kind::State, 100, 1);
        assert!(!header.is_expired(699));
        assert!(header.is_expired(700));
    }

    #[test]
    fn the_limit_follows_free_space_down_to_nothing() {
        // Plenty of room: the configured maximum.
        assert_eq!(effective_limit(1_000, 100, 200, 10_000), 1_000);
        // 200 stored and 300 free, 100 of which stay free.
        assert_eq!(effective_limit(1_000, 100, 200, 300), 400);
        // Already below the free-space floor: less than what is stored.
        assert_eq!(effective_limit(1_000, 100, 200, 50), 150);
        assert_eq!(effective_limit(1_000, 500, 200, 50), 0);
        assert_eq!(effective_limit(u64::MAX, 0, u64::MAX, u64::MAX), u64::MAX);
    }

    #[test]
    fn probes_see_stable_usage_and_recovery_publishes_only_after_success() {
        let dir = tempfile::TempDir::new().unwrap();
        let original = queue_store(dir.path(), |_| {});
        add_queue(&original, "203.0.113.1", b"item").unwrap();
        drop(original);

        let store = Arc::new_cyclic(|weak: &std::sync::Weak<Store>| {
            let mut config = MailboxConfig::new(dir.path());
            let target = weak.clone();
            let first = Mutex::new(true);
            config.hooks.free_space = Some(Arc::new(move || {
                let store = target.upgrade().unwrap();
                // No unlink may settle between this sample and the limit calculation.
                assert!(store.files.try_lock().is_err());
                assert!(store.index.try_lock().is_ok());
                let stats = store.stats();
                if !stats.available {
                    assert_eq!(stats.per_kind, [Usage::default(); 3]);
                    assert!(lock(&store.index).entries.is_empty());
                }
                if std::mem::take(&mut *lock(&first)) {
                    return Err(io::Error::other("probe failed"));
                }
                Ok(1 << 40)
            }));
            Store::new(&config)
        });
        store.retry();
        assert!(!store.is_available());
        store.retry();
        assert!(store.is_available());
        assert_eq!(store.stats().per_kind[Kind::Queue as usize].items, 1);
        store.probe();
    }

    #[test]
    fn the_item_limit_follows_free_inodes() {
        let dir = tempfile::TempDir::new().unwrap();
        let free = Arc::new(Mutex::new(Some(MIN_FREE_INODES + 5)));
        let mut config = MailboxConfig {
            min_free_bytes: 0,
            ..MailboxConfig::new(dir.path())
        };
        config.hooks.free_space = Some(Arc::new(|| Ok(1 << 40)));
        let reported = Arc::clone(&free);
        config.hooks.free_inodes = Some(Arc::new(move || Ok(*reported.lock().unwrap())));
        let store = Store::new(&config);
        let limit = |inodes: Option<u64>| {
            *free.lock().unwrap() = inodes;
            store.probe();
            lock(&store.index).limit_items
        };
        store.retry();
        // All but the reserve.
        assert_eq!(lock(&store.index).limit_items, 5);
        // Fewer than the reserve: nothing new fits.
        assert_eq!(limit(Some(10)), 0);
        // Plenty, or a volume that doesn't count inodes: the configured maximum.
        assert_eq!(limit(Some(u64::MAX)), config.max_items);
        assert_eq!(limit(None), config.max_items);
    }

    #[test]
    fn quotas_shrink_with_the_limit() {
        assert_eq!(scaled(128, 4_000, 4_000), 128);
        assert_eq!(scaled(128, 1_000, 4_000), 32);
        assert_eq!(scaled(128, 0, 4_000), 0);
        assert_eq!(scaled(u64::MAX, u64::MAX - 1, u64::MAX), u64::MAX - 1);
    }

    fn file(n: u8) -> FileId {
        [n; 32]
    }

    /// [`Index::trim`] with successful file removal.
    fn trim(index: &mut Index, now: u64) -> Vec<(FileId, Eviction)> {
        let removed = index.trim(now);
        removed
            .into_iter()
            .map(|(removal, reason)| {
                index.remove(&removal.file);
                (removal.file, reason)
            })
            .collect()
    }

    #[test]
    fn trimming_evicts_expired_items_then_blobs_then_state_oldest_first() {
        let mut index = Index::new(u64::MAX, usize::MAX);
        let now = 800;
        // Inserted out of age order: age decides, not insertion.
        index.insert(file(1), header(Kind::State, 500, 100), None);
        index.insert(file(2), header(Kind::Blob, 600, 100), None);
        index.insert(file(3), header(Kind::Blob, 400, 100), None);
        index.insert(file(4), header(Kind::State, 300, 100), None);
        // Expired, though newest.
        let mut expired = header(Kind::State, 900, 100);
        expired.expires_at = now;
        index.insert(file(5), expired, None);
        index.insert(file(6), header(Kind::Blob, 700, 100), None);
        assert!(trim(&mut index, now).is_empty());

        // 600 stored, limit 400: trim to 360.
        index.limit_bytes = 400;
        assert_eq!(
            trim(&mut index, now),
            [
                (file(5), Eviction::Expired),
                (file(3), Eviction::Pressure),
                (file(2), Eviction::Pressure),
            ]
        );
        assert_eq!(
            index.used(),
            Usage {
                bytes: 300,
                items: 3
            }
        );
        assert_eq!(index.per_kind.map(|usage| usage.bytes), [200, 100]);

        // The item cap: 3 items, limit 2, trim to 1.
        index.limit_items = 2;
        assert_eq!(
            trim(&mut index, now),
            [(file(6), Eviction::Items), (file(4), Eviction::Items)]
        );
        index.limit_bytes = 0;
        assert_eq!(trim(&mut index, now), [(file(1), Eviction::Pressure)]);
        assert_eq!(index.used(), Usage::default());
    }

    #[test]
    fn items_created_in_the_same_second_leave_in_commit_order() {
        // 300 stored, limit 210: trim to 189.
        let mut index = Index::new(210, usize::MAX);
        for n in [3, 1, 2] {
            index.insert(file(n), header(Kind::Blob, 100, 100), None);
        }
        assert_eq!(
            trim(&mut index, 0),
            [(file(3), Eviction::Pressure), (file(1), Eviction::Pressure)]
        );
    }

    /// Commits a blob of `len` zero bytes.
    fn commit(store: &Arc<Store>, reservation: Reservation, len: u64) -> Result<(), CommitError> {
        commit_with(store, reservation, len, false)
    }

    /// Commits a blob of `len` zero bytes.
    fn commit_with(
        store: &Arc<Store>,
        mut reservation: Reservation,
        len: u64,
        create_only: bool,
    ) -> Result<(), CommitError> {
        use std::io::Write;

        let header = Header {
            expires_at: store.now() + 600,
            ..header(Kind::Blob, store.now(), len)
        };
        let (temp, mut file) = reservation.take_staging().create_temp().unwrap();
        let mut bytes = header.encode().to_vec();
        bytes.resize(HEADER_LEN + len as usize, 0);
        file.write_all(&bytes).unwrap();
        store.commit(reservation, temp, header, create_only)
    }

    #[test]
    fn a_write_once_upload_loses_to_one_that_stored_the_item_first() {
        let dir = tempfile::TempDir::new().unwrap();
        let store = Arc::new(Store::new(&MailboxConfig {
            min_free_bytes: 0,
            ..MailboxConfig::new(dir.path())
        }));
        store.retry();
        let key: IpAddr = "203.0.113.1".parse().unwrap();
        // Both start while the item is missing.
        let first = store.reserve(key, file(1), 10).unwrap();
        let second = store.reserve(key, file(1), 10).unwrap();
        assert!(commit_with(&store, first, 10, true).is_ok());
        assert!(matches!(
            commit_with(&store, second, 10, true),
            Err(CommitError::Exists)
        ));
        assert_eq!(
            lock(&store.index).keys.get(key),
            Usage {
                bytes: 10,
                items: 1
            }
        );
        assert_eq!(fs::read_dir(&store.tmp).unwrap().count(), 0);
    }

    #[test]
    fn a_replacement_whose_item_changed_needs_room_again() {
        let dir = tempfile::TempDir::new().unwrap();
        let config = MailboxConfig {
            min_free_bytes: 0,
            items_per_ip: 1,
            ..MailboxConfig::new(dir.path())
        };
        let store = Arc::new(Store::new(&config));
        store.retry();
        let key: IpAddr = "203.0.113.1".parse().unwrap();
        let reserve = |n| store.reserve(key, file(n), 10).unwrap();
        assert!(commit(&store, reserve(1), 10).is_ok());

        // A replacement holds no room for another item, and its item goes away during
        // the upload: another item takes the room.
        let replacement = reserve(1);
        assert_eq!(store.delete(&file(1), Kind::Blob, None), Deleted::Yes);
        assert!(commit(&store, reserve(2), 10).is_ok());
        assert!(matches!(
            commit(&store, replacement, 10),
            Err(CommitError::Refused(Refusal::Full))
        ));

        // With room, it is stored as a new item.
        let replacement = reserve(2);
        assert_eq!(store.delete(&file(2), Kind::Blob, None), Deleted::Yes);
        assert!(commit(&store, replacement, 10).is_ok());
        assert_eq!(
            lock(&store.index).keys.get(key),
            Usage {
                bytes: 10,
                items: 1
            }
        );
        assert!(store.item_path(&file(2)).exists() && !store.item_path(&file(1)).exists());
    }

    #[test]
    fn uploads_in_flight_need_disk_room_for_their_files() {
        let dir = tempfile::TempDir::new().unwrap();
        let config = MailboxConfig {
            max_bytes: 100,
            min_free_bytes: 40,
            ..MailboxConfig::new(dir.path())
        };
        let store = Arc::new(Store::new(&config));
        store.retry();
        let key: IpAddr = "203.0.113.1".parse().unwrap();
        assert!(commit(&store, store.reserve(key, file(1), 60).unwrap(), 60).is_ok());

        // A replacement adds nothing to the stored bytes, but its file sits beside the
        // item: 120 bytes on disk, within the limit and half the free space kept.
        let first = store.reserve(key, file(1), 60).unwrap();
        assert!(matches!(
            store.reserve(key, file(1), 60),
            Err(Refusal::Full)
        ));
        drop(first);
        assert!(store.reserve(key, file(1), 60).is_ok());
    }

    #[cfg(unix)]
    #[test]
    fn a_read_only_item_directory_makes_the_store_unavailable() {
        use std::os::unix::fs::PermissionsExt;

        let dir = tempfile::TempDir::new().unwrap();
        let store = Store::new(&MailboxConfig {
            min_free_bytes: 0,
            ..MailboxConfig::new(dir.path())
        });
        store.retry();
        assert!(store.is_available());
        let items = dir.path().join("items");
        let set_mode =
            |mode| fs::set_permissions(&items, fs::Permissions::from_mode(mode)).unwrap();
        set_mode(0o555);
        // Root writes anyway: nothing to check.
        if File::create(items.join("root")).is_ok() {
            set_mode(0o755);
            return;
        }
        // Uploads could still be created in `tmp`, but never moved in place.
        store.probe();
        assert!(!store.is_available());
        set_mode(0o755);
        store.retry();
        assert!(store.is_available());
    }

    #[test]
    fn queue_headers_round_trip_with_their_place() {
        let header = Header {
            kind: Kind::Queue,
            tag: [3; TAG_LEN],
            created_at: 1_767_225_600,
            expires_at: 1_767_830_400,
            len: 262_144,
        };
        let place = QueuePlace {
            slot: slot_key(&[9; 32]),
            order: 7,
        };
        let raw = header.encode_queue(&place);
        // Files on disk have this layout. The slot key is the SHA-256 of
        // "keyguard-relay queue slot\0" and the slot's name.
        assert_eq!(
            encode_hex(&raw),
            concat!(
                "4b474d42",
                "01",
                "02",
                "03030303030303030303030303030303",
                "000000006955b900",
                "00000000695ef380",
                "0000000000040000",
                "2b6de25233b97d6070c67ee979f8402498c47b567a8c6a43731d7bcd0cb67e9c",
                "0000000000000007",
            )
        );
        assert_eq!(Header::decode_queue(&raw), Some((header, place)));
        // The first part alone is no state or blob header.
        let common = raw.first_chunk::<HEADER_LEN>().unwrap();
        assert_eq!(Header::decode(common), None);
        // A blob header and 40 more bytes are no queue header.
        let mut long = [0; QUEUE_HEADER_LEN];
        long[..HEADER_LEN].copy_from_slice(
            &Header {
                kind: Kind::Blob,
                ..header
            }
            .encode(),
        );
        assert_eq!(Header::decode_queue(&long), None);
        // The SHA-256 of the slot key and the entry. At a start, the relay deletes queue
        // files with other names.
        assert_eq!(
            encode_hex(&queue_file(&place.slot, &header.tag)),
            "25636cb45727752ded4951122bffc8082e75f38280fe9d732b258c3c532e4773"
        );
    }

    #[test]
    fn trimming_keeps_live_queue_items() {
        let mut index = Index::new(u64::MAX, usize::MAX);
        let now = 800;
        let slot = [1; 32];
        let place = |order| Some(QueuePlace { slot, order });
        index.insert_entry(file(1), header(Kind::Queue, 500, 100), None, place(0));
        index.insert(file(2), header(Kind::Blob, 600, 100), None);
        let mut expired = header(Kind::Queue, 100, 100);
        expired.expires_at = now;
        index.insert_entry(file(3), expired, None, place(1));
        index.insert(file(4), header(Kind::State, 700, 100), None);
        assert_eq!(index.next_order, 2);
        assert_eq!(index.slot_items(&slot, now).count(), 1);

        index.limit_bytes = 0;
        assert_eq!(
            trim(&mut index, now),
            [
                (file(3), Eviction::Expired),
                (file(2), Eviction::Pressure),
                (file(4), Eviction::Pressure),
            ]
        );
        assert_eq!(
            index.used(),
            Usage {
                bytes: 100,
                items: 1
            }
        );
        index.remove(&file(1));
        assert!(index.slots.is_empty());
        assert_eq!(index.used(), Usage::default());
    }

    /// Uploads `body` for `reservation` to a temp file, as a queue `PUT` does.
    fn upload_queue(mut reservation: Reservation, body: &[u8]) -> (Reservation, TempFile, Header) {
        let place = reservation.queue_place().unwrap();
        let header = Header {
            tag: *Sha256::digest(body).first_chunk().unwrap(),
            ..header(Kind::Queue, 0, body.len() as u64)
        };
        let (temp, mut file) = reservation.take_staging().create_temp().unwrap();
        file.write_all(&header.encode_queue(&place)).unwrap();
        file.write_all(body).unwrap();
        (reservation, temp, header)
    }

    #[test]
    fn a_duplicate_queue_upload_stays_charged_until_cleanup_succeeds() {
        let dir = tempfile::TempDir::new().unwrap();
        let store = queue_store(dir.path(), |_| {});
        let key: IpAddr = "203.0.113.1".parse().unwrap();
        let slot = slot_key(&[1; 32]);
        let reservation = store.reserve_queue(key, slot, 4).unwrap();
        let (reservation, temp, header) = upload_queue(reservation, b"body");
        assert!(store.commit_queue(reservation, temp, header, 600).is_ok());
        assert_eq!(lock(&store.index).staging, 0);

        // The same body again. Only the new temp file needs deleting.
        let reservation = store.reserve_queue(key, slot, 4).unwrap();
        let (reservation, temp, header) = upload_queue(reservation, b"body");
        let path = temp.path.clone();
        let restore = block_unlink(path.clone());
        assert!(store.commit_queue(reservation, temp, header, 600).is_ok());
        store.sweep();
        assert_eq!(lock(&store.index).staging, 4);
        assert_eq!(lock(&store.index).pending, Usage::default());
        assert_eq!(lock(&store.index).temp_cleanup.len(), 1);
        restore();
        assert!(path.exists());
        store.sweep();
        store.sweep();
        assert!(!path.exists());
        let index = lock(&store.index);
        assert_eq!(index.staging, 0);
        assert!(index.temp_cleanup.is_empty());
        assert_eq!(index.queue, Usage { bytes: 4, items: 1 });
    }

    #[test]
    fn rechecking_a_replacement_counts_its_temp_file_once() {
        let dir = tempfile::TempDir::new().unwrap();
        let store = queue_store(dir.path(), |config| config.max_bytes = 12);
        let key = "203.0.113.1".parse().unwrap();
        let reserve = || store.reserve(key, file(1), 4).unwrap();
        assert!(commit(&store, reserve(), 4).is_ok());
        let replacement = reserve();
        assert!(commit(&store, reserve(), 4).is_ok());
        // The replacement now needs a fresh check, with no room for a second charge.
        lock(&store.index).limit_bytes = 8;
        assert!(commit(&store, replacement, 4).is_ok());
        let index = lock(&store.index);
        assert_eq!(index.staging, 0);
        assert_eq!(index.pending, Usage::default());
        assert_eq!(index.used(), Usage { bytes: 4, items: 1 });
    }

    #[test]
    fn failed_cleanup_of_empty_uploads_is_bounded_and_retried_in_order() {
        let dir = tempfile::TempDir::new().unwrap();
        let store = queue_store(dir.path(), |_| {});
        let key = "203.0.113.1".parse().unwrap();
        let started = store.reserve_queue(key, slot_key(&[1; 32]), 4).unwrap();
        let (started, temp, header) = upload_queue(started, b"body");
        let blocked = store.tmp.join("blocked");
        fs::create_dir(&blocked).unwrap();
        {
            let mut index = lock(&store.index);
            index.temp_cleanup.push_back((blocked.clone(), 0));
            // All the other temp files are already gone.
            for i in 0..MIN_FREE_INODES {
                index
                    .temp_cleanup
                    .push_back((store.tmp.join(i.to_string()), 0));
            }
        }
        assert!(matches!(store.reserve(key, file(1), 0), Err(Refusal::Full)));
        assert!(store.commit_queue(started, temp, header, 600).is_ok());
        store.sweep();
        {
            let index = lock(&store.index);
            assert_eq!(index.temp_cleanup.len(), 2);
            assert_eq!(index.temp_cleanup.back().unwrap().0, blocked);
        }
        assert!(store.reserve(key, file(1), 0).is_ok());
        fs::remove_dir(blocked).unwrap();
        store.sweep();
        assert!(lock(&store.index).temp_cleanup.is_empty());
    }

    #[test]
    fn an_abandoned_creator_returns_only_its_own_disk_space() {
        let dir = tempfile::TempDir::new().unwrap();
        let store = queue_store(dir.path(), |_| {});
        let key = "203.0.113.1".parse().unwrap();
        let creator = store
            .reserve_queue(key, slot_key(&[1; 32]), 9)
            .unwrap()
            .take_staging();
        let live = store.reserve(key, file(1), 7).unwrap();
        {
            let index = lock(&store.index);
            assert!(index.slots.is_empty());
            assert_eq!(index.queue_pending, Usage::default());
            assert_eq!(index.queue_networks.0.len(), 0);
            assert_eq!(index.staging, 16);
        }
        drop(creator);
        assert_eq!(lock(&store.index).staging, 7);
        drop(live);
        assert_eq!(lock(&store.index).staging, 0);
    }

    #[test]
    fn startup_charges_an_undeletable_temp_until_the_next_sweep() {
        let dir = tempfile::TempDir::new().unwrap();
        let path = dir.path().join("tmp/leftover");
        fs::create_dir_all(&path).unwrap();
        let bytes = path.metadata().unwrap().len();
        let store = queue_store(dir.path(), |_| {});
        assert_eq!(lock(&store.index).staging, bytes);
        assert_eq!(lock(&store.index).temp_cleanup.len(), 1);
        fs::remove_dir(&path).unwrap();
        fs::write(&path, b"partial").unwrap();
        store.sweep();
        assert!(!path.exists());
        assert_eq!(lock(&store.index).staging, 0);
        assert!(lock(&store.index).temp_cleanup.is_empty());
    }

    #[test]
    fn recovery_counts_leftovers_and_invalidates_old_uploads() {
        let dir = tempfile::TempDir::new().unwrap();
        let store = queue_store(dir.path(), |_| {});
        let key = "203.0.113.1".parse().unwrap();
        let delayed = store.reserve(key, file(1), 5).unwrap().take_staging();
        let mut old = store.reserve(key, file(2), 9).unwrap();
        let (temp, mut writer) = old.take_staging().create_temp().unwrap();
        writer.write_all(b"a").unwrap();
        let path = temp.path.clone();
        let restore = block_unlink(path.clone());
        store.fail(&io::Error::other("storage reset"));
        store.retry();
        assert!(store.is_available());
        let live = store.reserve(key, file(3), 7).unwrap();
        restore();
        writer.write_all(b"bcdefghi").unwrap();
        drop((writer, old, temp));
        assert!(lock(&store.files).uploads.is_empty());
        assert!(matches!(delayed.create_temp(), Err(Refusal::Unavailable)));
        assert_eq!(fs::read(&path).unwrap(), b"abcdefghi");
        assert_eq!(lock(&store.index).staging, 9 + 7);
        assert_eq!(lock(&store.index).temp_cleanup.len(), 1);
        // The file has since gone away. The sweep must still settle it once.
        fs::remove_file(path).unwrap();
        store.sweep();
        store.sweep();
        assert_eq!(lock(&store.index).staging, 7);
        drop(live);
        assert_eq!(lock(&store.index).staging, 0);
    }

    #[test]
    fn an_old_write_error_cannot_fail_recovered_storage() {
        let dir = tempfile::TempDir::new().unwrap();
        let store = queue_store(dir.path(), |_| {});
        let generation = lock(&store.index).generation;
        store.fail(&io::Error::other("reset"));
        store.retry();
        let key = "203.0.113.1".parse().unwrap();
        assert!(commit(&store, store.reserve(key, file(1), 4).unwrap(), 4).is_ok());
        // A probe would fail while the temporary directory is absent.
        fs::remove_dir(&store.tmp).unwrap();
        assert_eq!(
            store.on_io_error(generation, &io::Error::other("late error")),
            Refusal::Unavailable
        );
        assert!(store.is_available());
        assert!(store.item_path(&file(1)).exists());
    }

    /// A store in `dir` with storage limits changed by `change`, read and available.
    fn queue_store(dir: &Path, change: impl FnOnce(&mut MailboxConfig)) -> Arc<Store> {
        let mut config = MailboxConfig {
            min_free_bytes: 0,
            ..MailboxConfig::new(dir)
        };
        change(&mut config);
        let store = Arc::new(Store::new(&config));
        store.retry();
        assert!(store.is_available());
        store
    }

    /// Adds `body` to the slot of `[1; 32]` from `key`, asking for the longest lifetime, as
    /// a queue `PUT` does. Returns the header it was stored with.
    fn add_queue(store: &Arc<Store>, key: &str, body: &[u8]) -> Result<Header, Refusal> {
        let key: IpAddr = key.parse().unwrap();
        let slot = slot_key(&[1; 32]);
        let reservation = store.reserve_queue(key, slot, body.len() as u64)?;
        let (reservation, temp, header) = upload_queue(reservation, body);
        match store.commit_queue(reservation, temp, header, store.queue_max_ttl()) {
            Ok(header) => Ok(header),
            Err(CommitError::Refused(refusal)) => Err(refusal),
            Err(_) => panic!("the commit failed"),
        }
    }

    #[test]
    fn queue_quotas_group_ipv4_by_24() {
        let key = |text: &str| text.parse::<IpAddr>().unwrap();
        assert_eq!(
            quota_network_of(key("203.0.113.1"), true),
            Some(key("203.0.113.0"))
        );
        assert_eq!(
            quota_network_of(key("203.0.113.1"), true),
            quota_network_of(key("203.0.113.254"), true)
        );
        assert_ne!(
            quota_network_of(key("203.0.113.1"), true),
            quota_network_of(key("203.0.114.1"), true)
        );
        // State and blob items, and rate limits, count each IPv4 address alone.
        assert_eq!(quota_network_of(key("203.0.113.1"), false), None);
        assert_eq!(network_of(key("203.0.113.1")), None);
        let v6 = key("2001:db8:1:2::");
        assert_eq!(quota_network_of(v6, true), network_of(v6));
        assert_eq!(quota_network_of(v6, false), network_of(v6));

        // One item per address: 8 queue items per /24.
        let dir = tempfile::TempDir::new().unwrap();
        let store = queue_store(dir.path(), |config| config.items_per_ip = 1);
        let slot = slot_key(&[1; 32]);
        let held: Vec<Reservation> = (1..=8)
            .map(|n| {
                let key = key(&format!("203.0.113.{n}"));
                store.reserve_queue(key, slot, 10).unwrap()
            })
            .collect();
        let ninth = store.reserve_queue(key("203.0.113.9"), slot, 10);
        assert!(matches!(ninth, Err(Refusal::Full)));
        assert!(store.reserve_queue(key("203.0.114.1"), slot, 10).is_ok());
        // A state item of the same address is not held back by its /24.
        assert!(store.reserve(key("203.0.113.9"), file(9), 10).is_ok());
        drop(held);
        assert!(store.reserve_queue(key("203.0.113.9"), slot, 10).is_ok());
    }

    #[test]
    fn a_nearly_full_queue_takes_only_the_fair_part_of_each_network() {
        let dir = tempfile::TempDir::new().unwrap();
        // A share of 5 items; past 4 the fair part applies.
        let store = queue_store(dir.path(), |config| {
            config.max_items = 10;
            config.queue_percent = 50;
        });
        add_queue(&store, "198.51.100.1", b"b0").unwrap();
        for body in [b"a0", b"a1", b"a2"] {
            add_queue(&store, "203.0.113.1", body).unwrap();
        }
        // Two networks and a part kept for a third: 2 items each, rounded up. The first
        // holds 3.
        assert!(matches!(
            add_queue(&store, "203.0.113.1", b"a3"),
            Err(Refusal::Full)
        ));
        // Another address of its /24 counts with it.
        assert!(matches!(
            add_queue(&store, "203.0.113.2", b"a3"),
            Err(Refusal::Full)
        ));
        add_queue(&store, "198.51.100.1", b"b1").unwrap();
        // The share is full now, for everyone.
        assert!(matches!(
            add_queue(&store, "192.0.2.1", b"c0"),
            Err(Refusal::Full)
        ));
        let index = lock(&store.index);
        assert_eq!(index.queue_networks.0.len(), 2);
        assert_eq!(index.queue_pending, Usage::default());
    }

    #[test]
    fn the_fair_part_holds_at_commit_too() {
        let dir = tempfile::TempDir::new().unwrap();
        // A share of 5 items.
        let store = queue_store(dir.path(), |config| {
            config.max_items = 10;
            config.queue_percent = 50;
        });
        let slot = slot_key(&[1; 32]);
        add_queue(&store, "203.0.113.1", b"a0").unwrap();
        add_queue(&store, "203.0.113.1", b"a1").unwrap();
        add_queue(&store, "198.51.100.1", b"b0").unwrap();
        // 4 of 5 with it: no fair part yet.
        let a = "203.0.113.1".parse().unwrap();
        let late = store.reserve_queue(a, slot, 2).unwrap();
        // A new network takes the fifth meanwhile.
        add_queue(&store, "192.0.2.1", b"c0").unwrap();
        let (late, temp, header) = upload_queue(late, b"a2");
        let committed = store.commit_queue(late, temp, header, store.queue_max_ttl());
        assert!(matches!(
            committed,
            Err(CommitError::Refused(Refusal::Full))
        ));
        let index = lock(&store.index);
        assert_eq!(index.queue.items, 4);
        assert_eq!(index.queue_pending, Usage::default());
    }

    #[test]
    fn a_slot_lists_items_in_the_order_they_were_stored() {
        let dir = tempfile::TempDir::new().unwrap();
        let store = queue_store(dir.path(), |_| {});
        let key: IpAddr = "203.0.113.1".parse().unwrap();
        let slot = slot_key(&[1; 32]);
        let first = store.reserve_queue(key, slot, 5).unwrap();
        let second = store.reserve_queue(key, slot, 6).unwrap();
        let (second, temp, header) = upload_queue(second, b"second");
        assert!(store.commit_queue(second, temp, header, 600).is_ok());
        let (first, temp, header) = upload_queue(first, b"first");
        assert!(store.commit_queue(first, temp, header, 600).is_ok());
        let listed: Vec<u64> = store
            .list(&slot, store.now())
            .unwrap()
            .iter()
            .map(|header| header.len)
            .collect();
        assert_eq!(listed, [6, 5]);
    }

    #[test]
    fn a_short_or_missing_queue_file_is_dropped_and_can_be_sent_again() {
        let dir = tempfile::TempDir::new().unwrap();
        let store = queue_store(dir.path(), |_| {});
        let slot = slot_key(&[1; 32]);
        let mut header = add_queue(&store, "203.0.113.1", b"body").unwrap();
        let file = queue_file(&slot, &header.tag);
        let path = store.queue_path(&file);
        let now = store.now();

        // Its last byte lost: the fetch drops it.
        let len = fs::metadata(&path).unwrap().len();
        OpenOptions::new()
            .write(true)
            .open(&path)
            .unwrap()
            .set_len(len - 1)
            .unwrap();
        assert!(matches!(
            store.read_queue(&file, &header.tag, now),
            QueueRead::Missing
        ));
        assert!(store.list(&slot, now).unwrap().is_empty());
        assert_eq!(lock(&store.index).queue, Usage::default());

        // Sent again: stored whole.
        header = add_queue(&store, "203.0.113.1", b"body").unwrap();
        assert!(matches!(
            store.read_queue(&file, &header.tag, now),
            QueueRead::Found(_, ref body) if body == b"body"
        ));

        // Its file gone: a resend replaces it, and does not trust the index.
        fs::remove_file(&path).unwrap();
        add_queue(&store, "203.0.113.1", b"body").unwrap();
        assert!(matches!(
            store.read_queue(&file, &header.tag, now),
            QueueRead::Found(_, ref body) if body == b"body"
        ));
        assert_eq!(lock(&store.index).queue.items, 1);
    }

    fn timed_queue_store(dir: &Path) -> (Arc<Store>, Arc<Mutex<u64>>) {
        let now = Arc::new(Mutex::new(1_800_000_000));
        let clock = Arc::clone(&now);
        let store = queue_store(dir, |config| {
            config.hooks.clock = Some(Arc::new(move || *lock(&clock)));
        });
        (store, now)
    }

    // Force remove_file to fail even when the test process can bypass permissions.
    fn block_unlink(path: PathBuf) -> impl FnOnce() {
        // Keep the original outside the directories that failure and recovery clean.
        let saved = tempfile::NamedTempFile::new().unwrap().into_temp_path();
        fs::rename(&path, &saved).unwrap();
        fs::create_dir(&path).unwrap();
        move || {
            fs::remove_dir(&path).unwrap();
            fs::rename(saved, path).unwrap();
        }
    }

    #[test]
    fn failed_expiry_stays_charged_and_hidden_until_a_sweep_succeeds() {
        check_failed_expiry(Store::expire);
    }

    #[test]
    fn delete_retires_an_expired_item_before_checking_the_tag() {
        check_failed_expiry(|store, id| {
            let mismatch = Some(Some([8; TAG_LEN]));
            assert_eq!(store.delete(id, Kind::Blob, mismatch), Deleted::Missing);
        });
    }

    fn check_failed_expiry(expire: impl FnOnce(&Store, &FileId)) {
        let dir = tempfile::TempDir::new().unwrap();
        let (store, now) = timed_queue_store(dir.path());
        let key = "203.0.113.1".parse().unwrap();
        let id = file(1);
        assert!(commit(&store, store.reserve(key, id, 10).unwrap(), 10).is_ok());
        let path = store.item_path(&id);
        let restore = block_unlink(path.clone());
        *lock(&now) += 600;
        expire(&store, &id);
        // Verify retirement before a sweep can hide a missed deletion.
        *lock(&now) -= 1;
        assert!(matches!(
            store.lookup(&id, Kind::Blob, store.now()),
            Lookup::Missing
        ));
        assert_eq!(lock(&store.index).keys.get(key).bytes, 10);
        store.sweep();
        restore();
        store.sweep();
        store.sweep();
        assert!(!path.exists());
        assert_eq!(lock(&store.index).used(), Usage::default());
        assert_eq!(lock(&store.index).keys.get(key), Usage::default());
    }

    #[test]
    fn failed_queue_cleanup_frees_the_slot_but_keeps_the_disk_charge() {
        let dir = tempfile::TempDir::new().unwrap();
        let (store, now) = timed_queue_store(dir.path());
        let slot = slot_key(&[1; 32]);
        let header = add_queue(&store, "203.0.113.1", b"body").unwrap();
        let path = store.queue_path(&queue_file(&slot, &header.tag));
        let restore = block_unlink(path.clone());
        *lock(&now) = header.expires_at;
        retire_queue_items(&store, slot)();
        assert!(lock(&store.index).slots.is_empty());
        assert_eq!(lock(&store.index).queue.bytes, 4);
        restore();
        // Publishing the same body again still needs room under the current limits.
        let key = "203.0.113.1".parse().unwrap();
        let upload = store.reserve_queue(key, slot, 4).unwrap();
        let (upload, temp, header) = upload_queue(upload, b"body");
        lock(&store.index).limit_bytes = 0;
        assert!(matches!(
            store.commit_queue(upload, temp, header, store.queue_max_ttl()),
            Err(CommitError::Refused(Refusal::Full))
        ));
        assert_eq!(lock(&store.index).queue.bytes, 4);
        store.sweep();
        assert!(!path.exists());
        assert_eq!(lock(&store.index).queue, Usage::default());
    }

    #[test]
    fn a_replacement_in_flight_cannot_revive_a_pressure_eviction() {
        let dir = tempfile::TempDir::new().unwrap();
        let store = queue_store(dir.path(), |_| {});
        let key = "203.0.113.1".parse().unwrap();
        let id = file(1);
        assert!(commit(&store, store.reserve(key, id, 10).unwrap(), 10).is_ok());
        let upload = store.reserve(key, id, 10).unwrap();
        {
            let mut index = lock(&store.index);
            index.limit_bytes = 0;
            assert_eq!(index.trim(store.now()).len(), 1);
        }
        assert!(matches!(
            commit(&store, upload, 10),
            Err(CommitError::Refused(Refusal::Full))
        ));
        store.sweep();
        assert_eq!(lock(&store.index).used(), Usage::default());
    }

    #[test]
    fn failed_pressure_cleanup_does_not_overtrim_or_charge_a_replacement_twice() {
        let dir = tempfile::TempDir::new().unwrap();
        let store = queue_store(dir.path(), |config| config.items_per_ip = 3);
        let key = "203.0.113.1".parse().unwrap();
        for i in 1..=3 {
            let hold = store.reserve(key, file(i), 10).unwrap();
            assert!(commit(&store, hold, 10).is_ok());
        }
        let path = store.item_path(&file(1));
        let restore = block_unlink(path.clone());
        let (generation, removed) = {
            let mut index = lock(&store.index);
            index.limit_bytes = 25;
            (index.generation, index.trim(store.now()))
        };
        store.evict(generation, removed);
        assert!(matches!(
            store.lookup(&file(1), Kind::Blob, store.now()),
            Lookup::Missing
        ));
        {
            let mut index = lock(&store.index);
            assert_eq!(index.used().bytes, 30);
            assert!(index.trim(store.now()).is_empty());
            assert_eq!(index.entries.len(), 2);
        }
        restore();
        store.probe();
        assert!(matches!(store.reserve(key, file(4), 1), Err(Refusal::Full)));
        let hold = store.reserve(key, file(1), 7).unwrap();
        assert!(commit_with(&store, hold, 7, true).is_ok());
        store.sweep();
        assert!(path.exists());
        assert_eq!(
            lock(&store.index).keys.get(key),
            Usage {
                bytes: 27,
                items: 3
            }
        );
        assert!(lock(&store.index).retired.is_empty());
    }

    #[test]
    fn an_old_cleanup_cannot_settle_a_later_retirement_in_the_same_generation() {
        let dir = tempfile::TempDir::new().unwrap();
        let (store, now) = timed_queue_store(dir.path());
        let slot = slot_key(&[1; 32]);
        let first = add_queue(&store, "203.0.113.1", b"body").unwrap();
        *lock(&now) = first.expires_at;
        let old = retire_queue_items(&store, slot);
        let replacement = add_queue(&store, "203.0.113.1", b"body").unwrap();
        *lock(&now) = replacement.expires_at;
        let current = retire_queue_items(&store, slot);
        let path = store.queue_path(&queue_file(&slot, &replacement.tag));
        old();
        assert!(path.exists());
        assert_eq!(lock(&store.index).queue.items, 1);
        current();
        assert!(!path.exists());
        assert_eq!(lock(&store.index).queue, Usage::default());
    }

    #[test]
    fn recovery_cannot_forget_a_retired_file_it_cannot_read_or_remove() {
        let dir = tempfile::TempDir::new().unwrap();
        let (store, now) = timed_queue_store(dir.path());
        let id = file(1);
        let key = "203.0.113.1".parse().unwrap();
        assert!(commit(&store, store.reserve(key, id, 10).unwrap(), 10).is_ok());
        let path = store.item_path(&id);
        let restore = block_unlink(path.clone());
        *lock(&now) += 600;
        store.expire(&id);
        store.fail(&io::Error::other("probe failed"));
        store.retry();
        assert!(!store.is_available());
        assert!(lock(&store.index).retired.contains_key(&id));

        restore();
        *lock(&now) -= 60;
        store.retry();
        assert!(store.is_available());
        assert!(!path.exists());
        assert_eq!(lock(&store.index).used(), Usage::default());
    }

    #[test]
    fn a_restart_reclaims_expired_files_before_trimming_live_items() {
        let dir = tempfile::TempDir::new().unwrap();
        let (store, now) = timed_queue_store(dir.path());
        let key = "203.0.113.1".parse().unwrap();
        assert!(commit(&store, store.reserve(key, file(1), 10).unwrap(), 10).is_ok());
        *lock(&now) += 60;
        assert!(commit(&store, store.reserve(key, file(2), 60).unwrap(), 60).is_ok());
        let expired = store.item_path(&file(1));
        let mut config = store.config.clone();
        drop(store);
        *lock(&now) += 540;
        // The space reclaimed includes the header, beyond the charged body.
        config.min_free_bytes = 100;
        config.hooks.free_space = Some(Arc::new(move || {
            Ok(if expired.exists() { 70 } else { 140 })
        }));
        let store = Store::new(&config);
        store.retry();
        assert_eq!(lock(&store.index).used().bytes, 60);
        assert!(store.item_path(&file(2)).exists());
    }

    fn restart_with_blocked_deletions(dir: &Path) -> (Store, impl FnOnce(), u64) {
        let (store, _) = timed_queue_store(dir);
        let key = "203.0.113.1";
        let hold = store.reserve(key.parse().unwrap(), file(1), 10).unwrap();
        assert!(commit(&store, hold, 10).is_ok());
        let queued = add_queue(&store, key, b"body").unwrap();
        let queue = store.queue_path(&queue_file(&slot_key(&[1; 32]), &queued.tag));
        let blob = store.item_path(&file(1));
        let mut config = store.config.clone();
        drop(store);

        // Recovery checks the clock after the scan has read both headers.
        let paths = Mutex::new(Some((blob, queue)));
        let restore = Arc::new(Mutex::new(None));
        let hook = Arc::clone(&restore);
        config.hooks.clock = Some(Arc::new(move || {
            if let Some((blob, queue)) = lock(&paths).take() {
                *lock(&hook) = Some((block_unlink(blob), block_unlink(queue)));
            }
            queued.expires_at
        }));
        let unblock = move || {
            let (restore_blob, restore_queue) = lock(&restore).take().unwrap();
            restore_blob();
            restore_queue();
        };
        (Store::new(&config), unblock, queued.created_at)
    }

    #[test]
    fn a_restart_retries_expired_files_that_could_not_be_deleted() {
        let dir = tempfile::TempDir::new().unwrap();
        let (store, unblock, _) = restart_with_blocked_deletions(dir.path());
        store.retry();
        assert!(store.is_available());
        assert_eq!(
            lock(&store.index).used(),
            Usage {
                bytes: 14,
                items: 2
            }
        );
        assert!(lock(&store.index).entries.is_empty());
        unblock();
        store.sweep();
        assert_eq!(lock(&store.index).used(), Usage::default());
        assert_eq!(fs::read_dir(&store.items).unwrap().count(), 0);
        assert_eq!(fs::read_dir(&store.queue).unwrap().count(), 0);
    }

    #[test]
    fn a_failed_space_check_preserves_retirements_across_a_clock_rollback() {
        let dir = tempfile::TempDir::new().unwrap();
        let (mut store, unblock, before_expiry) = restart_with_blocked_deletions(dir.path());
        store.config.hooks.free_space = Some(Arc::new(|| Err(io::Error::other("probe failed"))));
        store.retry();
        assert!(!store.is_available());
        assert_eq!(lock(&store.index).used(), Usage::default());

        unblock();
        store.config.hooks.free_space = None;
        store.config.hooks.clock = Some(Arc::new(move || before_expiry));
        store.retry();
        assert!(store.is_available());
        assert_eq!(lock(&store.index).used(), Usage::default());
        assert_eq!(fs::read_dir(&store.items).unwrap().count(), 0);
        assert_eq!(fs::read_dir(&store.queue).unwrap().count(), 0);
    }

    // Defer the unlink just as reserve_queue does, so the test controls when it runs.
    fn retire_queue_items(store: &Store, slot: SlotKey) -> impl FnOnce() + '_ {
        let now = store.now();
        let mut index = lock(&store.index);
        let generation = index.generation;
        let retired = index.retire_expired(&slot, now);
        assert!(!retired.is_empty());
        move || {
            store.unlink_removed(generation, retired);
        }
    }

    #[test]
    fn delayed_expiry_preserves_a_replacement_while_storage_is_unavailable() {
        let dir = tempfile::TempDir::new().unwrap();
        let (store, now) = timed_queue_store(dir.path());
        let slot = slot_key(&[1; 32]);
        let first = add_queue(&store, "203.0.113.1", b"body").unwrap();
        *lock(&now) = first.expires_at;
        let cleanup = retire_queue_items(&store, slot);
        let replacement = add_queue(&store, "203.0.113.1", b"body").unwrap();
        assert!(replacement.expires_at > first.expires_at);
        assert!(lock(&store.index).retired.is_empty());

        store.fail(&io::Error::other("probe failed"));
        cleanup();
        store.retry();

        assert_eq!(store.list(&slot, store.now()).unwrap(), [replacement]);
        let file = queue_file(&slot, &replacement.tag);
        assert!(matches!(
            store.read_queue(&file, &replacement.tag, store.now()),
            QueueRead::Found(header, ref body) if header == replacement && body == b"body"
        ));
    }

    #[test]
    fn delayed_expiry_cannot_unlink_a_file_retired_after_recovery() {
        let dir = tempfile::TempDir::new().unwrap();
        let (store, now) = timed_queue_store(dir.path());
        let slot = slot_key(&[1; 32]);
        let first = add_queue(&store, "203.0.113.1", b"body").unwrap();
        *lock(&now) = first.expires_at;
        let stale = retire_queue_items(&store, slot);
        let replacement = add_queue(&store, "203.0.113.1", b"body").unwrap();
        store.fail(&io::Error::other("probe failed"));
        store.retry();

        // Both batches now name the same unindexed file. Only the new one owns it.
        *lock(&now) = replacement.expires_at;
        let current = retire_queue_items(&store, slot);
        let path = store.queue_path(&queue_file(&slot, &replacement.tag));
        stale();
        assert!(path.exists());
        current();
        assert!(!path.exists());
    }

    #[test]
    fn delayed_expiry_skips_only_replaced_files_in_the_same_generation() {
        let dir = tempfile::TempDir::new().unwrap();
        let (store, now) = timed_queue_store(dir.path());
        let slot = slot_key(&[1; 32]);
        let first = add_queue(&store, "203.0.113.1", b"first").unwrap();
        let second = add_queue(&store, "203.0.113.1", b"second").unwrap();
        *lock(&now) = second.expires_at;
        let cleanup = retire_queue_items(&store, slot);
        add_queue(&store, "203.0.113.1", b"first").unwrap();

        cleanup();
        assert!(store.queue_path(&queue_file(&slot, &first.tag)).exists());
        assert!(!store.queue_path(&queue_file(&slot, &second.tag)).exists());
        assert!(lock(&store.index).retired.is_empty());
    }

    #[test]
    fn delayed_expiry_keeps_a_slot_within_its_cap_after_a_clock_rollback() {
        let dir = tempfile::TempDir::new().unwrap();
        let (store, now) = timed_queue_store(dir.path());
        let slot = slot_key(&[1; 32]);
        let key = "203.0.113.1";
        let first = add_queue(&store, key, b"first").unwrap();
        *lock(&now) += 60;
        for i in 1..MAILBOX_QUEUE_SLOT_ITEMS {
            add_queue(&store, key, &i.to_le_bytes()).unwrap();
        }
        *lock(&now) = first.expires_at;
        let cleanup = retire_queue_items(&store, slot);
        add_queue(&store, key, b"last").unwrap();

        store.fail(&io::Error::other("probe failed"));
        cleanup();
        *lock(&now) -= 60;
        store.retry();

        let listed = store.list(&slot, store.now()).unwrap();
        assert_eq!(listed.len(), MAILBOX_QUEUE_SLOT_ITEMS);
        assert!(!listed.contains(&first));
        assert!(lock(&store.index).retired.is_empty());
        assert!(!store.queue_path(&queue_file(&slot, &first.tag)).exists());
    }

    #[test]
    fn a_broken_queue_directory_fails_the_probe() {
        let dir = tempfile::TempDir::new().unwrap();
        let store = queue_store(dir.path(), |_| {});
        add_queue(&store, "203.0.113.1", b"body").unwrap();
        let queue = dir.path().join("queue");
        let aside = dir.path().join("queue-aside");
        fs::rename(&queue, &aside).unwrap();
        File::create(&queue).unwrap();
        assert!(store.check_usable().is_err());
        assert!(fs::read_dir(&store.tmp).unwrap().next().is_none());
        assert!(fs::read_dir(&store.items).unwrap().next().is_none());
        store.probe();
        assert!(!store.is_available());
        fs::remove_file(&queue).unwrap();
        fs::rename(&aside, &queue).unwrap();
        store.retry();
        assert!(store.is_available());
        assert_eq!(lock(&store.index).queue.items, 1);
    }

    #[test]
    fn a_full_volume_is_usable_only_if_all_directories_can_be_listed() {
        let dir = tempfile::TempDir::new().unwrap();
        let store = queue_store(dir.path(), |_| {});
        let full = || Err(io::Error::from(io::ErrorKind::StorageFull));
        store.check_probe(full()).unwrap();

        for dir in [&store.tmp, &store.items, &store.queue] {
            fs::remove_dir(dir).unwrap();
            assert_eq!(
                store.check_probe(full()).unwrap_err().kind(),
                io::ErrorKind::NotFound
            );
            File::create(dir).unwrap();
            assert_eq!(
                store.check_probe(full()).unwrap_err().kind(),
                io::ErrorKind::NotADirectory
            );
            fs::remove_file(dir).unwrap();
            fs::create_dir(dir).unwrap();
        }
    }

    #[test]
    fn queue_lifetimes_shorten_as_the_share_fills() {
        let dir = tempfile::TempDir::new().unwrap();
        // A share of 5 items.
        let store = queue_store(dir.path(), |config| {
            config.max_items = 10;
            config.queue_percent = 50;
        });
        let lifetime = |header: Header| header.expires_at - header.created_at;
        let week = 604_800;
        // Up to half of the share: the longest.
        for (n, body) in [b"0", b"1", b"2"].into_iter().enumerate() {
            let key = format!("203.0.{n}.1");
            assert_eq!(lifetime(add_queue(&store, &key, body).unwrap()), week);
        }
        // 3 of 5 held: a fifth of the way from a week to two days.
        let two_days = 172_800;
        let header = add_queue(&store, "203.0.3.1", b"3").unwrap();
        assert_eq!(lifetime(header), week - (week - two_days) / 5);
        // 4 of 5: three fifths of the way.
        let header = add_queue(&store, "203.0.4.1", b"4").unwrap();
        assert_eq!(lifetime(header), week - (week - two_days) * 3 / 5);

        // An item that asks for less keeps its own.
        let short = queue_store(dir.path(), |_| {});
        let key: IpAddr = "203.0.113.1".parse().unwrap();
        let reservation = short.reserve_queue(key, slot_key(&[2; 32]), 1).unwrap();
        let (reservation, temp, header) = upload_queue(reservation, b"x");
        let Ok(header) = short.commit_queue(reservation, temp, header, 600) else {
            panic!("the commit failed");
        };
        assert_eq!(lifetime(header), 600);
    }

    #[test]
    fn queue_items_live_at_least_the_floor() {
        let dir = tempfile::TempDir::new().unwrap();
        let hour = queue_store(dir.path(), |config| config.ttl_seconds = 3_600);
        assert_eq!(hour.queue_max_ttl(), 172_800);
        let month = queue_store(dir.path(), |config| config.ttl_seconds = 2_592_000);
        assert_eq!(month.queue_max_ttl(), 2_592_000);
        let floor = queue_store(dir.path(), |config| {
            config.ttl_seconds = 3_600;
            config.queue_min_ttl_seconds = 7_200;
        });
        assert_eq!(floor.queue_max_ttl(), 7_200);
    }

    #[test]
    fn queue_lifetimes_shorten_to_the_configured_floor() {
        let dir = tempfile::TempDir::new().unwrap();
        // A share of 5 items, falling to a day.
        let store = queue_store(dir.path(), |config| {
            config.max_items = 10;
            config.queue_percent = 50;
            config.queue_min_ttl_seconds = 86_400;
        });
        let lifetime = |header: Header| header.expires_at - header.created_at;
        let (week, day) = (604_800, 86_400);
        for (n, body) in [b"0", b"1", b"2"].into_iter().enumerate() {
            let key = format!("203.0.{n}.1");
            assert_eq!(lifetime(add_queue(&store, &key, body).unwrap()), week);
        }
        // 3 of 5 held: a fifth of the way from a week to a day.
        let header = add_queue(&store, "203.0.3.1", b"3").unwrap();
        assert_eq!(lifetime(header), week - (week - day) / 5);
    }

    #[test]
    fn replacing_an_item_moves_its_use_to_the_new_owner() {
        let mut index = Index::new(u64::MAX, usize::MAX);
        let a: IpAddr = "203.0.113.1".parse().unwrap();
        let b: IpAddr = "2001:db8:1:2::".parse().unwrap();
        index.insert(file(1), header(Kind::State, 1, 100), Some(a));
        assert_eq!(
            index.keys.get(a),
            Usage {
                bytes: 100,
                items: 1
            }
        );
        index.insert(file(1), header(Kind::Blob, 2, 40), Some(b));
        assert_eq!(index.keys.get(a), Usage::default());
        assert_eq!(index.keys.0.len(), 1);
        assert_eq!(
            index.keys.get(b),
            Usage {
                bytes: 40,
                items: 1
            }
        );
        assert_eq!(
            index.networks.get(quota_network_of(b, false).unwrap()),
            Usage {
                bytes: 40,
                items: 1
            }
        );
        assert_eq!(
            index.per_kind,
            [
                Usage::default(),
                Usage {
                    bytes: 40,
                    items: 1
                }
            ]
        );
        index.remove(&file(1));
        assert!(index.keys.0.is_empty() && index.networks.0.is_empty());
    }
}
