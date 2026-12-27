use super::REGISTER_STATUS_UNSUPPORTED_PLATFORM;
use crate::ffi::HotKeyPressedCallback;

pub(crate) fn register(_key_code: u32, _modifiers: u32, _callback: HotKeyPressedCallback) -> i32 {
    REGISTER_STATUS_UNSUPPORTED_PLATFORM
}

pub(crate) fn unregister(_id: i32) -> bool {
    false
}
