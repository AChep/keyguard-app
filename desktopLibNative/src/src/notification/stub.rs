use std::ffi::c_char;
use std::ffi::c_int;

pub(crate) fn post(_id: c_int, _title: *const c_char, _text: *const c_char) -> c_int {
    0
}
