//! The stream of a browser extension. Its connector, `keyguard-browser-host`,
//! opens one with a `browser` frame. Once the agent answers `{"ok":true}`, the
//! connection carries opaque frames of at most
//! [`BROWSER_MAX_FRAME`](crate::frame::BROWSER_MAX_FRAME) bytes in both
//! directions, until either side closes it.
use crate::errors::{
    INTEGRATION_DISABLED, TOO_MANY_SESSIONS, UNSUPPORTED_COMMAND, UNVERIFIED_HOST, UPDATE_REQUIRED,
};
use anyhow::{Result, ensure};
use serde::{Deserialize, Serialize, Serializer};
use std::{
    ffi::OsStr,
    path::{Path, PathBuf},
};

/// The connector's executable, without the `.exe` of Windows. It is
/// bundled next to the CLI agent, under this name in both channels.
pub const HOST_EXECUTABLE: &str = "keyguard-browser-host";

/// Marks a development build of the desktop app, next to its bundled
/// executables. Release builds never bundle it.
pub const DEV_BUILD_MARKER: &str = "keyguard-dev-build";

/// The Chromium extensions that may start the release connector: the
/// Chrome Web Store listing, which Brave, Vivaldi and Opera install from
/// too, and the Edge Add-ons listing. Each install rewrites the allowlist,
/// so a manifest that allows other extensions needs repair.
pub const CHROMIUM_ORIGINS: &[&str] = &[
    // Chrome Web Store.
    "chrome-extension://pbgoonibllaljhcpadklliddccmhdehh/",
    // Microsoft Edge Add-ons.
    "chrome-extension://jmiinenokkmkljkgaahelgacgkjemebb/",
];

/// The unpacked development build of `browserExtension/`, whose ID the dev
/// `key` in its `wxt.config.ts` fixes. That key is public, so anyone can load
/// an extension with this ID: only the [`Channel::Dev`] registration allows
/// it, never the release one.
pub const DEV_EXTENSION_ORIGIN: &str = "chrome-extension://ngjnjkolmoemeghbpilkeiimhacfmkdp/";

/// The Firefox add-on, by its `browser_specific_settings.gecko.id`. Its
/// development build has the same ID, so the host's name is what keeps the
/// channels apart.
pub const FIREFOX_EXTENSIONS: &[&str] = &["browser@keyguard.dev"];

/// Which registration of the connector a build of Keyguard uses. A
/// development build keeps its own data and agent, so it registers under its
/// own names: otherwise each build would overwrite the other's registration,
/// and the extension would reach the wrong agent.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Channel {
    Production,
    Dev,
}

impl Channel {
    pub const ALL: [Self; 2] = [Self::Production, Self::Dev];

    /// The name of the native messaging host, which the extension passes to
    /// `connectNative`.
    pub const fn host_name(self) -> &'static str {
        match self {
            Self::Production => "com.artemchep.keyguard",
            Self::Dev => "com.artemchep.keyguard.dev",
        }
    }

    /// The file name of a copy of the connector: in a Flathub browser's
    /// folder of manifests, and the AppImage's. The copies of both channels
    /// can be the same bytes, so only the name tells them apart.
    pub const fn host_copy(self) -> &'static str {
        match self {
            Self::Production => HOST_EXECUTABLE,
            Self::Dev => "keyguard-browser-host-dev",
        }
    }

    /// The CLI agent's socket next to a copy of the connector. A browser's
    /// Flatpak sandbox sees only the browser's own folder, so the agent
    /// listens next to the copy there.
    pub const fn host_socket(self) -> &'static str {
        match self {
            Self::Production => "keyguard-browser-host.sock",
            Self::Dev => "keyguard-browser-host-dev.sock",
        }
    }

    /// The Chromium extensions this channel allows, as their browsers name
    /// them to the connector: `chrome-extension://<id>/`.
    pub const fn chromium_origins(self) -> &'static [&'static str] {
        match self {
            Self::Production => CHROMIUM_ORIGINS,
            Self::Dev => &[DEV_EXTENSION_ORIGIN],
        }
    }

    /// The loopback port of the CLI agent's WebSocket listener. There is no
    /// fallback port.
    pub const fn websocket_port(self) -> u16 {
        match self {
            Self::Production => 27584,
            Self::Dev => 27585,
        }
    }

    /// The channel of the copy of the connector named `file_name`, see
    /// [`Self::host_copy`].
    pub fn of_copy(file_name: &OsStr) -> Option<Self> {
        Self::ALL
            .into_iter()
            .find(|channel| file_name == channel.host_copy())
    }

    /// The channel of the build whose bundled executables are in
    /// `directory`: [`Self::Dev`] next to [`DEV_BUILD_MARKER`].
    pub fn of_build(directory: &Path) -> Self {
        if directory.join(DEV_BUILD_MARKER).is_file() {
            Self::Dev
        } else {
            Self::Production
        }
    }
}

/// A browser of Flathub. Its sandbox sees only its own folder,
/// `~/.var/app/<app ID>`, of the user's files.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct FlatpakBrowser {
    pub app_id: &'static str,
    /// Where in that folder it reads the manifests of native messaging hosts.
    pub manifests: &'static [&'static str],
}

impl FlatpakBrowser {
    /// The browser's folder, which Flatpak creates on its first run.
    pub fn folder(&self, home: &Path) -> PathBuf {
        home.join(".var").join("app").join(self.app_id)
    }

    /// The folder of its manifests. It also holds the copy of the connector
    /// and the agent's socket, see [`Channel`].
    pub fn manifests(&self, home: &Path) -> PathBuf {
        self.manifests
            .iter()
            .fold(self.folder(home), |path, part| path.join(part))
    }
}

/// The browsers of Flathub. Chromium browsers read manifests from their
/// folder in `XDG_CONFIG_HOME`, which Flatpak sets to `config`; Firefox from
/// `~/.mozilla`, which its Flatpak keeps in `.mozilla`.
pub mod flatpak {
    use super::FlatpakBrowser;

    pub const CHROME: FlatpakBrowser = FlatpakBrowser {
        app_id: "com.google.Chrome",
        manifests: &["config", "google-chrome", "NativeMessagingHosts"],
    };
    pub const CHROMIUM: FlatpakBrowser = FlatpakBrowser {
        app_id: "org.chromium.Chromium",
        manifests: &["config", "chromium", "NativeMessagingHosts"],
    };
    pub const EDGE: FlatpakBrowser = FlatpakBrowser {
        app_id: "com.microsoft.Edge",
        manifests: &["config", "microsoft-edge", "NativeMessagingHosts"],
    };
    pub const BRAVE: FlatpakBrowser = FlatpakBrowser {
        app_id: "com.brave.Browser",
        manifests: &[
            "config",
            "BraveSoftware",
            "Brave-Browser",
            "NativeMessagingHosts",
        ],
    };
    pub const FIREFOX: FlatpakBrowser = FlatpakBrowser {
        app_id: "org.mozilla.firefox",
        manifests: &[".mozilla", "native-messaging-hosts"],
    };

    pub const ALL: [FlatpakBrowser; 5] = [CHROME, CHROMIUM, EDGE, BRAVE, FIREFOX];
}

/// Bounds the ID of a Firefox extension, in bytes.
const MAX_FIREFOX_EXTENSION_ID: usize = 255;

/// How the origin of a Chromium extension starts.
pub const CHROMIUM_ORIGIN_PREFIX: &str = "chrome-extension://";
const CHROME_EXTENSION_ID_LENGTH: usize = 32;

/// Opens the stream of the extension of `origin`.
#[derive(Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
pub struct BrowserRequest {
    /// The extension as the browser names it to its connector:
    /// `chrome-extension://<id>/` for Chromium browsers, or the ID of a
    /// Firefox extension.
    pub origin: String,
    /// The revision of the connector, so that the app can ask for an update.
    pub host_revision: u32,
}

impl BrowserRequest {
    pub fn validate(&self) -> Result<()> {
        ensure!(is_extension_origin(&self.origin), "invalid_arguments");
        Ok(())
    }
}

/// The status of an extension's connection to the app, which its connector
/// or the agent's WebSocket listener sends as
/// `{"type":"status","status":"<name>"}`.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Status {
    /// Connected to the app: a new session starts.
    Ready,
    /// The app is not running, or it closed the connection.
    AppUnavailable,
    /// The app does not accept this connector: one of them is out of date.
    UpdateRequired,
    /// The browser integration is off in the app.
    IntegrationDisabled,
    /// The app refused the connector: it is not the binary bundled with the
    /// app. Never over WebSocket.
    UnverifiedHost,
    /// The app already serves as many browser sessions as it allows.
    TooManySessions,
}

impl Status {
    /// The name of the status, on the wire and in the log.
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Ready => "ready",
            Self::AppUnavailable => "app_unavailable",
            Self::UpdateRequired => "update_required",
            Self::IntegrationDisabled => "integration_disabled",
            Self::UnverifiedHost => "unverified_host",
            Self::TooManySessions => "too_many_sessions",
        }
    }

    /// The status of a stream that was refused with the error `code`.
    pub fn of_refusal(code: &str) -> Self {
        match code {
            // An app that is older than browser connections, or one that is
            // newer than the connector.
            UNSUPPORTED_COMMAND | UPDATE_REQUIRED => Self::UpdateRequired,
            INTEGRATION_DISABLED => Self::IntegrationDisabled,
            UNVERIFIED_HOST => Self::UnverifiedHost,
            TOO_MANY_SESSIONS => Self::TooManySessions,
            // `unavailable`, and anything else.
            _ => Self::AppUnavailable,
        }
    }
}

impl Serialize for Status {
    fn serialize<S: Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
        serializer.serialize_str(self.as_str())
    }
}

/// The scheme of Chromium extensions. A string that starts with it is only
/// ever read as a Chromium origin, never as a Firefox ID.
const CHROMIUM_SCHEME: &str = "chrome-extension:";

/// A Chromium origin or a Firefox extension ID, see [`is_chromium_origin`]
/// and [`is_firefox_extension_id`].
pub fn is_extension_origin(origin: &str) -> bool {
    is_chromium_origin(origin) || is_firefox_extension_id(origin)
}

/// `chrome-extension://` with 32 letters `a` to `p`, then `/`.
pub fn is_chromium_origin(origin: &str) -> bool {
    let Some(id) = origin
        .strip_prefix(CHROMIUM_ORIGIN_PREFIX)
        .and_then(|rest| rest.strip_suffix('/'))
    else {
        return false;
    };
    id.len() == CHROME_EXTENSION_ID_LENGTH && id.bytes().all(|byte| (b'a'..=b'p').contains(&byte))
}

/// The ID of a Firefox extension: printable ASCII without spaces or `/`, and
/// nothing that starts as a Chromium origin.
pub fn is_firefox_extension_id(id: &str) -> bool {
    !id.starts_with(CHROMIUM_SCHEME)
        && (1..=MAX_FIREFOX_EXTENSION_ID).contains(&id.len())
        && id
            .bytes()
            .all(|byte| byte.is_ascii_graphic() && byte != b'/')
}

/// How the origin of a Firefox extension starts over WebSocket.
const MOZ_EXTENSION_ORIGIN_PREFIX: &str = "moz-extension://";
/// How the origin of a Safari extension starts over WebSocket, and, without
/// a host, the session origin of every Safari extension.
const SAFARI_EXTENSION_ORIGIN: &str = "safari-web-extension://";
/// Bounds the host of a `moz-extension` or `safari-web-extension` origin, in
/// bytes.
const MAX_EXTENSION_HOST: usize = 64;

/// The session origin of the `Origin` header of a WebSocket upgrade, if
/// `channel` allows it. Compared as written, it is one of:
///
/// - the channel's Chromium extensions, `chrome-extension://<id>` without a
///   trailing `/`;
/// - `moz-extension://<host>` with 1 to 64 characters of `0`-`9`, `a`-`z` and
///   `-`;
/// - `safari-web-extension://<host>` with 1 to 64 characters of `0`-`9`,
///   `a`-`f`, `A`-`F` and `-`.
///
/// The result is the origin of the session's Noise prologue: the header
/// verbatim, or `safari-web-extension://` for Safari.
///
/// Firefox picks the `moz-extension` host at random per profile, and Safari
/// picks a new host on every launch, so neither names an extension: only the
/// form is checked. Safari's host is dropped so that a pairing outlives the
/// launch. The native messaging forms, [`is_extension_origin`], never pass.
pub fn websocket_origin(channel: Channel, header: &str) -> Option<&str> {
    if is_safari_extension_origin(header) {
        return Some(SAFARI_EXTENSION_ORIGIN);
    }
    let allowed = channel
        .chromium_origins()
        .iter()
        .any(|origin| origin.strip_suffix('/') == Some(header))
        || is_moz_extension_origin(header);
    allowed.then_some(header)
}

/// `safari-web-extension://` with 1 to 64 characters of `0`-`9`, `a`-`f`,
/// `A`-`F` and `-`.
fn is_safari_extension_origin(origin: &str) -> bool {
    has_extension_host(origin, SAFARI_EXTENSION_ORIGIN, |byte| {
        byte.is_ascii_hexdigit() || byte == b'-'
    })
}

/// `moz-extension://` with 1 to 64 characters of `0`-`9`, `a`-`z` and `-`.
fn is_moz_extension_origin(origin: &str) -> bool {
    has_extension_host(origin, MOZ_EXTENSION_ORIGIN_PREFIX, |byte| {
        byte.is_ascii_digit() || byte.is_ascii_lowercase() || byte == b'-'
    })
}

/// `prefix` and a host of 1 to [`MAX_EXTENSION_HOST`] bytes, each one `allowed`.
fn has_extension_host(origin: &str, prefix: &str, allowed: impl Fn(u8) -> bool) -> bool {
    origin.strip_prefix(prefix).is_some_and(|host| {
        (1..=MAX_EXTENSION_HOST).contains(&host.len()) && host.bytes().all(allowed)
    })
}

/// The request target of a WebSocket upgrade, see [`websocket_path`].
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum WebSocketPath {
    /// `/v1`: the session goes on.
    Supported,
    /// `/v` and the digits of another version: the agent completes the
    /// upgrade, sends `update_required` and closes.
    Unsupported,
    /// Anything else: HTTP 404.
    NotFound,
}

/// Reads the request target of a WebSocket upgrade, as written, query
/// included: exactly `/v` followed by digits names a version. A query or a
/// trailing `/` is not found.
pub fn websocket_path(target: &str) -> WebSocketPath {
    match target.strip_prefix("/v") {
        Some("1") => WebSocketPath::Supported,
        Some(digits) if !digits.is_empty() && digits.bytes().all(|byte| byte.is_ascii_digit()) => {
            WebSocketPath::Unsupported
        }
        _ => WebSocketPath::NotFound,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{Value, json};

    const CHROME: &str = "chrome-extension://abcdefghijklmnopabcdefghijklmnop/";

    #[test]
    fn chromium_origins_and_firefox_ids_are_valid() {
        for origin in [
            CHROME,
            "keyguard@artemchep.com",
            "{8a3b1c2d-4e5f-6a7b-8c9d-0e1f2a3b4c5d}",
            &"a".repeat(MAX_FIREFOX_EXTENSION_ID),
        ] {
            assert!(is_extension_origin(origin), "{origin}");
        }
    }

    #[test]
    fn other_origins_are_invalid() {
        for origin in [
            "",
            // Not a Chromium extension ID: too short, too long, outside a-p,
            // upper case, or without its trailing slash.
            "chrome-extension://abcdefghijklmnopabcdefghijklmno/",
            "chrome-extension://abcdefghijklmnopabcdefghijklmnopa/",
            "chrome-extension://abcdefghijklmnopabcdefghijklmnoq/",
            "chrome-extension://ABCDEFGHIJKLMNOPABCDEFGHIJKLMNOP/",
            "chrome-extension://abcdefghijklmnopabcdefghijklmnop",
            "chrome-extension://abcdefghijklmnopabcdefghijklmnop/path",
            "chrome-extension://",
            // Starts as a Chromium origin, so never a Firefox ID.
            "chrome-extension:abcdefghijklmnopabcdefghijklmnop",
            // Not a Firefox extension ID.
            "moz-extension://8a3b1c2d-4e5f-6a7b-8c9d-0e1f2a3b4c5d/",
            "with space@example.com",
            "line\nbreak@example.com",
            "ünicode@example.com",
            &"a".repeat(MAX_FIREFOX_EXTENSION_ID + 1),
        ] {
            assert!(!is_extension_origin(origin), "{origin:?}");
        }
    }

    #[test]
    fn each_origin_is_of_one_kind() {
        assert!(is_chromium_origin(CHROME) && !is_firefox_extension_id(CHROME));
        let firefox = "keyguard@artemchep.com";
        assert!(is_firefox_extension_id(firefox) && !is_chromium_origin(firefox));
    }

    #[test]
    fn flatpak_browsers_read_manifests_in_their_own_folder() {
        let home = Path::new("/home/me");
        let folders: Vec<PathBuf> = flatpak::ALL
            .iter()
            .map(|browser| browser.manifests(home))
            .collect();
        assert_eq!(
            folders,
            [
                "/home/me/.var/app/com.google.Chrome/config/google-chrome/NativeMessagingHosts",
                "/home/me/.var/app/org.chromium.Chromium/config/chromium/NativeMessagingHosts",
                "/home/me/.var/app/com.microsoft.Edge/config/microsoft-edge/NativeMessagingHosts",
                "/home/me/.var/app/com.brave.Browser/config/BraveSoftware/Brave-Browser/NativeMessagingHosts",
                "/home/me/.var/app/org.mozilla.firefox/.mozilla/native-messaging-hosts",
            ]
            .map(PathBuf::from)
        );
        for browser in flatpak::ALL {
            assert!(browser.manifests(home).starts_with(browser.folder(home)));
        }
    }

    #[test]
    fn each_channel_has_names_of_its_own() {
        let [production, dev] = Channel::ALL;
        assert_eq!(production.host_name(), "com.artemchep.keyguard");
        assert_eq!(dev.host_name(), "com.artemchep.keyguard.dev");
        assert_eq!(production.host_copy(), HOST_EXECUTABLE);
        assert_eq!(dev.host_copy(), "keyguard-browser-host-dev");
        assert_eq!(production.host_socket(), "keyguard-browser-host.sock");
        assert_eq!(dev.host_socket(), "keyguard-browser-host-dev.sock");
        assert_eq!(production.websocket_port(), 27584);
        assert_eq!(dev.websocket_port(), 27585);
        for channel in Channel::ALL {
            assert_eq!(
                Channel::of_copy(channel.host_copy().as_ref()),
                Some(channel)
            );
        }
        for other in [
            "",
            "keyguard",
            "keyguard-browser-host.exe",
            "keyguard-browser-host.sock",
            "keyguard-browser-host-dev.sock",
        ] {
            assert_eq!(Channel::of_copy(other.as_ref()), None, "{other}");
        }
    }

    #[test]
    fn the_marker_next_to_the_executables_makes_a_dev_build() {
        let bundle = tempfile::tempdir().unwrap();
        assert_eq!(Channel::of_build(bundle.path()), Channel::Production);
        std::fs::write(bundle.path().join(DEV_BUILD_MARKER), "").unwrap();
        assert_eq!(Channel::of_build(bundle.path()), Channel::Dev);
    }

    #[test]
    fn requests_are_camel_case_and_reject_unknown_fields() {
        let request = BrowserRequest {
            origin: CHROME.into(),
            host_revision: 1,
        };
        assert_eq!(
            serde_json::to_value(&request).unwrap(),
            json!({"origin":CHROME,"hostRevision":1})
        );
        for value in [
            json!({"origin":CHROME,"hostRevision":1,"caller":{}}),
            json!({"origin":CHROME,"host_revision":1}),
            json!({"origin":CHROME}),
            json!({"origin":CHROME,"hostRevision":-1}),
        ] {
            assert!(
                serde_json::from_value::<BrowserRequest>(value.clone()).is_err(),
                "{value}"
            );
        }
    }

    /// `browserExtension/protocol/vectors/websocket.json`, which the app and
    /// the extension check as well.
    fn websocket_vectors() -> Value {
        let path = concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../browserExtension/protocol/vectors/websocket.json"
        );
        let text = std::fs::read_to_string(path).expect("websocket.json");
        serde_json::from_str(&text).expect("JSON")
    }

    fn channel_named(name: &str) -> Channel {
        match name {
            "production" => Channel::Production,
            "dev" => Channel::Dev,
            _ => panic!("unknown channel {name}"),
        }
    }

    fn strings(value: &Value) -> Vec<&str> {
        value
            .as_array()
            .expect("an array")
            .iter()
            .map(|value| value.as_str().expect("a string"))
            .collect()
    }

    #[test]
    fn websocket_ports_match_the_vectors() {
        let vectors = websocket_vectors();
        let channels = vectors["channels"].as_object().expect("channels");
        assert_eq!(channels.len(), Channel::ALL.len());
        for (name, channel) in channels {
            assert_eq!(
                channel["port"].as_u64(),
                Some(channel_named(name).websocket_port().into()),
                "{name}"
            );
        }
    }

    #[test]
    fn websocket_origins_match_the_vectors() {
        let vectors = websocket_vectors();
        let channels = vectors["origins"].as_object().expect("origins");
        let session_origins = vectors["session_origins"]
            .as_object()
            .expect("session_origins");
        assert!(!session_origins.is_empty());
        assert_eq!(channels.len(), Channel::ALL.len());
        for (name, origins) in channels {
            let channel = channel_named(name);
            for origin in strings(&origins["valid"]) {
                // The prologue of the session: verbatim, unless the vectors
                // name another.
                let session = session_origins
                    .get(origin)
                    .map_or(origin, |session| session.as_str().expect("a string"));
                assert_eq!(
                    websocket_origin(channel, origin),
                    Some(session),
                    "{name} {origin}"
                );
                // Never a form of native messaging, which today's apps
                // would read as another extension.
                assert!(!is_extension_origin(origin), "{origin}");
                assert!(!is_extension_origin(session), "{session}");
            }
            for origin in strings(&origins["invalid"]) {
                assert_eq!(websocket_origin(channel, origin), None, "{name} {origin:?}");
            }
        }
    }

    #[test]
    fn native_messaging_origins_are_not_websocket_origins() {
        for channel in Channel::ALL {
            for origin in channel.chromium_origins().iter().chain(FIREFOX_EXTENSIONS) {
                assert!(is_extension_origin(origin), "{origin}");
                assert_eq!(websocket_origin(channel, origin), None, "{origin}");
            }
        }
    }

    #[test]
    fn refusals_map_to_statuses() {
        for (code, status) in [
            ("unsupported_command", Status::UpdateRequired),
            ("update_required", Status::UpdateRequired),
            ("integration_disabled", Status::IntegrationDisabled),
            ("unverified_host", Status::UnverifiedHost),
            ("too_many_sessions", Status::TooManySessions),
            ("unavailable", Status::AppUnavailable),
            ("invalid_response", Status::AppUnavailable),
            ("request_failed", Status::AppUnavailable),
            ("Secret /path", Status::AppUnavailable),
        ] {
            assert_eq!(Status::of_refusal(code), status, "{code}");
        }
    }

    #[test]
    fn statuses_serialize_as_their_names() {
        for (status, name) in [
            (Status::Ready, "ready"),
            (Status::AppUnavailable, "app_unavailable"),
            (Status::UpdateRequired, "update_required"),
            (Status::IntegrationDisabled, "integration_disabled"),
            (Status::UnverifiedHost, "unverified_host"),
            (Status::TooManySessions, "too_many_sessions"),
        ] {
            assert_eq!(status.as_str(), name);
            assert_eq!(serde_json::to_value(status).unwrap(), json!(name));
        }
    }

    #[test]
    fn websocket_paths_name_a_version() {
        assert_eq!(websocket_path("/v1"), WebSocketPath::Supported);
        for path in ["/v0", "/v01", "/v2", "/v99999999999999999999999999999999"] {
            assert_eq!(websocket_path(path), WebSocketPath::Unsupported, "{path}");
        }
        for path in [
            "", "/", "/v", "/v1/", "/v1?x=1", "/v1#x", "v1", "//v1", "/v+1", "/v1 ",
        ] {
            assert_eq!(websocket_path(path), WebSocketPath::NotFound, "{path:?}");
        }
    }
}
