//! The connector in the Flatpak sandbox of a browser, which usually reaches
//! the agent only through the socket next to itself.
use keyguard_cli_protocol::browser::Channel;
use std::path::{Path, PathBuf};

/// Where Flatpak mounts the app that a sandbox runs. Keyguard's own Flatpak
/// starts its bundled connector from there, for the browsers outside of
/// sandboxes, and a browser's sandbox never has a copy there.
const FLATPAK_APP: &str = "/app";

/// The agent's socket for the connector at `executable` while it runs in a
/// Flatpak sandbox, as `sandboxed` tells, and the connector's channel: the
/// socket of that channel next to it, as the copy's file name tells. The
/// sandbox sees only some of the user's files, so the agent listens next to
/// each copy it serves. Elsewhere, and for the bundled connector in
/// Keyguard's own sandbox, the connector finds the agent as the CLI does.
///
/// The browser's app ID does not matter: whatever can write to the folder of
/// the copy can replace the copy too, and the extension reaches the app end
/// to end, so the socket only routes the frames.
fn flatpak_browser_socket(executable: &Path, sandboxed: bool) -> Option<(PathBuf, Channel)> {
    if !sandboxed || executable.starts_with(FLATPAK_APP) {
        return None;
    }
    let channel = Channel::of_copy(executable.file_name()?)?;
    Some((executable.with_file_name(channel.host_socket()), channel))
}

/// [`flatpak_browser_socket`] for this process.
#[cfg(target_os = "linux")]
pub(crate) fn current_flatpak_browser_socket() -> Option<(PathBuf, Channel)> {
    // Only Flatpak's sandboxes have it, and only Flatpak writes it.
    let sandboxed = Path::new("/.flatpak-info").exists();
    let executable = std::env::current_exe().ok()?;
    flatpak_browser_socket(&executable, sandboxed)
}

#[cfg(test)]
mod tests {
    use super::*;
    use keyguard_cli_protocol::browser::flatpak;

    /// The release channel's copy, and its socket.
    const COPY: &str = Channel::Production.host_copy();
    const SOCKET: &str = Channel::Production.host_socket();

    #[test]
    fn a_copy_in_a_sandbox_uses_the_socket_next_to_it() {
        let home = Path::new("/home/me");
        let firefox = flatpak::FIREFOX.manifests(home);
        assert_eq!(
            flatpak_browser_socket(&firefox.join(COPY), true),
            Some((firefox.join(SOCKET), Channel::Production))
        );
        // The copy of a development build finds its own agent.
        assert_eq!(
            flatpak_browser_socket(&firefox.join("keyguard-browser-host-dev"), true),
            Some((firefox.join("keyguard-browser-host-dev.sock"), Channel::Dev))
        );
        // Whichever folder the copy is in, and whichever browser runs it:
        // a fork of Firefox that reads Firefox's folder, or a browser that
        // Keyguard has no folder for.
        for folder in [
            flatpak::CHROME.manifests(home),
            home.join(".var/app/app.zen_browser.zen/.mozilla/native-messaging-hosts"),
        ] {
            assert_eq!(
                flatpak_browser_socket(&folder.join(COPY), true),
                Some((folder.join(SOCKET), Channel::Production))
            );
        }
    }

    #[test]
    fn other_connectors_find_the_agent_as_the_cli_does() {
        let firefox = flatpak::FIREFOX.manifests(Path::new("/home/me"));
        for (executable, sandboxed) in [
            // Outside a sandbox, such as the AppImage's copy.
            (firefox.join(COPY), false),
            (
                PathBuf::from("/home/me/.local/share/keyguard").join(COPY),
                false,
            ),
            // The bundled connector in Keyguard's own sandbox, which has the
            // file name of the release channel's copy.
            (PathBuf::from("/app/bin").join(COPY), true),
            (PathBuf::from("/app/bin/keyguard-browser-host-dev"), true),
            // Not a copy.
            (firefox.join("other-host"), true),
            (firefox.join(SOCKET), true),
            (PathBuf::from("/"), true),
        ] {
            assert_eq!(
                flatpak_browser_socket(&executable, sandboxed),
                None,
                "{executable:?} {sandboxed}"
            );
        }
        // `/app` is a whole name.
        assert_eq!(
            flatpak_browser_socket(&Path::new("/application").join(COPY), true),
            Some((Path::new("/application").join(SOCKET), Channel::Production))
        );
    }
}
