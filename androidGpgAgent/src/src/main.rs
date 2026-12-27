//! keyguard-android-gpg-agent: gpg-agent for GnuPG in Termux, backed by the
//! Keyguard Android app.

mod daemon;
mod home;
mod transport;

use anyhow::{Context, Result};
use clap::Parser;
use daemon::run_blocking;
use home::{user_home, ManagedHome};
use keyguard_android_agent_bridge::bridge::{BridgeConfig, DEFAULT_CONNECT_TIMEOUT_MS};
use keyguard_android_agent_bridge::broadcast::BridgeContract;
use keyguard_android_agent_bridge::process::{
    exit_with, fork_daemon, prefers_csh, render_export, shell_quote,
};
use keyguard_android_agent_bridge::socket_guard::{EnsureSocket, SocketGuard};
use keyguard_gpg_agent_assuan::gpgconf::{gpg_version, gpgconf_agent_socket_path};
use keyguard_gpg_agent_assuan::version::resolve_gnupg_version;
use keyguard_gpg_agent_assuan::AgentInfo;
use std::path::{Path, PathBuf};
use tracing::level_filters::LevelFilter;

const GNUPGHOME_ENV: &str = "GNUPGHOME";

const DEFAULT_COMPONENT: &str =
    "com.artemchep.keyguard/com.artemchep.keyguard.android.gpgagent.GpgAgentReceiver";

/// Must match `AgentBridge.GPG` in the Keyguard app.
pub(crate) const GPG_AGENT_CONTRACT: BridgeContract = BridgeContract {
    action: "com.artemchep.keyguard.action.RUN_ANDROID_GPG_AGENT",
    extra_protocol_version: "com.artemchep.keyguard.extra.GPG_AGENT_PROTOCOL_VERSION",
    extra_proxy_port: "com.artemchep.keyguard.extra.GPG_AGENT_PROXY_PORT",
    extra_session_id: "com.artemchep.keyguard.extra.GPG_AGENT_SESSION_ID",
    extra_session_secret: "com.artemchep.keyguard.extra.GPG_AGENT_SESSION_SECRET",
    result_prefix: "keyguard.gpg-agent.broadcast.v1:",
};

/// Starts the agent for the managed GnuPG home unless it is already running,
/// then prints the `GNUPGHOME` export for `eval`.
#[derive(Parser, Debug)]
#[command(name = "keyguard-android-gpg-agent", version, about)]
struct Args {
    /// Review and configure startup for these Termux shells: bash,zsh,fish.
    #[arg(long, value_delimiter = ',', conflicts_with_all = ["undo_setup", "homedir", "foreground", "debug"])]
    setup_shells: Vec<keyguard_agent_setup::Shell>,

    /// Review removal of configuration created by --setup-shells.
    #[arg(long, conflicts_with_all = ["homedir", "foreground", "debug"])]
    undo_setup: bool,
    /// GnuPG home to serve. Default: ~/.keyguard/gnupg.
    #[arg(long, value_name = "dir")]
    homedir: Option<PathBuf>,

    /// Print csh-style exports.
    #[arg(short = 'c', conflicts_with = "bash")]
    csh: bool,

    /// Print Bourne shell exports.
    #[arg(short = 's', conflicts_with = "csh")]
    bash: bool,

    /// Stay in the foreground.
    #[arg(short = 'D')]
    foreground: bool,

    /// Stay in the foreground and log to stderr.
    #[arg(short = 'd')]
    debug: bool,

    #[arg(long, default_value = DEFAULT_COMPONENT)]
    android_component: String,

    #[arg(long, default_value_t = DEFAULT_CONNECT_TIMEOUT_MS)]
    connect_timeout_ms: u64,
}

fn main() {
    exit_with(try_main())
}

fn try_main() -> Result<i32> {
    let args = Args::parse();
    if args.undo_setup {
        keyguard_agent_setup::termux::undo(keyguard_agent_setup::AgentKind::Gpg)?;
        return Ok(0);
    }
    if !args.setup_shells.is_empty() {
        let home = ManagedHome::default_for(&user_home()?).path;
        keyguard_agent_setup::termux::setup(
            keyguard_agent_setup::Agent::Gpg { home },
            args.setup_shells,
        )?;
        return Ok(0);
    }
    let is_csh = prefers_csh(args.csh, args.bash);

    let user_home = user_home()?;
    let home = match args.homedir {
        Some(path) => ManagedHome::explicit(path),
        None => ManagedHome::default_for(&user_home),
    };
    home.prepare(&user_home)?;
    let socket_path = gpgconf_agent_socket_path(&home.path).with_context(|| {
        format!(
            "Failed to resolve the GnuPG agent socket of {}; install GnuPG with `pkg install gnupg`",
            home.path.display()
        )
    })?;

    let mut socket_guard = match SocketGuard::ensure(socket_path.clone())? {
        EnsureSocket::Existing(_) => {
            print_home_export(is_csh, &home.path);
            return Ok(0);
        }
        EnsureSocket::Start(socket_guard) => socket_guard,
    };
    let listener = socket_guard.bind_listener()?;
    let info = AgentInfo::new(
        socket_path.to_string_lossy().into_owned(),
        resolve_gnupg_version(gpg_version(&home.path)),
    );
    let config = BridgeConfig::new(args.android_component, args.connect_timeout_ms, args.debug);

    if args.foreground || args.debug {
        print_home_export(is_csh, &home.path);
        init_logging(args.debug);
        return run_blocking(listener, config, info);
    }

    // SAFETY: called once during startup, before any extra threads are created.
    match unsafe { fork_daemon() }? {
        None => run_blocking(listener, config, info),
        Some(_) => {
            socket_guard.disarm();
            print_home_export(is_csh, &home.path);
            Ok(0)
        }
    }
}

fn print_home_export(is_csh: bool, home: &Path) {
    println!(
        "{}",
        render_export(is_csh, GNUPGHOME_ENV, &shell_quote(&home.to_string_lossy()))
    );
}

fn init_logging(debug: bool) {
    let level = if debug {
        LevelFilter::DEBUG
    } else {
        LevelFilter::WARN
    };
    tracing_subscriber::fmt()
        .with_max_level(level)
        .with_writer(std::io::stderr)
        .init();
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn args_default_android_component_targets_keyguard_release_package() {
        let args = Args::parse_from(["keyguard-android-gpg-agent"]);

        assert_eq!(
            args.android_component,
            "com.artemchep.keyguard/com.artemchep.keyguard.android.gpgagent.GpgAgentReceiver",
        );
    }

    /// The Kotlin `AgentBridgeContractTest` checks the same file against the app's `AgentBridge`.
    #[test]
    fn contract_matches_the_app() {
        let fixture =
            include_str!("../../../commonAgent/android-bridge/tests/fixtures/agent_contracts.txt");
        let expected: Vec<_> = fixture
            .lines()
            .filter_map(|line| line.strip_prefix("gpg."))
            .collect();
        let contract = &GPG_AGENT_CONTRACT;

        assert_eq!(
            [
                format!("component {DEFAULT_COMPONENT}"),
                format!("action {}", contract.action),
                format!("extra_protocol_version {}", contract.extra_protocol_version),
                format!("extra_proxy_port {}", contract.extra_proxy_port),
                format!("extra_session_id {}", contract.extra_session_id),
                format!("extra_session_secret {}", contract.extra_session_secret),
                format!("result_prefix {}", contract.result_prefix),
            ]
            .as_slice(),
            expected,
        );
    }
}
