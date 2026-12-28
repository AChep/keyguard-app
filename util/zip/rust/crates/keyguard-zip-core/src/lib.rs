//! Native ZIP archive reading and writing shared by the Keyguard C bridge.
//!
//! Handle-based streaming API: `open`, then `begin_entry` / `write` /
//! `end_entry` per file, then `finish` or `abort`. The reader mirrors it with
//! `reader_open`, `reader_next_entry` / `reader_read`, `reader_close`. Every
//! failure is an already-packed `i64`; no path, entry name, or password ever
//! travels back out. The panic boundary belongs to each bridge, not here.

pub mod error;
pub mod memory_reader;
pub mod reader;
pub mod registry;
pub mod writer;

pub use error::{
    BRIDGE_ERROR_ARCHIVE, BRIDGE_ERROR_BUFFER_TOO_SMALL, BRIDGE_ERROR_INTERNAL,
    BRIDGE_ERROR_INVALID_ARGUMENT, BRIDGE_ERROR_INVALID_HANDLE, BRIDGE_ERROR_INVALID_STATE,
    BRIDGE_ERROR_NAME_TOO_LONG, BRIDGE_ERROR_PANIC, BRIDGE_ERROR_UNSUPPORTED_ENTRY,
    BRIDGE_ERROR_WRONG_PASSWORD, BridgeError, ErrorDomain, FailureKind, Operation,
    pack_archive_error, pack_bridge_error, pack_bridge_internal, pack_bridge_invalid_argument,
    pack_bridge_invalid_handle, pack_bridge_panic, pack_failure, pack_io_error, pack_zip_error,
};
pub use reader::ArchiveReader;
pub use writer::ArchiveWriter;

/// Version of the direct native function ABI.
pub const ABI_VERSION: u32 = 2;

/// Largest accepted entry name, in UTF-8 bytes (the customary path budget,
/// not ZIP's 16-bit limit).
pub const MAX_ENTRY_NAME_BYTES: usize = 4096;

/// Largest accepted destination path, in UTF-8 bytes.
pub const MAX_PATH_BYTES: usize = 4096;

/// Largest accepted in-memory archive, in bytes.
pub const MAX_MEMORY_ARCHIVE_BYTES: usize = 8 * 1024 * 1024;

/// Creates or truncates an archive at `path` and returns its handle.
///
/// `password` selects AES-256 (WinZip AE-2) for every entry; `None` writes an
/// unencrypted archive.
///
/// # Errors
///
/// Returns a packed [`Operation::Open`] failure.
pub fn open(path: &str, password: Option<&str>) -> Result<u64, i64> {
    let writer = ArchiveWriter::open(path, password)?;
    registry::insert_writer(writer)
}

/// Starts an entry named `name` in the archive behind `handle`.
///
/// # Errors
///
/// Returns a packed bridge or [`Operation::BeginEntry`] failure.
pub fn begin_entry(handle: u64, name: &str) -> Result<(), i64> {
    registry::with_writer_mut(handle, |writer| writer.begin_entry(name))
}

/// Appends `bytes` to the open entry of the archive behind `handle`.
///
/// # Errors
///
/// Returns a packed bridge or [`Operation::Write`] failure.
pub fn write(handle: u64, bytes: &[u8]) -> Result<(), i64> {
    registry::with_writer_mut(handle, |writer| writer.write(bytes))
}

/// Closes the open entry of the archive behind `handle`.
///
/// # Errors
///
/// Returns a packed bridge failure.
pub fn end_entry(handle: u64) -> Result<(), i64> {
    registry::with_writer_mut(handle, |writer| writer.end_entry())
}

/// Completes the archive behind `handle` and flushes it to stable storage.
/// The handle is consumed whatever the outcome.
///
/// # Errors
///
/// Returns a packed bridge or [`Operation::Finish`] failure.
pub fn finish(handle: u64) -> Result<(), i64> {
    registry::take_writer(handle)?.finish()
}

/// Discards the archive behind `handle` and removes its file. The handle is
/// consumed whatever the outcome.
///
/// # Errors
///
/// Returns a packed bridge or [`Operation::Abort`] failure.
pub fn abort(handle: u64) -> Result<(), i64> {
    registry::take_writer(handle)?.abort()
}

/// Opens the existing archive at `path` for reading and returns its handle.
///
/// # Errors
///
/// Returns a packed [`Operation::ReaderOpen`] failure.
pub fn reader_open(path: &str, password: Option<&str>) -> Result<u64, i64> {
    let reader = ArchiveReader::open(path, password)?;
    registry::insert_reader(reader)
}

/// Advances the reader behind `handle` to its next entry, copying the name
/// into `name_buf`. Returns the name's byte length, or [`None`] at the end.
///
/// # Errors
///
/// Returns a packed bridge or [`Operation::NextEntry`] failure.
pub fn reader_next_entry(handle: u64, name_buf: &mut [u8]) -> Result<Option<usize>, i64> {
    registry::with_reader_mut(handle, |reader| reader.next_entry(name_buf))
}

/// Reads up to `buf.len()` bytes of the reader's current entry.
///
/// # Errors
///
/// Returns a packed bridge or [`Operation::Read`] failure.
pub fn reader_read(handle: u64, buf: &mut [u8]) -> Result<usize, i64> {
    registry::with_reader_mut(handle, |reader| reader.read(buf))
}

/// Closes the reader behind `handle`, leaving the file in place. The handle
/// is consumed whatever the outcome.
///
/// # Errors
///
/// Returns a packed [`BridgeError::InvalidHandle`].
pub fn reader_close(handle: u64) -> Result<(), i64> {
    registry::take_reader(handle)?.close()
}

#[cfg(test)]
mod tests {
    use std::{fs, path::PathBuf};

    use super::*;

    fn temp_path(label: &str) -> PathBuf {
        use std::sync::atomic::{AtomicU64, Ordering};

        static COUNTER: AtomicU64 = AtomicU64::new(0);
        std::env::temp_dir().join(format!(
            "keyguard-zip-lib-{}-{}-{}.zip",
            label,
            std::process::id(),
            COUNTER.fetch_add(1, Ordering::Relaxed),
        ))
    }

    #[test]
    fn every_call_on_an_unknown_handle_is_an_invalid_handle() {
        let unknown = u64::MAX;
        let expected = pack_bridge_invalid_handle();
        assert_eq!(begin_entry(unknown, "a.txt"), Err(expected));
        assert_eq!(write(unknown, b"a"), Err(expected));
        assert_eq!(end_entry(unknown), Err(expected));
        assert_eq!(finish(unknown), Err(expected));
        assert_eq!(abort(unknown), Err(expected));
        assert_eq!(reader_next_entry(unknown, &mut [0_u8; 64]), Err(expected));
        assert_eq!(reader_read(unknown, &mut [0_u8; 64]), Err(expected));
        assert_eq!(reader_close(unknown), Err(expected));
    }

    #[test]
    fn close_consumes_the_reader_handle() {
        let path = temp_path("reader-consume");
        let target = path.to_str().expect("UTF-8 path");
        let handle = open(target, None).expect("open must succeed");
        finish(handle).expect("finish must succeed");

        let reader = reader_open(target, None).expect("the archive must open");
        reader_close(reader).expect("close must succeed");
        let expected = pack_bridge_invalid_handle();
        assert_eq!(reader_close(reader), Err(expected));
        assert_eq!(reader_read(reader, &mut [0_u8; 8]), Err(expected));
        assert_eq!(reader_next_entry(reader, &mut [0_u8; 8]), Err(expected));
        fs::remove_file(&path).expect("cleanup must succeed");
    }

    #[test]
    fn a_writer_handle_is_never_mistaken_for_a_reader_handle() {
        let path = temp_path("kinds");
        let target = path.to_str().expect("UTF-8 path");
        let writer = open(target, None).expect("open must succeed");
        finish(writer).expect("finish must succeed");

        let writer = open(&format!("{target}.2"), None).expect("open must succeed");
        let reader = reader_open(target, None).expect("the archive must open");
        // Both kinds count from 1: only the tag, above bit 59, tells them apart.
        assert_ne!(writer >> 60, reader >> 60, "the kinds must not share a tag");
        let expected = pack_bridge_invalid_handle();

        assert_eq!(reader_read(writer, &mut [0_u8; 8]), Err(expected));
        assert_eq!(reader_next_entry(writer, &mut [0_u8; 8]), Err(expected));
        assert_eq!(reader_close(writer), Err(expected));
        assert_eq!(begin_entry(reader, "a.txt"), Err(expected));
        assert_eq!(write(reader, b"a"), Err(expected));
        assert_eq!(end_entry(reader), Err(expected));
        assert_eq!(finish(reader), Err(expected));
        assert_eq!(abort(reader), Err(expected));

        // Neither handle was consumed by the rejected calls.
        reader_close(reader).expect("close must succeed");
        abort(writer).expect("abort must succeed");
        fs::remove_file(&path).expect("cleanup must succeed");
    }

    #[test]
    fn finish_and_abort_consume_the_handle() {
        let path = temp_path("consume");
        let handle = open(path.to_str().expect("UTF-8 path"), None).expect("open must succeed");
        finish(handle).expect("finish must succeed");
        assert_eq!(finish(handle), Err(pack_bridge_invalid_handle()));
        assert_eq!(abort(handle), Err(pack_bridge_invalid_handle()));
        fs::remove_file(&path).expect("cleanup must succeed");

        let path = temp_path("consume-abort");
        let handle = open(path.to_str().expect("UTF-8 path"), None).expect("open must succeed");
        abort(handle).expect("abort must succeed");
        assert!(!path.exists(), "abort must remove the file");
        assert_eq!(abort(handle), Err(pack_bridge_invalid_handle()));
    }

    /// A panic mid-write poisons the handle; the session table then drops the
    /// writer instead of returning it to abort, and the drop must still
    /// remove the partial archive.
    #[test]
    fn a_panicked_write_leaves_no_partial_archive() {
        let path = temp_path("panic");
        let handle = open(path.to_str().expect("UTF-8 path"), None).expect("open must succeed");
        begin_entry(handle, "partial.bin").expect("begin must succeed");
        write(handle, &[0_u8; 1024]).expect("write must succeed");

        let panicked = std::panic::catch_unwind(|| {
            registry::with_writer_mut(handle, |_| -> Result<(), i64> {
                panic!("simulated failure")
            })
        });
        assert!(panicked.is_err());

        assert_eq!(abort(handle), Err(pack_bridge_error(BridgeError::Panic)));
        assert!(!path.exists(), "the partial archive must be removed");
    }
}
