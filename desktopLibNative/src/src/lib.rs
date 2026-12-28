#![allow(non_snake_case)]

mod accent;
mod autotype;
mod biometrics;
mod drag;
#[cfg(any(target_os = "macos", windows))]
mod drag_jni;
#[cfg(windows)]
mod error_reporting;
mod ffi;
#[cfg(target_os = "macos")]
mod file_promise;
mod hotkey;
mod keyboard;
mod keychain;
mod notification;
#[cfg(windows)]
mod package_identity;
mod power;
mod virtual_file;
#[cfg(target_os = "linux")]
mod x11;

use ffi::{
    AutoTypeActiveCallback, BiometricsResultCallback, BiometricsVerifyCallback,
    HotKeyPressedCallback, PowerEventCallback,
};
use std::ffi::c_char;
use std::ffi::c_int;
use std::ffi::c_void;
use std::ptr;

#[cfg(target_os = "linux")]
#[cfg_attr(not(test), no_mangle)]
pub extern "C" fn disableLinuxProcessDumps() {
    ffi::with_ffi_boundary("disableLinuxProcessDumps", (), || {
        // SAFETY: PR_SET_DUMPABLE takes an integer flag and no pointers.
        match unsafe { libc::prctl(libc::PR_SET_DUMPABLE, 0_usize, 0_usize, 0_usize, 0_usize) } {
            0 => Ok(()),
            _ => Err(std::io::Error::last_os_error().to_string()),
        }
    })
}

#[cfg_attr(not(test), no_mangle)]
pub extern "C" fn autoTypeCaptureTarget() -> u64 {
    ffi::with_ffi_boundary("autoTypeCaptureTarget", 0, || Ok(autotype::capture()))
}

#[cfg_attr(not(test), no_mangle)]
/// Returns whether input may be sent. Prompts for access if the platform requires it.
pub extern "C" fn autoTypePermission() -> bool {
    ffi::with_ffi_boundary("autoTypePermission", false, || Ok(autotype::permission()))
}

#[cfg_attr(not(test), no_mangle)]
/// Types login fields into a previously captured destination using a delay
/// multiplier of 1 (Fast), 2 (Normal), or 4 (Slow). Returns a non-sensitive status code.
/// Fields that are not valid UTF-8 are rejected as invalid text.
///
/// # Safety
/// Both fields must be readable, NUL-terminated strings for the entire call.
/// The callback must remain callable for the entire synchronous operation.
pub unsafe extern "C" fn autoTypeLogin(
    target: u64,
    username: *const c_char,
    password: *const c_char,
    delay_multiplier: c_int,
    active: AutoTypeActiveCallback,
) -> c_int {
    let failed = autotype::Failure::InputFailed as c_int;
    ffi::with_redacted_ffi_boundary("autoTypeLogin", failed, || {
        let speed = autotype::Speed::try_from(delay_multiplier)?;
        let active = active.ok_or("Missing AutoType lifetime callback.")?;
        // SAFETY: The caller keeps both immutable, NUL-terminated buffers alive for this call.
        // Borrowing them never copies credentials into memory that is not cleared.
        let username = unsafe { ffi::require_cstr(username, "username") }?;
        // SAFETY: Same lifetime and readability contract as username.
        let password = unsafe { ffi::require_cstr(password, "password") }?;
        Ok(autotype::execute(target, username, password, speed, || {
            // SAFETY: The caller keeps the callback callable for this synchronous call.
            unsafe { active() != 0 }
        }))
    })
}

#[cfg_attr(not(test), no_mangle)]
pub extern "C" fn getSystemAccentColor() -> c_int {
    ffi::with_ffi_boundary("getSystemAccentColor", 0, || {
        Ok(accent::get_system_accent_color() as c_int)
    })
}

#[cfg_attr(not(test), no_mangle)]
/// Returns the language of the active keyboard layout, or null when unknown.
/// The caller releases a non-null result with `freePointer`.
pub extern "C" fn getKeyboardInputLanguage() -> *mut c_char {
    ffi::with_ffi_boundary("getKeyboardInputLanguage", ptr::null_mut(), || {
        Ok(keyboard::input_language()
            .map_or(ptr::null_mut(), |language| ffi::malloc_cstring(&language)))
    })
}

#[cfg_attr(not(test), no_mangle)]
pub extern "C" fn biometricsIsSupported() -> bool {
    ffi::with_ffi_boundary("biometricsIsSupported", false, || {
        Ok(biometrics::is_supported())
    })
}

#[cfg_attr(not(test), no_mangle)]
/// Asks the platform to verify the current user.
///
/// # Safety
///
/// If `title` is non-null, it must point to an immutable, readable,
/// NUL-terminated byte sequence for the duration of this call. A non-null
/// `callback` must remain callable until asynchronous verification completes.
pub unsafe extern "C" fn biometricsVerify(
    window_handle: i64,
    title: *const c_char,
    callback: BiometricsVerifyCallback,
) {
    ffi::with_ffi_boundary("biometricsVerify", (), || {
        // SAFETY: `biometricsVerify` requires its caller to provide a valid C
        // string for the duration of this call.
        let title = unsafe { ffi::require_string(title, "title") }?;
        biometrics::verify(window_handle, &title, callback);
        Ok(())
    });
}

#[cfg_attr(not(test), no_mangle)]
/// Prepares the platform for enrolling the biometric unlock credential and
/// reports a `BiometricsStatus` code to `callback`. On Linux this installs
/// the polkit policy and may show an administrator prompt; elsewhere it
/// reports success without prompting.
pub extern "C" fn biometricsPrepareEnrollment(callback: BiometricsVerifyCallback) {
    ffi::with_ffi_boundary("biometricsPrepareEnrollment", (), || {
        biometrics::prepare_enrollment(callback);
        Ok(())
    });
}

#[cfg_attr(not(test), no_mangle)]
pub extern "C" fn biometricsDeleteCredential() -> c_int {
    ffi::with_ffi_boundary("biometricsDeleteCredential", 0, || {
        Ok(c_int::from(biometrics::delete_credential()))
    })
}

#[cfg_attr(not(test), no_mangle)]
/// Wraps or unwraps a secret with the platform-protected biometric key.
///
/// `decrypt` must be `0` to wrap or `1` to unwrap. The callback is invoked
/// synchronously and must copy its borrowed result before returning.
///
/// # Safety
///
/// The caller must ensure that:
/// - a non-null `title` points to an immutable, readable, NUL-terminated byte
///   sequence for the duration of this call;
/// - a non-null `input` points to `input_len` initialized bytes that remain
///   immutable and readable for the duration of this call;
/// - a non-null `callback` remains callable for the duration of this call and
///   does not retain the borrowed result or error pointers;
/// - a non-zero `window_handle` identifies a live native window.
pub unsafe extern "C" fn biometricsTransformSecret(
    window_handle: i64,
    title: *const c_char,
    input: *const u8,
    input_len: u64,
    decrypt: c_int,
    callback: BiometricsResultCallback,
) -> c_int {
    ffi::with_ffi_boundary("biometricsTransformSecret", 0, || {
        let decrypt = ffi::bool_from_c_int(decrypt, "decrypt")?;
        let callback = callback.ok_or("callback pointer was null")?;
        // SAFETY: `biometricsTransformSecret` requires its caller to provide a
        // valid C string for the duration of this call.
        let title = unsafe { ffi::require_string(title, "title") }?;
        let input = ffi::require_non_null(input, "input")?;
        let input_len = usize::try_from(input_len)
            .map_err(|_| "input length did not fit in memory".to_owned())?;
        if input_len == 0 || input_len > 4096 {
            return Err("input length must be between 1 and 4096 bytes".to_owned());
        }

        // SAFETY: The exported FFI contract requires `input` to reference
        // `input_len` readable bytes for this synchronous call. The length
        // was bounded above and converted to usize before constructing the
        // borrowed slice.
        let input = unsafe { std::slice::from_raw_parts(input, input_len) };
        biometrics::transform_secret(window_handle, &title, input, decrypt, Some(callback));
        Ok(1)
    })
}

#[cfg_attr(not(test), no_mangle)]
pub extern "C" fn keychainAddPassword(id: *const c_char, password: *const c_char) -> bool {
    ffi::with_ffi_boundary("keychainAddPassword", false, || {
        let id = ffi::require_non_null(id, "id")?;
        let password = ffi::require_non_null(password, "password")?;
        Ok(keychain::add_password(id.cast(), password.cast()))
    })
}

#[cfg_attr(not(test), no_mangle)]
pub extern "C" fn keychainGetPassword(id: *const c_char) -> *mut c_char {
    ffi::with_ffi_boundary("keychainGetPassword", ptr::null_mut(), || {
        let id = ffi::require_non_null(id, "id")?;
        Ok(keychain::get_password(id.cast()))
    })
}

#[cfg_attr(not(test), no_mangle)]
pub extern "C" fn keychainDeletePassword(id: *const c_char) -> bool {
    ffi::with_ffi_boundary("keychainDeletePassword", false, || {
        let id = ffi::require_non_null(id, "id")?;
        Ok(keychain::delete_password(id.cast()))
    })
}

#[cfg_attr(not(test), no_mangle)]
pub extern "C" fn keychainContainsPassword(id: *const c_char) -> bool {
    ffi::with_ffi_boundary("keychainContainsPassword", false, || {
        let id = ffi::require_non_null(id, "id")?;
        Ok(keychain::contains_password(id.cast()))
    })
}

#[cfg_attr(not(test), no_mangle)]
pub extern "C" fn postNotification(id: c_int, title: *const c_char, text: *const c_char) -> c_int {
    ffi::with_ffi_boundary("postNotification", 0, || {
        let title = ffi::require_non_null(title, "title")?;
        let text = ffi::require_non_null(text, "text")?;
        Ok(notification::post(id, title.cast(), text.cast()))
    })
}

#[cfg_attr(not(test), no_mangle)]
pub extern "C" fn registerNativeGlobalHotKey(
    native_key_code: c_int,
    native_modifiers: c_int,
    callback: HotKeyPressedCallback,
) -> c_int {
    ffi::with_ffi_boundary(
        "registerNativeGlobalHotKey",
        hotkey::REGISTER_STATUS_INTERNAL_ERROR,
        || {
            let callback = callback.ok_or("callback pointer was null")?;
            Ok(hotkey::register(
                native_key_code as u32,
                native_modifiers as u32,
                Some(callback),
            ) as c_int)
        },
    )
}

#[cfg_attr(not(test), no_mangle)]
pub extern "C" fn unregisterNativeGlobalHotKey(id: c_int) -> bool {
    ffi::with_ffi_boundary("unregisterNativeGlobalHotKey", false, || {
        Ok(hotkey::unregister(id))
    })
}

/// Registers synchronous power notifications. Returns a positive registration ID,
/// `REGISTER_STATUS_UNSUPPORTED_PLATFORM`, or `REGISTER_STATUS_INTERNAL_ERROR`.
///
/// # Safety
/// A non-null callback must remain callable until successful unregistration. It
/// must not unwind, unregister itself, or wait for work on a UI/notification thread.
#[cfg_attr(not(test), no_mangle)]
pub unsafe extern "C" fn registerNativePowerEvents(callback: PowerEventCallback) -> c_int {
    ffi::with_ffi_boundary(
        "registerNativePowerEvents",
        ffi::REGISTER_STATUS_INTERNAL_ERROR,
        || {
            let callback = callback.ok_or("callback pointer was null")?;
            Ok(power::register(Some(callback)))
        },
    )
}

#[cfg_attr(not(test), no_mangle)]
pub extern "C" fn unregisterNativePowerEvents(id: c_int) -> bool {
    ffi::with_ffi_boundary("unregisterNativePowerEvents", false, || {
        Ok(power::unregister(id))
    })
}

#[cfg_attr(not(test), no_mangle)]
pub extern "C" fn freePointer(ptr: *mut c_void) {
    if ptr.is_null() {
        return;
    }

    ffi::with_ffi_boundary("freePointer", (), || {
        ffi::free_ptr(ptr);
        Ok(())
    });
}

#[cfg(test)]
mod tests {
    use super::{biometricsTransformSecret, registerNativeGlobalHotKey};
    use crate::hotkey::REGISTER_STATUS_INTERNAL_ERROR;
    use std::ffi::c_char;
    use std::sync::atomic::{AtomicBool, Ordering};

    static TRANSFORMED: AtomicBool = AtomicBool::new(false);

    extern "C" fn on_transformed(_: i32, _: *const u8, _: u64, _: *const c_char) {
        TRANSFORMED.store(true, Ordering::SeqCst);
    }

    #[test]
    fn biometrics_transform_rejects_noncanonical_boolean_and_input_length() {
        let input = [0_u8; 4097];
        for (decrypt, input_len) in [(-1, 1), (2, 1), (0, 0), (0, 4097)] {
            // SAFETY: The title and the input outlive the call, the input backs
            // `input_len` bytes, and the callback keeps no pointer.
            let result = unsafe {
                biometricsTransformSecret(
                    0,
                    c"title".as_ptr(),
                    input.as_ptr(),
                    input_len,
                    decrypt,
                    Some(on_transformed),
                )
            };
            assert_eq!(0, result, "decrypt {decrypt}, {input_len} bytes");
            assert!(!TRANSFORMED.load(Ordering::SeqCst));
        }
    }

    #[test]
    fn register_native_global_hotkey_rejects_null_callback() {
        let result = registerNativeGlobalHotKey(49, 0, None);
        assert_eq!(REGISTER_STATUS_INTERNAL_ERROR, result);
    }
}
