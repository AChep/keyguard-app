//! The redacting hook is process-wide, so it gets its own test binary.

use std::process::Command;

use keyguard_ffi::{BRIDGE_PANIC, PanicHook, contained};

const CHILD_ENV: &str = "KEYGUARD_FFI_REDACTING_HOOK_TEST_CHILD";
const PAYLOAD: &str = "panic-payload-7f3a";
const CONTAINED: &str = "every panic was contained";

#[test]
fn repeated_panics_stay_contained_behind_the_redacting_hook() {
    if std::env::var_os(CHILD_ENV).is_none() {
        let output = Command::new(std::env::current_exe().unwrap())
            .args([
                "--exact",
                "repeated_panics_stay_contained_behind_the_redacting_hook",
                "--nocapture",
            ])
            .env(CHILD_ENV, "1")
            .output()
            .unwrap();
        let printed = [output.stdout, output.stderr].concat();
        let printed = String::from_utf8_lossy(&printed);
        assert!(output.status.success(), "{printed}");
        assert!(printed.contains(CONTAINED), "{printed}");
        assert!(!printed.contains(PAYLOAD), "{printed}");
        return;
    }

    for _ in 0..2 {
        assert_eq!(
            contained(PanicHook::Redact, || -> i64 { panic!("{PAYLOAD}") }),
            Err(BRIDGE_PANIC),
        );
    }
    assert_eq!(contained(PanicHook::Redact, || 7), Ok(7));
    println!("{CONTAINED}");
}
