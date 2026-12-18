#!/usr/bin/env python3
"""Select native CI work from changed paths; unknown Git history runs all checks."""

import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys


DESKTOP_HOSTS = [
    dict(name="Linux x64", os="ubuntu-24.04", platform="linux", arch="x86_64", target="x86_64-unknown-linux-gnu", gradle="./gradlew"),
    # Kotlin/Native platform libraries need the Xcode 27 SDK; macos-26 tops out at Xcode 26.6.
    dict(name="macOS arm64", os="xcode-27", platform="macos", arch="aarch64", target="aarch64-apple-darwin", gradle="./gradlew"),
    dict(name="Windows x64", os="windows-2025", platform="windows", arch="x86_64", target="x86_64-pc-windows-msvc", gradle="./gradlew.bat"),
]
EXTRA_DESKTOP_HOSTS = [
    dict(name="Linux arm64", os="ubuntu-24.04-arm", platform="linux", arch="aarch64", target="aarch64-unknown-linux-gnu", gradle="./gradlew"),
    dict(name="macOS x64", os="macos-15-intel", platform="macos", arch="x86_64", target="x86_64-apple-darwin", gradle="./gradlew"),
]
FLAGS = (
    "desktop", "desktop_regressions", "android", "android_runtime",
    "apple", "apple_regressions", "io", "instance", "crypto", "fuzz",
    "native_quality", "desktop_native", "wear", "agent_ipc", "launch_at_login",
)


def is_rust_test_path(path):
    """Recognize test trees and the repository's cfg(test) module filenames."""
    parts = path.split("/")
    filename = parts[-1]
    return (
        "tests" in parts[:-1]
        or "benches" in parts[:-1]
        or filename == "tests.rs"
        or filename.endswith("_tests.rs")
    )


def classify(paths, *, full=False, all_checks=False):
    selected = dict.fromkeys(FLAGS, full or all_checks)
    selected["wear"] = full
    # The API 26 image's WebView can't override the proxy, so its tests need API 30.
    webview_proxy = False

    def enable(*flags):
        for flag in flags:
            selected[flag] = True

    for path in paths:
        # Test selection is separate from packaging: Check Tests owns ordinary
        # Kotlin/build-plugin suites; only actual platform regressions live here.
        if path.startswith(("buildPlugins/src/test/", "scripts/test_")):
            continue
        # Pure Kotlin sync protocol and its WebRTC transport (Check Tests), the relay
        # server's own Cargo workspace (Check Relay) and the device sync E2E suite
        # (Check P2P E2E): none of them links an app native library.
        if path.startswith(("feature/p2p-sync/", "feature/p2p-webrtc/", "server/relay/", "integration/p2pE2eTest/")):
            continue
        if path.startswith("docs/security/native-crypto-"):
            enable("crypto")
            continue
        # The native crypto tests check the browser extension's Noise vectors;
        # the CLI and its agent test their WebSocket origins and upgrades.
        if path.startswith("browserExtension/protocol/vectors/"):
            enable("crypto", "desktop", "desktop_native", "apple", "native_quality", "agent_ipc")
            continue
        if path.endswith((".md", ".txt")) and not path.startswith(".github/native-crypto-"):
            continue
        if (
            path == "scripts/run_mtls_tests.py"
            or re.match(r"common/src/mtls[^/]*/", path)
            or path.startswith("androidApp/src/mtlsTest/")
            or re.match(r"common/src/[^/]+/kotlin/.+/provider/bitwarden/transport/", path)
        ):
            enable("desktop_regressions", "apple_regressions", "android_runtime")
            continue
        # The network proxy contract also runs on the Android socket stack and
        # in WebView; the desktop half runs with the other desktop tests.
        if (
            path.startswith("common/src/networkProxyJvmTest/")
            or re.match(r"common/src/[^/]+/kotlin/.+/service/http/proxy/", path)
            or re.match(r"common/src/androidMain/kotlin/.+/android/webview/", path)
            or re.match(r"androidApp/src/androidTest/.+/test/transport/", path)
            or path.endswith("/twofactor/LoginOtpScreen.android.kt")
        ):
            enable("android_runtime")
            webview_proxy = True
            continue
        if (
            path in {"build.gradle.kts", "settings.gradle", "settings.gradle.kts", "gradle.properties", "gradlew", "gradlew.bat", "rust-toolchain.toml", ".cargo/config.toml"}
            or path.startswith(("gradle/", "buildPlugins/"))
            or path.startswith((".github/actions/setup_rust/", ".github/actions/setup_gradle/", ".github/actions/prefetch_native/", ".github/actions/setup_protobuf/"))
            or path in {".github/workflows/check_native.yml", ".github/workflows/check_native_crypto.yml", ".github/workflows/check_native_io.yml"}
        ):
            enable(*(flag for flag in FLAGS if flag != "wear"))
            continue
        # The root Cargo workspace holds every native graph except native crypto.
        if path in {"Cargo.toml", "Cargo.lock"}:
            enable(*(flag for flag in FLAGS if flag not in {"crypto", "fuzz", "wear"}))
            continue
        if path == "scripts/native_protocol.py":
            enable("crypto", "native_quality")
            continue
        if path.startswith("scripts/") and ("native" in path or "bouncycastle" in path):
            enable("desktop", "android", "apple")
            continue
        if path.startswith(".github/native-crypto-"):
            enable("crypto", "desktop", "android", "apple")
            continue
        # Rust quality runs the supply-chain policy of util/webrtc.
        if path == ".github/native-p2p-deny.toml":
            enable("native_quality")
            continue
        # The pinned cargo-about, cargo-deny, cargo-sbom and cargo-fuzz.
        if path.startswith(".github/actions/setup_cargo_tools/"):
            enable("crypto", "fuzz", "native_quality")
            continue
        # Only the arm64 macOS host selects an Xcode.
        if path.startswith(".github/actions/setup_xcode/"):
            enable("apple", "apple_regressions")
            continue
        # The protocol generator ships in no bridge; the protocol drift checks run it.
        if path.startswith("util/ffi/tools/"):
            enable("crypto", "native_quality")
            continue
        # Every native bridge consumes util/ffi: the Rust crate by path, the
        # JNI loader and handle runner as a Kotlin dependency.
        if path.startswith("util/ffi/"):
            if path.startswith("util/ffi/rust/"):
                enable("native_quality")
                if is_rust_test_path(path):
                    continue
            enable("io", "instance", "agent_ipc", "launch_at_login", "desktop", "desktop_regressions", "android", "apple", "apple_regressions")
            continue
        module = re.match(r"util/(age|crypto|dns|io|zxcvbn|zip|launch-at-login|network-cost|instance|webauthn|yubikey|fido2|windows-passkeys|agent-ipc|webrtc)/(.+)", path)
        if module:
            name, relative = module.groups()
            if name in {"yubikey", "fido2"}:
                enable("desktop", "desktop_regressions", "apple", "apple_regressions", "native_quality")
                if not relative.startswith("rust/"):
                    enable("android")
                continue
            # The Windows instance backend consumes IO's native filesystem core.
            if name == "io" and relative.startswith("rust/"):
                enable("instance", "desktop_regressions")
            source_match = re.match(r"src/([^/]+)/", relative)
            source_set = source_match.group(1) if source_match else ""
            test_source = source_set.endswith("Test")
            rust_test = relative.startswith("rust/") and is_rust_test_path(relative)
            if name == "windows-passkeys":
                # Keep Windows coverage for test-only changes without building app packages.
                enable("desktop_regressions")
                if relative.startswith("abi/"):
                    # The pinned headers, probe and integration runner are test infrastructure.
                    enable("native_quality")
                    continue
                # The schema drives the generated Rust and the fixture tests of both sides.
                if relative.startswith(("rust/", "schema/")):
                    enable("native_quality")
                if not (test_source or rust_test or relative.startswith("schema/fixtures/")):
                    enable("desktop")
                continue
            if name == "network-cost":
                # Desktop loads the JNI library; Android and the Apple apps
                # call the platform APIs from Kotlin.
                if relative.startswith("rust/"):
                    enable("desktop_regressions", "native_quality")
                    if not rust_test:
                        enable("desktop")
                elif source_set.startswith("android"):
                    if not test_source:
                        enable("android")
                elif source_set.startswith(("apple", "ios", "macos")):
                    if not test_source:
                        enable("apple")
                    # iOS suites run in Check iOS Simulator Tests.
                    if not source_set.startswith("ios"):
                        enable("apple_regressions")
                elif test_source:
                    enable("desktop_regressions")
                    if source_set == "commonTest":
                        enable("apple_regressions")
                elif source_set == "desktopMain":
                    enable("desktop", "desktop_regressions")
                else:
                    enable("desktop", "desktop_regressions", "android", "apple", "apple_regressions")
                continue
            if name == "launch-at-login":
                # Test fixtures ship in no package. The Objective-C harness runs in the
                # macOS regression lane; the changes job runs the Python fixture tests.
                if relative.startswith("tests/macos/"):
                    enable("launch_at_login", "apple_regressions")
                    continue
                if relative.startswith("tests/"):
                    continue
                enable("launch_at_login", "desktop_regressions", "apple_regressions")
                if relative.startswith("rust/"):
                    enable("native_quality")
                if not (test_source or rust_test):
                    if source_set != "desktopMain":
                        enable("apple")
                    if not source_set.startswith(("apple", "macos", "native")):
                        enable("desktop")
                continue
            if name == "agent-ipc":
                # Desktop loads the JNI library; native macOS links the C archive
                # through cinterop. Android and iOS never use the module.
                enable("agent_ipc")
                if relative.startswith("rust/"):
                    enable("native_quality")
                    if rust_test:
                        # Windows runs in its own job, Linux x64 in Rust quality.
                        enable("desktop_regressions")
                    else:
                        enable("desktop", "desktop_regressions", "apple", "apple_regressions")
                elif test_source:
                    if source_set.startswith("macos"):
                        enable("apple_regressions")
                    else:
                        enable("desktop_regressions")
                        if source_set == "commonTest":
                            enable("apple_regressions")
                elif source_set == "desktopMain":
                    enable("desktop", "desktop_regressions")
                elif source_set.startswith(("apple", "macos", "native")):
                    enable("apple", "apple_regressions")
                else:
                    enable("desktop", "desktop_regressions", "apple", "apple_regressions")
                continue
            if name == "crypto":
                if relative.startswith("rust/fuzz/"):
                    enable("fuzz")
                    continue
                if relative.startswith(("rust/", "tools/", "schema/")) or relative == "rust-toolchain.toml":
                    enable("crypto")
                    if not rust_test:
                        enable("fuzz")
            if relative.startswith("rust/") and name != "crypto":
                enable("native_quality")
            if test_source or rust_test:
                if name in {"io", "instance"} and (rust_test or source_set in {"commonTest", "desktopTest", "jvmTest"}):
                    enable(name, "desktop_regressions")
                if source_set.startswith(("macos", "apple", "native")) or (name in {"dns", "io", "instance", "webauthn"} and source_set == "commonTest"):
                    enable("apple_regressions")
                # Android host suites run in Check Tests, iOS simulator suites in
                # Check iOS Simulator Tests.
                continue
            # These mappings follow the actual KMP source-set edges. ZIP uses
            # zip4j on JVM; instance exposes Kotlin/Native only on macOS.
            if source_set in {"androidMain", "desktopMain", "jvmMain", "jvmCommonMain"}:
                if name == "zip":
                    continue
                if source_set != "androidMain":
                    enable("desktop")
                    if name in {"io", "instance"}:
                        enable(name, "desktop_regressions")
                if source_set != "desktopMain" and name != "instance":
                    enable("android")
                    if name == "io":
                        enable("io")
                continue
            if source_set.startswith(("apple", "native", "ios", "macos")):
                if name == "instance" or source_set.startswith("macos"):
                    enable("apple_regressions")
                else:
                    enable("apple")
                    if not source_set.startswith("ios"):
                        enable("apple_regressions")
                continue
            if name in {"io", "instance"}:
                enable(name)
            if name == "zip":
                enable("apple", "apple_regressions")
            elif name == "instance":
                enable("desktop", "desktop_regressions", "apple_regressions")
            else:
                enable("desktop", "android", "apple", "apple_regressions")
                if name == "io":
                    enable("desktop_regressions")
            continue
        if path.startswith("thirdParty/rust/authenticator-0.5.0-keyguard/"):
            enable("desktop", "desktop_regressions", "apple", "apple_regressions", "native_quality")
            continue
        if path in {"thirdParty/rust/Cargo.toml", "thirdParty/rust/Cargo.lock"}:
            enable("native_quality")
        if path.startswith("thirdParty/rust/"):
            if is_rust_test_path(path):
                enable("crypto")
                continue
            enable("crypto", "fuzz", "desktop", "android", "apple", "apple_regressions")
        if path.startswith(("commonCli/", "desktopCli/", "desktopCliAgent/")):
            enable("desktop", "desktop_native", "apple", "native_quality")
            # The agent IPC CLI replay runs the CLI agent's app client and fixtures.
            if path.startswith(("commonCli/", "desktopCliAgent/")):
                enable("agent_ipc")
            continue
        # The browser extension's connector ships with the desktop app only,
        # not with native macOS. Rust quality and Windows test it.
        if path.startswith("desktopBrowserHost/"):
            enable("desktop_native", "native_quality")
            if not is_rust_test_path(path):
                enable("desktop")
            continue
        if path.startswith(("desktopLibNative/", "desktopSshAgent/", "desktopGpgAgent/", "commonAgent/", "commonSshAgent/", "commonGpgAgent/")):
            # Agent IPC tests connect through the helpers' commonAgent/ipc client.
            if path.startswith("commonAgent/"):
                enable("agent_ipc")
            if is_rust_test_path(path):
                if path.startswith("desktopLibNative/"):
                    enable("desktop_native")
                # Agent tests are owned by Check SSH Agent / Check GPG Agent.
                continue
            enable("desktop", "desktop_native")
            if path.startswith(("desktopGpgAgent/", "commonAgent/", "commonGpgAgent/")):
                enable("apple")
            # Native utility Rust quality lints the CLI helpers, which
            # consume commonAgent.
            if path.startswith("commonAgent/"):
                enable("native_quality")
        if re.match(r"androidApp/src/androidTest/.+/(nativebundle|io|crypto)/", path):
            enable("android_runtime")
            if "/test/io/" in path:
                enable("io")
            continue
        # The desktop agents serve over util/agent-ipc; their shared framing in
        # commonMain also runs on native macOS.
        agent_service = re.match(r"common/src/(commonMain|commonTest|desktopMain|jvmMain|jvmTest|desktopTest)/kotlin/.+/service/(agent|sshagent|gpgagent|cli/agent)/", path)
        if agent_service:
            enable("agent_ipc", "desktop_regressions")
            if agent_service.group(1) in {"commonMain", "commonTest"}:
                enable("apple_regressions")
        if (
            re.match(r"common/src/(commonMain|jvmMain|desktopMain|desktopTest)/kotlin/.+/provider/bitwarden/upload/", path)
            or path.endswith((
                "/provider/bitwarden/api/builder/ServerEnvApiUpload.kt",
                "/provider/bitwarden/sync/v2/bitwarden/ops/SendSyncOps.kt",
                "/provider/bitwarden/sync/v2/bitwarden/ops/CipherSyncOps.kt",
                "/provider/bitwarden/sync/v2/SyncV2SendUploadIntegrationTest.kt",
                "/provider/bitwarden/sync/v2/SyncV2CipherUploadIntegrationTest.kt",
                "/provider/bitwarden/sync/v2/SyncV2UploadTestFixtures.kt",
            ))
            or re.match(r"common/src/desktop(Main|Test)/kotlin/.+/copy/(PortableData|DataDirectory)", path)
            or re.match(r"common/src/(common|desktop)(Main|Test)/kotlin/.+/(service/backup|settings/backups)/", path)
            or re.match(r"common/src/common(Main|Test)/kotlin/.+/feature/(s3/S3|webdav/WebDav)Settings", path)
            or path.endswith((
                "/service/webdav/WebDavClientFactory.kt",
                "/service/imports/BackupImportService.kt",
                "/BackupImportServiceImpl.kt",
                "/BackupImportServiceTest.kt",
                "/feature/imports/ImportSourcePicks.kt",
                "/feature/imports/ImportSourceFlow.kt",
            ))
        ):
            enable("desktop_regressions")
        if "/presentation/startup/" in path or "/service/startup/" in path:
            enable("desktop_regressions", "apple_regressions")
        if path.startswith("desktopApp/src/") and "/desktop/startup/" in path:
            enable("launch_at_login", "desktop_regressions")
        if re.match(r"[^/]+/src/[^/]*Test/", path):
            if re.match(r"appleApp/src/(apple|macos|common)[^/]*Test/", path):
                enable("apple_regressions")
            if path.startswith("desktopApp/") and "/instance/" in path:
                enable("instance", "desktop_regressions")
            if path.startswith("common/") and ("PrivateTemporaryStorage" in path or "KeePassDatabaseWindowsSpillTest" in path):
                enable("io", "desktop_regressions")
            # iOS consumer runtime coverage is in Check iOS Simulator Tests.
            continue
        if (
            path.startswith(("desktopApp/resources/", "desktopApp/src/jvmMain/resources/", "desktopApp/appimage/", "desktopApp/flatpak/", "desktopApp/msix/"))
            or path in {"desktopApp/build.gradle.kts", "desktopApp/proguard-rules.pro", "desktopApp/default.entitlements", "desktopApp/icon.png", "desktopApp/icon.ico", "desktopApp/icon.icns", "desktopLibJvm/build.gradle.kts", "common/build.gradle.kts", "common/proguard-rules.pro"}
            or re.match(r"desktopApp/src/[^/]+/kotlin/.+/(Main\.kt|desktop/(instance|services|nativebundle|startup)/.+|Native.+|.*[Ll]oader.*)$", path)
            or (path.startswith("desktopLibJvm/") and path.endswith("DesktopLibJna.kt"))
            or path.startswith((".github/actions/setup_linux_desktop/", ".github/actions/build_desktop_licenses/", ".github/actions/build_appimage/", ".github/actions/build_flatpak/"))
            or path in {".github/workflows/new_appimage.yaml", ".github/workflows/new_flatpak.yaml"}
        ):
            enable("desktop")
        if (
            re.match(r"(androidApp|wearApp)/(build\.gradle\.kts|.*\.pro|src/[^/]+/AndroidManifest\.xml)$", path)
            or path in {"common/build.gradle.kts", "common/proguard-rules.pro", "common/src/androidMain/kotlin/com/artemchep/keyguard/android/BaseApp.kt"}
            or re.match(r"(androidApp|wearApp)/src/main/(java|kotlin)/.+/Main\.kt$", path)
            or path.startswith((".github/actions/setup_android_ndk/", ".github/actions/prepare_kvm/", ".github/actions/prepare_disk_space/", ".github/actions/build_android_licenses/", ".github/actions/build_wearos_licenses/", ".github/actions/build_android_baseline_profiles/"))
            or path in {".github/workflows/new_apk.yaml", ".github/workflows/new_daily_tag_play_store_internal_track.yaml"}
        ):
            enable("android")
        if re.match(r"common/src/[^/]+/.+/(io|keepass)/", path):
            enable("io", "android_runtime", "desktop_regressions")
        if path.startswith("common/src/") and "PrivateTemporaryStorage" in path:
            enable("io", "android_runtime", "desktop_regressions")
        if path.startswith("common/src/") and "/nativebundle/" in path:
            enable("desktop", "android", "apple")
        if (
            path == "common/build.gradle.kts"
            or path.startswith(("appleApp/", "appleUi/", "appleAutofill/", "iosApp/", "macosApp/", "xcode/"))
        ):
            enable("apple")
        if path == ".github/workflows/new_tag_release.yaml":
            enable("desktop", "android")

    selected["desktop_run"] = any(selected[flag] for flag in ("desktop", "desktop_regressions", "desktop_native", "apple", "apple_regressions"))
    selected["android_run"] = selected["android"] or selected["android_runtime"]
    hosts = DESKTOP_HOSTS if selected["desktop"] or selected["desktop_native"] else DESKTOP_HOSTS[1:] if selected["desktop_regressions"] else [DESKTOP_HOSTS[1]]
    selected["desktop_matrix"] = {"include": DESKTOP_HOSTS + EXTRA_DESKTOP_HOSTS if full else hosts}
    selected["android_matrix"] = {"include": [{"api": 26}] + ([{"api": 30}] if full or selected["io"] or webview_proxy else [])}
    return selected


def changed_paths(base, head="HEAD", *, cwd=None):
    """Include both sides of renames; return None if the comparison is unknown."""
    if not base or not base.strip("0"):
        return None
    try:
        result = subprocess.run(
            ["git", "diff", "--name-only", "--no-renames", "-z", base, head, "--"],
            cwd=cwd, check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
        )
    except subprocess.CalledProcessError:
        return None
    return [path for path in result.stdout.decode("utf-8", errors="surrogateescape").split("\0") if path]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("paths", nargs="*", help="Repository-relative paths (for local inspection)")
    parser.add_argument("--base", help="Base Git revision; unavailable history selects full coverage")
    parser.add_argument("--head", default="HEAD")
    parser.add_argument("--all", action="store_true", help="All checks on representative hosts")
    parser.add_argument("--full", action="store_true", help="All platforms and runtime checks")
    parser.add_argument("--github-output", default=os.environ.get("GITHUB_OUTPUT"))
    args = parser.parse_args()
    paths = args.paths if args.paths or args.all else changed_paths(args.base, args.head)
    full = args.full or paths is None
    if paths is None and not args.full:
        print("Cannot determine changed paths; selecting full native coverage.", file=sys.stderr)
    result = classify(paths or [], full=full, all_checks=args.all)
    print(json.dumps(result, indent=2))
    if args.github_output:
        with Path(args.github_output).open("a", encoding="utf-8") as output:
            for key, value in result.items():
                output.write(f"{key}={json.dumps(value, separators=(',', ':'))}\n")


if __name__ == "__main__":
    main()
