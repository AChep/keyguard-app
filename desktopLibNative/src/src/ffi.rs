use std::ffi::{c_char, c_int, c_void, CStr, CString};
use std::panic::UnwindSafe;
use std::ptr;

pub(crate) type BiometricsVerifyCallback = Option<extern "C" fn(i32, *const c_char)>;
pub(crate) type BiometricsResultCallback =
    Option<extern "C" fn(i32, *const u8, u64, *const c_char)>;
pub(crate) type HotKeyPressedCallback = Option<unsafe extern "C" fn(i32)>;
pub(crate) type PowerEventCallback = Option<unsafe extern "C" fn(i32)>;
pub(crate) type AutoTypeActiveCallback = Option<unsafe extern "C" fn() -> c_int>;

/// Registration status codes shared by every native registration export.
/// Mirrors the JVM bridge contract and the ObjC shim.
#[allow(dead_code)]
pub(crate) const REGISTER_STATUS_UNSUPPORTED_PLATFORM: i32 = -1;
pub(crate) const REGISTER_STATUS_INTERNAL_ERROR: i32 = -5;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum FailureLogDetail {
    Full,
    Redacted,
}

/// Borrows a required C string without copying it.
///
/// # Safety
///
/// If `ptr` is non-null, it must point to an immutable, readable,
/// NUL-terminated byte sequence contained in one allocation and remain valid
/// for the returned lifetime.
pub(crate) unsafe fn require_cstr<'a>(ptr: *const c_char, label: &str) -> Result<&'a CStr, String> {
    let ptr = require_non_null(ptr, label)?;
    // SAFETY: The caller guarantees the `CStr::from_ptr` requirements above.
    Ok(unsafe { CStr::from_ptr(ptr) })
}

/// Copies a required C string into a Rust string.
///
/// # Safety
///
/// Same as [require_cstr], for the duration of this call.
pub(crate) unsafe fn require_string(ptr: *const c_char, label: &str) -> Result<String, String> {
    // SAFETY: The caller upholds the `require_cstr` contract for this call.
    Ok(unsafe { require_cstr(ptr, label) }?
        .to_string_lossy()
        .into_owned())
}

/// Converts an optional message into a C string, dropping messages that
/// cannot be represented. Pair with [optional_cstring_ptr].
pub(crate) fn optional_cstring(value: Option<&str>) -> Option<CString> {
    value.and_then(|value| CString::new(value).ok())
}

/// Borrows a pointer for a callback; null when there is no message.
pub(crate) fn optional_cstring_ptr(value: &Option<CString>) -> *const c_char {
    value.as_ref().map_or(ptr::null(), |value| value.as_ptr())
}

pub(crate) fn require_non_null<T>(ptr: *const T, label: &str) -> Result<*const T, String> {
    if ptr.is_null() {
        return Err(format!("{label} pointer was null"));
    }

    Ok(ptr)
}

pub(crate) fn bool_from_c_int(value: c_int, label: &str) -> Result<bool, String> {
    match value {
        0 => Ok(false),
        1 => Ok(true),
        _ => Err(format!("{label} must be either 0 or 1")),
    }
}

pub(crate) fn with_ffi_boundary<T>(
    name: &str,
    default: T,
    block: impl FnOnce() -> Result<T, String> + UnwindSafe,
) -> T {
    with_ffi_boundary_with_detail(name, default, FailureLogDetail::Full, block)
}

pub(crate) fn with_redacted_ffi_boundary<T>(
    name: &str,
    default: T,
    block: impl FnOnce() -> Result<T, String> + UnwindSafe,
) -> T {
    with_ffi_boundary_with_detail(name, default, FailureLogDetail::Redacted, block)
}

fn with_ffi_boundary_with_detail<T>(
    name: &str,
    default: T,
    detail: FailureLogDetail,
    block: impl FnOnce() -> Result<T, String> + UnwindSafe,
) -> T {
    match std::panic::catch_unwind(block) {
        Ok(Ok(value)) => value,
        Ok(Err(message)) => {
            eprintln!("{}", format_failure_log(name, &message, detail));
            default
        }
        Err(_) => {
            eprintln!("keyguard-lib::{name} panicked");
            default
        }
    }
}

fn format_failure_log(name: &str, message: &str, detail: FailureLogDetail) -> String {
    match detail {
        FailureLogDetail::Full => format!("keyguard-lib::{name} failed: {message}"),
        FailureLogDetail::Redacted => format!("keyguard-lib::{name} failed"),
    }
}

/// Copies a string into a C allocation that the caller releases with
/// `freePointer`. Null when the string contains NUL or allocation fails.
pub(crate) fn malloc_cstring(value: &str) -> *mut c_char {
    let Ok(value) = CString::new(value) else {
        return ptr::null_mut();
    };
    let bytes = value.as_bytes_with_nul();
    // SAFETY: malloc has no preconditions; the result is checked for null below.
    let allocation = unsafe { libc::malloc(bytes.len()) }.cast::<c_char>();
    if !allocation.is_null() {
        // SAFETY: The fresh allocation holds bytes.len() writable bytes and
        // cannot overlap the source, which bytes.len() readable bytes back.
        unsafe { ptr::copy_nonoverlapping(bytes.as_ptr().cast(), allocation, bytes.len()) };
    }
    allocation
}

pub(crate) fn free_ptr(ptr: *mut c_void) {
    // SAFETY: The exported freePointer contract only accepts pointers returned
    // by this library's C-allocated string getters (or null, which free also
    // accepts), so the allocation belongs to the C allocator exactly once.
    unsafe {
        libc::free(ptr);
    }
}

#[cfg(test)]
mod tests {
    use super::{
        bool_from_c_int, format_failure_log, free_ptr, malloc_cstring, optional_cstring,
        optional_cstring_ptr, require_non_null, require_string, with_redacted_ffi_boundary,
        FailureLogDetail,
    };
    use std::ffi::{CStr, CString};
    use std::process::Command;

    #[test]
    fn require_non_null_rejects_null() {
        let result = require_non_null::<u8>(std::ptr::null(), "payload");
        assert_eq!(result.unwrap_err(), "payload pointer was null");
    }

    #[test]
    fn require_string_reads_utf8_string() {
        let value = CString::new("hello").unwrap();
        // SAFETY: `value` is an immutable, readable, NUL-terminated C string
        // that remains alive for the duration of the conversion.
        let result = unsafe { require_string(value.as_ptr(), "payload") }.unwrap();
        assert_eq!(result, "hello");
    }

    #[test]
    fn c_int_boolean_conversion_accepts_only_canonical_values() {
        assert!(!bool_from_c_int(0, "value").unwrap());
        assert!(bool_from_c_int(1, "value").unwrap());
        assert_eq!(
            bool_from_c_int(-1, "value").unwrap_err(),
            "value must be either 0 or 1",
        );
    }

    #[test]
    fn optional_cstring_is_null_when_absent_or_invalid() {
        assert!(optional_cstring_ptr(&optional_cstring(None)).is_null());
        assert!(optional_cstring_ptr(&optional_cstring(Some("a\0b"))).is_null());
        assert!(!optional_cstring_ptr(&optional_cstring(Some("ok"))).is_null());
    }

    #[test]
    fn free_ptr_releases_c_allocation() {
        // SAFETY: Request a nonzero C allocation, check it below, and release
        // it exactly once without reading its uninitialized contents.
        let allocation = unsafe { libc::malloc(1) };
        assert!(!allocation.is_null());

        free_ptr(allocation);
    }

    #[test]
    fn malloc_cstring_copies_string_for_free_ptr() {
        let value = malloc_cstring("ru-RU");
        assert!(!value.is_null());
        // SAFETY: malloc_cstring returned a live, NUL-terminated copy that is
        // released only after this borrow ends.
        let copied = unsafe { CStr::from_ptr(value) }
            .to_str()
            .unwrap()
            .to_owned();
        free_ptr(value.cast());
        assert_eq!(copied, "ru-RU");
    }

    #[test]
    fn malloc_cstring_rejects_interior_nul() {
        assert!(malloc_cstring("a\0b").is_null());
    }

    #[test]
    fn format_failure_log_includes_message_by_default() {
        let formatted = format_failure_log("autoType", "secret payload", FailureLogDetail::Full);
        assert_eq!(formatted, "keyguard-lib::autoType failed: secret payload");
    }

    #[test]
    fn redacted_boundary_keeps_messages_out_of_the_log() {
        // The log is the stderr of the process, so read it from a child.
        const CHILD: &str = "KEYGUARD_TEST_REDACTED_BOUNDARY";
        if std::env::var_os(CHILD).is_some() {
            with_redacted_ffi_boundary("autoType", (), || Err("secret payload".to_owned()));
            // SAFETY: The export rejects the missing callback before it reads a field.
            unsafe { crate::autoTypeLogin(0, std::ptr::null(), std::ptr::null(), 1, None) };
            return;
        }
        let child = Command::new(std::env::current_exe().unwrap())
            .args([
                "--exact",
                "ffi::tests::redacted_boundary_keeps_messages_out_of_the_log",
                "--nocapture",
            ])
            .env(CHILD, "1")
            .output()
            .unwrap();
        let log = String::from_utf8_lossy(&child.stderr);
        assert!(child.status.success(), "{log}");
        let failures: Vec<_> = log
            .lines()
            .filter(|line| line.starts_with("keyguard-lib::"))
            .collect();
        assert_eq!(
            failures,
            [
                "keyguard-lib::autoType failed",
                "keyguard-lib::autoTypeLogin failed",
            ]
        );
        assert!(!log.contains("secret payload"), "{log}");
    }
}
