use std::ffi::c_char;
use std::ptr;

pub(crate) fn add_password(_id: *const c_char, _password: *const c_char) -> bool {
    false
}

pub(crate) fn get_password(_id: *const c_char) -> *mut c_char {
    ptr::null_mut()
}

pub(crate) fn delete_password(_id: *const c_char) -> bool {
    false
}

pub(crate) fn contains_password(_id: *const c_char) -> bool {
    false
}
