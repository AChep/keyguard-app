import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from scripts.classify_native_changes import FLAGS, changed_paths, classify

REPOSITORY = Path(__file__).resolve().parents[1]


class NativeChangeClassificationTest(unittest.TestCase):
    def test_mtls_changes_run_real_network_checks_on_all_engines(self):
        for path in (
            "scripts/run_mtls_tests.py",
            "common/src/mtlsTest/kotlin/com/artemchep/keyguard/provider/bitwarden/transport/MutualTlsNetworkChecks.kt",
            "common/src/appleMain/kotlin/com/artemchep/keyguard/provider/bitwarden/transport/BitwardenHttpClientFactoryApple.kt",
            "androidApp/src/mtlsTest/kotlin/com/artemchep/keyguard/test/transport/MutualTlsNetworkTest.kt",
        ):
            with self.subTest(path=path):
                result = classify([path])
                for flag in ("desktop_run", "apple_regressions", "android_run"):
                    self.assertTrue(result[flag], flag)

    def test_network_proxy_changes_run_the_android_proxy_checks(self):
        for path in (
            "common/src/networkProxyJvmTest/kotlin/com/artemchep/keyguard/common/service/http/proxy/NetworkProxyTransportContract.kt",
            "common/src/jvmMain/kotlin/com/artemchep/keyguard/common/service/http/proxy/KeyguardNetworkProxyJvm.kt",
            "common/src/commonMain/kotlin/com/artemchep/keyguard/common/service/http/proxy/NetworkProxyState.kt",
            "common/src/androidMain/kotlin/com/artemchep/keyguard/android/webview/AndroidWebViewProxy.kt",
            "androidApp/src/androidTest/kotlin/com/artemchep/keyguard/test/transport/NetworkProxyAndroidTest.kt",
            "common/src/androidMain/kotlin/com/artemchep/keyguard/feature/auth/bitwarden/twofactor/LoginOtpScreen.android.kt",
        ):
            with self.subTest(path=path):
                result = classify([path])
                self.assertTrue(result["android_run"])
                self.assertFalse(result["apple_regressions"])
                self.assertIn({"api": 30}, result["android_matrix"]["include"])

    def test_portable_upload_and_profile_changes_run_windows_regressions_without_packaging(self):
        for path in (
            "common/src/commonMain/kotlin/com/artemchep/keyguard/provider/bitwarden/upload/PendingUploadFile.kt",
            "common/src/commonMain/kotlin/com/artemchep/keyguard/provider/bitwarden/api/builder/ServerEnvApiUpload.kt",
            "common/src/commonMain/kotlin/com/artemchep/keyguard/provider/bitwarden/sync/v2/bitwarden/ops/SendSyncOps.kt",
            "common/src/commonMain/kotlin/com/artemchep/keyguard/provider/bitwarden/sync/v2/bitwarden/ops/CipherSyncOps.kt",
            "common/src/desktopMain/kotlin/com/artemchep/keyguard/provider/bitwarden/upload/PortablePendingUploadLocations.kt",
            "common/src/desktopTest/kotlin/com/artemchep/keyguard/provider/bitwarden/upload/PortablePendingUploadTest.kt",
            "common/src/desktopTest/kotlin/com/artemchep/keyguard/provider/bitwarden/sync/v2/SyncV2SendUploadIntegrationTest.kt",
            "common/src/desktopTest/kotlin/com/artemchep/keyguard/provider/bitwarden/sync/v2/SyncV2CipherUploadIntegrationTest.kt",
            "common/src/desktopTest/kotlin/com/artemchep/keyguard/provider/bitwarden/sync/v2/SyncV2UploadTestFixtures.kt",
            "common/src/desktopMain/kotlin/com/artemchep/keyguard/copy/PortableDataRoot.kt",
            "common/src/commonMain/kotlin/com/artemchep/keyguard/common/service/backup/BackupRunner.kt",
            "common/src/commonMain/kotlin/com/artemchep/keyguard/common/service/webdav/WebDavClientFactory.kt",
            "common/src/commonMain/kotlin/com/artemchep/keyguard/common/service/imports/BackupImportService.kt",
            "common/src/commonMain/kotlin/com/artemchep/keyguard/feature/imports/ImportSourcePicks.kt",
            "common/src/commonMain/kotlin/com/artemchep/keyguard/feature/imports/ImportSourceFlow.kt",
            "common/src/commonMain/kotlin/com/artemchep/keyguard/feature/webdav/WebDavSettingsStateProducer.kt",
            "common/src/commonTest/kotlin/com/artemchep/keyguard/feature/s3/S3SettingsFormTest.kt",
            "common/src/desktopTest/kotlin/com/artemchep/keyguard/common/service/backup/PortableBackupTest.kt",
            "common/src/commonMain/kotlin/com/artemchep/keyguard/feature/home/settings/backups/AutomaticBackupsSetupEditor.kt",
        ):
            with self.subTest(path=path):
                result = classify([path])
                self.assertTrue(result["desktop_regressions"])
                self.assertFalse(result["desktop"])
                self.assertIn("windows", [row["platform"] for row in result["desktop_matrix"]["include"]])

    def test_startup_adapters_and_package_metadata_select_their_consumers(self):
        result = classify(["desktopApp/src/jvmMain/kotlin/com/artemchep/keyguard/desktop/startup/DesktopLaunchAtLoginService.kt"])
        self.assertTrue(result["desktop"])
        self.assertTrue(result["desktop_regressions"])
        self.assertTrue(result["launch_at_login"])
        self.assertTrue(classify(["desktopApp/msix/AppxManifest.xml"])["desktop"])
        result = classify(["standard/presentation/src/commonMain/kotlin/com/artemchep/keyguard/presentation/startup/DesktopLaunchReason.kt"])
        self.assertTrue(result["desktop_regressions"])
        self.assertTrue(result["apple_regressions"])

    def test_launch_at_login_native_and_kmp_changes_select_desktop_without_mobile(self):
        for path in (
            "util/launch-at-login/rust/crates/keyguard-launch-at-login-core/src/macos.m",
            "util/launch-at-login/rust/crates/keyguard-launch-at-login-core/src/portal.rs",
            "util/launch-at-login/src/commonMain/kotlin/LaunchAtLogin.kt",
            "util/launch-at-login/build.gradle.kts",
        ):
            with self.subTest(path=path):
                result = classify([path])
                for flag in ("launch_at_login", "desktop", "desktop_regressions", "apple", "apple_regressions"):
                    self.assertTrue(result[flag], flag)
                for flag in ("android", "android_runtime", "wear", "crypto"):
                    self.assertFalse(result[flag], flag)
                self.assertEqual(result["native_quality"], "/rust/" in path)

    def test_launch_at_login_tests_keep_regressions_without_package_builds(self):
        for path in (
            "util/launch-at-login/src/commonTest/kotlin/LaunchAtLoginTargetTest.kt",
            "util/launch-at-login/src/macosArm64Test/kotlin/NativeLaunchAtLoginTest.kt",
            "util/launch-at-login/rust/crates/keyguard-launch-at-login-core/tests/registration.rs",
        ):
            with self.subTest(path=path):
                result = classify([path])
                self.assertTrue(result["launch_at_login"])
                self.assertTrue(result["desktop_regressions"])
                self.assertTrue(result["apple_regressions"])
                self.assertFalse(result["desktop"])
                self.assertFalse(result["apple"])
                self.assertFalse(result["android"])

    def test_launch_at_login_fixtures_select_only_their_runner(self):
        for path in ("util/launch-at-login/tests/macos/service_test.m", "util/launch-at-login/tests/macos/run.sh"):
            with self.subTest(path=path):
                result = classify([path])
                enabled = {flag for flag in FLAGS if result[flag]}
                self.assertEqual(enabled, {"launch_at_login", "apple_regressions"})
                self.assertEqual(["macos"], [host["platform"] for host in result["desktop_matrix"]["include"]])
        for path in ("util/launch-at-login/tests/test_stage_fixture.py", "util/launch-at-login/tests/stage_fixture.py"):
            with self.subTest(path=path):
                result = classify([path])
                self.assertEqual(set(), {flag for flag in FLAGS if result[flag]})
                self.assertFalse(result["desktop_run"])

    def test_launch_at_login_platform_adapters_select_their_package_consumers(self):
        for source_set, expected in (("desktopMain", (True, False)), ("appleInteropMain", (False, True)),
                                     ("nativeInterop", (False, True))):
            with self.subTest(source_set=source_set):
                result = classify([f"util/launch-at-login/src/{source_set}/kotlin/NativeLaunchAtLogin.kt"])
                self.assertEqual((result["desktop"], result["apple"]), expected)
                self.assertTrue(result["launch_at_login"])
                self.assertFalse(result["android"])

    def test_docs_translations_and_ui_do_not_build_native_packages(self):
        result = classify([
            "docs/architecture/native-crypto.md",
            "util/io/README.md",
            "common/src/commonMain/composeResources/values/strings.xml",
            "desktopApp/src/jvmMain/kotlin/com/artemchep/keyguard/desktop/ui/PopupComposeDialog.kt",
            "androidApp/src/main/java/com/artemchep/keyguard/ui/MainScreen.kt",
        ])
        self.assertFalse(any(result[flag] for flag in FLAGS))

    def test_crypto_rust_change_keeps_quality_and_representative_packages(self):
        result = classify(["util/crypto/rust/crates/keyguard-crypto-core/src/lib.rs"])
        for flag in ("crypto", "fuzz", "desktop", "android", "apple"):
            self.assertTrue(result[flag], flag)
        self.assertEqual([row["os"] for row in result["desktop_matrix"]["include"]], ["ubuntu-24.04", "xcode-27", "windows-2025"])
        self.assertEqual(result["android_matrix"], {"include": [{"api": 26}]})
        self.assertFalse(result["wear"])

    def test_io_keeps_both_android_seccomp_boundaries(self):
        for path in (
            "util/io/rust/crates/keyguard-io-core/src/fsops.rs",
            "util/io/src/jvmMain/kotlin/com/artemchep/keyguard/util/io/bridge/NativeIoBridge.kt",
            "androidApp/src/androidTest/kotlin/com/artemchep/keyguard/test/io/NativeIoAtomicDirectorySmokeTest.kt",
        ):
            with self.subTest(path=path):
                result = classify([path])
                self.assertTrue(result["io"])
                self.assertTrue(result["android_run"])
                self.assertEqual(result["android_matrix"], {"include": [{"api": 26}, {"api": 30}]})

    def test_kotlin_only_modules_select_consumers_and_native_protocol_tests(self):
        for module in ("webauthn", "dns"):
            with self.subTest(module=module):
                result = classify([f"util/{module}/src/commonMain/kotlin/Protocol.kt"])
                for flag in ("desktop", "android", "apple", "apple_regressions"):
                    self.assertTrue(result[flag], flag)
                self.assertFalse(result["crypto"])
                self.assertFalse(result["native_quality"])

                result = classify([f"util/{module}/src/commonTest/kotlin/ProtocolTest.kt"])
                self.assertTrue(result["apple_regressions"])
                for flag in ("desktop", "android", "apple", "crypto"):
                    self.assertFalse(result[flag], flag)

    def test_security_key_modules_select_native_desktop_and_apple_consumers(self):
        for module in ("fido2", "yubikey"):
            with self.subTest(module=module):
                result = classify([f"util/{module}/rust/crates/keyguard-{module}-core/src/protocol.rs"])
                for flag in ("desktop", "desktop_regressions", "apple", "apple_regressions", "native_quality"):
                    self.assertTrue(result[flag], flag)
                self.assertFalse(result["android"])
                self.assertTrue(classify([f"util/{module}/src/commonMain/kotlin/Client.kt"])["android"])

    def test_windows_passkey_rust_selects_desktop_consumers_and_quality(self):
        for path in (
            "util/windows-passkeys/rust/crates/keyguard-windows-passkeys-core/src/windows/com.rs",
            "util/windows-passkeys/rust/crates/keyguard-windows-passkeys-jni/Cargo.toml",
        ):
            with self.subTest(path=path):
                result = classify([path])
                enabled = {flag for flag in FLAGS if result[flag]}
                self.assertEqual(enabled, {"desktop", "desktop_regressions", "native_quality"})
                self.assertEqual([row["platform"] for row in result["desktop_matrix"]["include"]], ["linux", "macos", "windows"])

    def test_windows_passkey_kotlin_and_build_changes_skip_rust_quality(self):
        for path in (
            "util/windows-passkeys/src/commonMain/kotlin/WindowsPasskeyRequest.kt",
            "util/windows-passkeys/src/desktopMain/kotlin/WindowsPasskeys.kt",
            "util/windows-passkeys/build.gradle.kts",
        ):
            with self.subTest(path=path):
                result = classify([path])
                enabled = {flag for flag in FLAGS if result[flag]}
                self.assertEqual(enabled, {"desktop", "desktop_regressions"})

    def test_windows_passkey_kotlin_tests_keep_windows_coverage_without_packaging(self):
        for source_set in ("commonTest", "desktopTest"):
            with self.subTest(source_set=source_set):
                result = classify([f"util/windows-passkeys/src/{source_set}/kotlin/WindowsPasskeysTest.kt"])
                enabled = {flag for flag in FLAGS if result[flag]}
                self.assertEqual(enabled, {"desktop_regressions"})
                self.assertTrue(result["desktop_run"])
                self.assertEqual([row["platform"] for row in result["desktop_matrix"]["include"]], ["macos", "windows"])

    def test_windows_passkey_rust_tests_keep_platform_quality_without_packaging(self):
        for relative in ("src/windows/tests.rs", "src/requests_tests.rs", "tests/compatibility.rs"):
            with self.subTest(relative=relative):
                result = classify([f"util/windows-passkeys/rust/crates/keyguard-windows-passkeys-core/{relative}"])
                enabled = {flag for flag in FLAGS if result[flag]}
                self.assertEqual(enabled, {"desktop_regressions", "native_quality"})
                self.assertEqual([row["platform"] for row in result["desktop_matrix"]["include"]], ["macos", "windows"])

    def test_windows_passkey_abi_changes_require_windows_quality(self):
        for relative in (".gitattributes", "headers/webauthn.h", "headers.sha256", "probe.cpp", "iid.cpp", "check.ps1", "test-integration.ps1"):
            with self.subTest(relative=relative):
                result = classify([f"util/windows-passkeys/abi/{relative}"])
                enabled = {flag for flag in FLAGS if result[flag]}
                self.assertEqual(enabled, {"desktop_regressions", "native_quality"})
                self.assertTrue(result["desktop_run"])

    def test_windows_passkey_schema_selects_drift_and_fixture_checks(self):
        result = classify(["util/windows-passkeys/schema/windows_passkeys.proto"])
        enabled = {flag for flag in FLAGS if result[flag]}
        self.assertEqual(enabled, {"desktop", "desktop_regressions", "native_quality"})

        # The shared fixtures are test data.
        result = classify(["util/windows-passkeys/schema/fixtures/commands.pbhex"])
        enabled = {flag for flag in FLAGS if result[flag]}
        self.assertEqual(enabled, {"desktop_regressions", "native_quality"})

    def test_network_cost_selects_the_platform_that_uses_each_source(self):
        cases = {
            "rust/crates/keyguard-network-cost-core/src/linux.rs": {"desktop", "desktop_regressions", "native_quality"},
            "rust/crates/keyguard-network-cost-core/src/linux_tests.rs": {"desktop_regressions", "native_quality"},
            "src/desktopMain/kotlin/DesktopNetworkCostMonitor.kt": {"desktop", "desktop_regressions"},
            "src/desktopTest/kotlin/DesktopNetworkCostMonitorTest.kt": {"desktop_regressions"},
            "src/androidMain/kotlin/AndroidNetworkCostMonitor.kt": {"android"},
            "src/androidHostTest/kotlin/AndroidNetworkCostTest.kt": set(),
            "src/appleMain/kotlin/AppleNetworkCostMonitor.kt": {"apple", "apple_regressions"},
            "src/appleTest/kotlin/AppleNetworkCostTest.kt": {"apple_regressions"},
            "src/commonMain/kotlin/NetworkCost.kt": {"desktop", "desktop_regressions", "android", "apple", "apple_regressions"},
            "build.gradle.kts": {"desktop", "desktop_regressions", "android", "apple", "apple_regressions"},
            "README.md": set(),
        }
        for relative, expected in cases.items():
            with self.subTest(relative=relative):
                result = classify([f"util/network-cost/{relative}"])
                self.assertEqual({flag for flag in FLAGS if result[flag]}, expected)

    def test_protocol_generator_selects_only_the_drift_checks(self):
        for path in (
            "scripts/native_protocol.py",
            "util/ffi/tools/native-protocol/src/main.rs",
            "util/ffi/tools/native-protocol/Cargo.lock",
        ):
            with self.subTest(path=path):
                result = classify([path])
                enabled = {flag for flag in FLAGS if result[flag]}
                self.assertEqual(enabled, {"crypto", "native_quality"})

    def test_ffi_selects_every_native_bridge_consumer(self):
        consumers = ("io", "instance", "agent_ipc", "launch_at_login", "desktop", "desktop_regressions", "android", "apple", "apple_regressions")
        for path in (
            "util/ffi/rust/crates/keyguard-ffi/src/operation.rs",
            "util/ffi/rust/crates/keyguard-ffi/src/java.rs",
            "util/ffi/src/jvmMain/kotlin/com/artemchep/keyguard/util/ffi/JniLibrary.kt",
        ):
            with self.subTest(path=path):
                result = classify([path])
                for flag in consumers:
                    self.assertTrue(result[flag], flag)
                self.assertFalse(result["crypto"])
                self.assertIn("windows", [host["platform"] for host in result["desktop_matrix"]["include"]])
        self.assertTrue(classify(["util/ffi/rust/crates/keyguard-ffi/src/lib.rs"])["native_quality"])

        result = classify(["util/ffi/rust/crates/keyguard-ffi/tests/redacting_hook.rs"])
        self.assertTrue(result["native_quality"])
        for flag in consumers:
            self.assertFalse(result[flag], flag)

    def test_authenticator_fork_runs_fido2_consumers_and_fork_tests(self):
        for path in (
            "thirdParty/rust/authenticator-0.5.0-keyguard/src/ctap2/commands/get_assertion.rs",
            "thirdParty/rust/authenticator-0.5.0-keyguard/src/ctap2/commands/get_assertion/keyguard_tests.rs",
        ):
            with self.subTest(path=path):
                result = classify([path])
                for flag in ("desktop", "desktop_regressions", "apple", "apple_regressions", "native_quality"):
                    self.assertTrue(result[flag], flag)
                for flag in ("crypto", "android", "fuzz"):
                    self.assertFalse(result[flag], flag)
        for path in ("thirdParty/rust/Cargo.toml", "thirdParty/rust/Cargo.lock"):
            self.assertTrue(classify([path])["native_quality"])

    def test_browser_vectors_select_the_crypto_and_cli_checks(self):
        for path in (
            "browserExtension/protocol/vectors/noise_xx.json",
            "browserExtension/protocol/vectors/websocket.json",
        ):
            with self.subTest(path=path):
                result = classify([path])
                # The same checks as a commonCli/ change, and the crypto ones.
                self.assertEqual(
                    {flag for flag in FLAGS if result[flag]},
                    {flag for flag in FLAGS if classify(["commonCli/src/browser.rs"])[flag]} | {"crypto"},
                )
                self.assertFalse(result["android"])

    def test_fuzz_only_edit_does_not_rebuild_apps(self):
        result = classify(["util/crypto/rust/fuzz/fuzz_targets/dispatch.rs"])
        self.assertTrue(result["fuzz"])
        self.assertFalse(result["desktop"])
        self.assertFalse(result["android"])
        self.assertFalse(result["apple"])

    def test_native_dependencies_are_not_silently_omitted(self):
        cases = {
            "util/age/rust/crates/keyguard-age-core/Cargo.toml": (True, True, True),
            "util/io/rust/crates/keyguard-io-core/Cargo.toml": (True, True, True),
            "util/zxcvbn/rust/crates/keyguard-zxcvbn-core/Cargo.toml": (True, True, True),
            "util/zip/rust/crates/keyguard-zip-core/Cargo.toml": (False, False, True),
            "util/instance/rust/crates/keyguard-instance-core/Cargo.toml": (True, False, False),
            "util/ffi/rust/crates/keyguard-ffi/Cargo.toml": (True, True, True),
            "util/agent-ipc/rust/crates/keyguard-agent-ipc-core/Cargo.toml": (True, False, True),
        }
        for path, expected in cases.items():
            with self.subTest(path=path):
                result = classify([path])
                self.assertEqual(tuple(result[flag] for flag in ("desktop", "android", "apple")), expected)
                self.assertTrue(result["native_quality"])
        manifests = [path.relative_to(REPOSITORY).as_posix() for path in REPOSITORY.glob("util/*/rust/crates/*/Cargo.toml")]
        self.assertLessEqual(set(cases), set(manifests))
        for path in manifests:
            with self.subTest(path=path):
                result = classify([path])
                self.assertTrue(result["native_quality"] or result["crypto"])
                self.assertTrue(result["desktop"] or result["android"] or result["apple"])

    def test_device_sync_modules_select_their_consumers(self):
        # WebRTC ships on desktop, Android and Apple; Wear is covered by the
        # full manual matrix, as for the other modules. Noise runs in util/crypto.
        for module in ("webrtc",):
            cases = {
                f"util/{module}/rust/crates/keyguard-{module}-core/src/lib.rs": (True, True, True, True),
                f"util/{module}/rust/crates/keyguard-{module}-core/tests/round_trip.rs": (True, False, False, False),
                f"util/{module}/src/commonMain/kotlin/Native.kt": (False, True, True, True),
                f"util/{module}/src/jvmMain/kotlin/NativeJni.kt": (False, True, True, False),
                f"util/{module}/src/appleInteropMain/kotlin/Native.kt": (False, False, False, True),
                f"util/{module}/src/commonTest/kotlin/LoopbackTest.kt": (False, False, False, False),
            }
            for path, expected in cases.items():
                with self.subTest(path=path):
                    result = classify([path])
                    self.assertEqual(
                        tuple(result[flag] for flag in ("native_quality", "desktop", "android", "apple")),
                        expected,
                    )
                    self.assertFalse(result["wear"])

    def test_sync_protocol_transport_relay_server_and_e2e_select_no_native_jobs(self):
        result = classify([
            "feature/p2p-sync/build.gradle.kts",
            "feature/p2p-sync/src/commonMain/kotlin/com/artemchep/keyguard/feature/p2psync/Hlc.kt",
            "feature/p2p-sync/src/commonTest/kotlin/com/artemchep/keyguard/feature/p2psync/HlcTest.kt",
            "server/relay/Cargo.toml",
            "server/relay/Cargo.lock",
            "server/relay/Dockerfile",
            "server/relay/src/main.rs",
            "server/relay/tests/rooms.rs",
            ".github/workflows/check_relay.yml",
            ".github/workflows/new_release_deploy_relay.yml",
            "feature/p2p-webrtc/build.gradle.kts",
            "feature/p2p-webrtc/src/commonMain/kotlin/com/artemchep/keyguard/feature/p2pwebrtc/WebRtcTransport.kt",
            "feature/p2p-webrtc/src/commonTest/kotlin/com/artemchep/keyguard/feature/p2pwebrtc/WebRtcTransportTest.kt",
            "integration/p2pE2eTest/build.gradle.kts",
            "integration/p2pE2eTest/src/p2pE2eTest/kotlin/com/artemchep/keyguard/integration/p2p/RelayServer.kt",
            ".github/workflows/check_p2p_e2e.yaml",
        ])
        self.assertFalse(any(result[flag] for flag in FLAGS))
        self.assertFalse(result["desktop_run"])
        self.assertFalse(result["android_run"])

    def test_device_sync_supply_chain_policy_selects_rust_quality(self):
        result = classify([".github/native-p2p-deny.toml"])
        for flag in FLAGS:
            self.assertEqual(result[flag], flag == "native_quality", flag)

    def test_cargo_tools_select_their_consuming_jobs(self):
        result = classify([".github/actions/setup_cargo_tools/action.yml"])
        for flag in FLAGS:
            self.assertEqual(result[flag], flag in {"crypto", "fuzz", "native_quality"}, flag)
        self.assertFalse(result["desktop_run"])
        self.assertFalse(result["android_run"])

    def test_xcode_selection_selects_only_the_native_apple_checks(self):
        result = classify([".github/actions/setup_xcode/action.yml"])
        for flag in FLAGS:
            self.assertEqual(result[flag], flag in {"apple", "apple_regressions"}, flag)
        self.assertEqual([(row["platform"], row["arch"]) for row in result["desktop_matrix"]["include"]], [("macos", "aarch64")])
        self.assertFalse(result["android_run"])

    def test_jni_source_sets_select_only_their_consuming_platforms(self):
        cases = {
            "util/crypto/src/androidMain/kotlin/NativeCryptoLibraryLoader.android.kt": (False, True, False),
            "util/io/src/androidMain/kotlin/NativeIoLibraryLoader.android.kt": (False, True, False),
            "util/zxcvbn/src/desktopMain/kotlin/NativeZxcvbnLibraryLoader.kt": (True, False, False),
            "util/io/src/desktopMain/kotlin/NativeIoLibraryLoader.kt": (True, False, False),
            "util/crypto/src/jvmCommonMain/kotlin/NativeCryptoJni.kt": (True, True, False),
            "util/io/src/jvmMain/kotlin/NativeIoJni.kt": (True, True, False),
            "util/zxcvbn/src/jvmMain/kotlin/NativeZxcvbnJni.kt": (True, True, False),
        }
        for path, expected in cases.items():
            with self.subTest(path=path):
                result = classify([path])
                self.assertEqual(tuple(result[flag] for flag in ("desktop", "android", "apple")), expected)
                self.assertFalse(result["apple_regressions"])
                self.assertEqual(result["desktop_run"], expected[0])

    def test_apple_sources_do_not_select_jni_regressions_or_android(self):
        for path in (
            "util/io/src/appleMain/kotlin/FileLastModified.apple.kt",
            "util/crypto/src/appleInteropMain/kotlin/NativeCryptoPlatform.apple.kt",
            "util/zxcvbn/src/nativeInterop/cinterop/nativeZxcvbn.def",
            "util/io/src/iosMain/kotlin/NativeIoIos.kt",
        ):
            with self.subTest(path=path):
                result = classify([path])
                self.assertTrue(result["apple"])
                self.assertFalse(result["desktop"])
                self.assertFalse(result["desktop_regressions"])
                self.assertFalse(result["android_run"])
                self.assertFalse(result["io"])
                self.assertEqual([host["platform"] for host in result["desktop_matrix"]["include"]], ["macos"])

    def test_instance_apple_bridge_and_macos_sources_need_only_native_macos(self):
        for path in (
            "util/instance/src/appleInteropMain/kotlin/NativeInstance.kt",
            "util/instance/src/nativeInterop/cinterop/nativeInstance.def",
            "util/io/src/macosArm64Main/kotlin/NativeIoMac.kt",
            "util/instance/src/macosArm64Test/kotlin/NativeInstanceTest.kt",
        ):
            with self.subTest(path=path):
                result = classify([path])
                self.assertTrue(result["apple_regressions"])
                self.assertFalse(result["desktop"])
                self.assertFalse(result["apple"])
                self.assertFalse(result["android_run"])
                self.assertFalse(result["instance"])
                self.assertEqual([host["platform"] for host in result["desktop_matrix"]["include"]], ["macos"])

    def test_agent_ipc_shared_sources_select_desktop_and_native_macos_consumers(self):
        for path in (
            "util/agent-ipc/rust/crates/keyguard-agent-ipc-core/src/windows.rs",
            "util/agent-ipc/rust/crates/keyguard-agent-ipc-c/include/keyguard_agent_ipc.h",
            "util/agent-ipc/src/commonMain/kotlin/com/artemchep/keyguard/util/agentipc/AgentIpcHost.kt",
            "util/agent-ipc/build.gradle.kts",
        ):
            with self.subTest(path=path):
                result = classify([path])
                enabled = {flag for flag in FLAGS if result[flag]}
                expected = {"agent_ipc", "desktop", "desktop_regressions", "apple", "apple_regressions"}
                if "/rust/" in path:
                    expected.add("native_quality")
                self.assertEqual(enabled, expected)
                self.assertEqual([row["platform"] for row in result["desktop_matrix"]["include"]], ["linux", "macos", "windows"])

    def test_agent_ipc_jni_binding_selects_only_desktop(self):
        result = classify(["util/agent-ipc/src/desktopMain/kotlin/com/artemchep/keyguard/util/agentipc/NativeAgentIpcJni.kt"])
        enabled = {flag for flag in FLAGS if result[flag]}
        self.assertEqual(enabled, {"agent_ipc", "desktop", "desktop_regressions"})

    def test_agent_ipc_apple_binding_selects_only_native_macos(self):
        for path in (
            "util/agent-ipc/src/appleInteropMain/kotlin/com/artemchep/keyguard/util/agentipc/NativeAgentIpc.kt",
            "util/agent-ipc/src/macosArm64Main/kotlin/com/artemchep/keyguard/util/agentipc/AgentIpcTaskPeer.kt",
            "util/agent-ipc/src/nativeInterop/cinterop/nativeAgentIpc.def",
        ):
            with self.subTest(path=path):
                result = classify([path])
                enabled = {flag for flag in FLAGS if result[flag]}
                self.assertEqual(enabled, {"agent_ipc", "apple", "apple_regressions"})
                self.assertEqual([host["platform"] for host in result["desktop_matrix"]["include"]], ["macos"])

    def test_agent_ipc_rust_tests_keep_platform_regressions_without_packaging(self):
        for relative in ("tests/wake.rs", "tests/windows_pipe.rs", "src/unix/tests.rs"):
            with self.subTest(relative=relative):
                result = classify([f"util/agent-ipc/rust/crates/keyguard-agent-ipc-core/{relative}"])
                enabled = {flag for flag in FLAGS if result[flag]}
                self.assertEqual(enabled, {"agent_ipc", "desktop_regressions", "native_quality"})
                self.assertEqual([row["platform"] for row in result["desktop_matrix"]["include"]], ["macos", "windows"])

    def test_agent_ipc_kotlin_tests_select_their_platform_regressions(self):
        cases = {
            "commonTest": {"agent_ipc", "desktop_regressions", "apple_regressions"},
            "desktopTest": {"agent_ipc", "desktop_regressions"},
            "macosArm64Test": {"agent_ipc", "apple_regressions"},
        }
        for source_set, expected in cases.items():
            with self.subTest(source_set=source_set):
                result = classify([f"util/agent-ipc/src/{source_set}/kotlin/com/artemchep/keyguard/util/agentipc/AgentIpcHostTest.kt"])
                enabled = {flag for flag in FLAGS if result[flag]}
                self.assertEqual(enabled, expected)

    def test_zip_jvm_implementation_does_not_request_native_work(self):
        result = classify(["util/zip/src/jvmMain/kotlin/Zip4jArchive.kt"])
        self.assertFalse(any(result[flag] for flag in FLAGS))

    def test_io_android_bridge_retains_seccomp_matrix_without_desktop_hosts(self):
        result = classify(["util/io/src/androidMain/kotlin/NativeIoLibraryLoader.android.kt"])
        self.assertTrue(result["io"])
        self.assertTrue(result["android"])
        self.assertFalse(result["desktop_run"])
        self.assertEqual(result["android_matrix"]["include"], [{"api": 26}, {"api": 30}])

    def test_packaged_desktop_icons_trigger_bundle_checks(self):
        for name in ("icon.png", "icon.icns", "icon.ico"):
            with self.subTest(name=name):
                result = classify([f"desktopApp/{name}"])
                self.assertTrue(result["desktop"])
                self.assertFalse(result["android"])

    def test_packaging_actions_and_configuration_request_packages_not_crypto_quality(self):
        for path in (
            ".github/actions/build_appimage/build.sh",
            ".github/actions/build_flatpak/action.yml",
            ".github/workflows/new_flatpak.yaml",
            "desktopApp/proguard-rules.pro",
            "desktopApp/default.entitlements",
            "desktopApp/src/jvmMain/kotlin/com/artemchep/keyguard/desktop/nativebundle/NativeBundleSmoke.kt",
        ):
            with self.subTest(path=path):
                result = classify([path])
                self.assertTrue(result["desktop"])
                self.assertFalse(result["crypto"])
                self.assertFalse(result["android"])

    def test_android_packaging_paths_are_covered_without_desktop(self):
        for path in (
            "androidApp/build.gradle.kts",
            "wearApp/proguard-rules.pro",
            "wearApp/src/main/AndroidManifest.xml",
            ".github/actions/setup_android_ndk/action.yml",
        ):
            with self.subTest(path=path):
                result = classify([path])
                self.assertTrue(result["android"])
                self.assertFalse(result["desktop"])
                self.assertFalse(result["crypto"])

    def test_test_only_changes_do_not_build_packages(self):
        for path in (
            "buildPlugins/src/test/kotlin/CargoTest.kt",
            "scripts/test_verify_native_bundle.py",
            "util/io/src/desktopTest/kotlin/NativeIoTest.kt",
            "util/instance/src/commonTest/kotlin/InstanceTest.kt",
            "desktopApp/src/jvmTest/kotlin/com/artemchep/keyguard/desktop/instance/InstanceDirectoriesTest.kt",
            "appleApp/src/appleTest/kotlin/NativeBundleSmokeTest.kt",
            "util/io/rust/crates/keyguard-io-core/tests/atomic.rs",
            "util/crypto/rust/crates/keyguard-crypto-core/tests/properties.rs",
            "desktopLibNative/src/tests/encoding.rs",
            "desktopSshAgent/src/tests/socket.rs",
            "androidSshAgent/src/tests/peer.rs",
            "thirdParty/rust/ssh-key-0.6.7-keyguard/tests/keys.rs",
        ):
            with self.subTest(path=path):
                result = classify([path])
                self.assertFalse(any(result[flag] for flag in ("desktop", "android", "apple")))

    def test_native_helper_test_runs_all_hosts_without_packaging(self):
        result = classify(["desktopLibNative/src/tests/encoding.rs"])
        self.assertTrue(result["desktop_native"])
        self.assertTrue(result["desktop_run"])
        self.assertFalse(result["desktop"])
        self.assertEqual(len(result["desktop_matrix"]["include"]), 3)

    def test_io_native_changes_also_check_the_instance_consumer(self):
        for path in (
            "util/io/rust/crates/keyguard-io-core/src/windows_file.rs",
            "util/io/rust/crates/keyguard-io-core/src/windows_nt.rs",
            "util/io/rust/crates/keyguard-io-core/Cargo.toml",
        ):
            with self.subTest(path=path):
                result = classify([path])
                self.assertTrue(result["instance"])
                self.assertTrue(result["desktop_regressions"])
                self.assertIn("windows", [row["platform"] for row in result["desktop_matrix"]["include"]])

    def test_crypto_test_change_keeps_quality_without_fuzz_or_packages(self):
        result = classify(["util/crypto/rust/crates/keyguard-crypto-core/tests/properties.rs"])
        self.assertTrue(result["crypto"])
        self.assertFalse(result["fuzz"])
        self.assertFalse(result["desktop_run"])

    def test_cfg_test_io_module_retains_quality_and_os_regressions(self):
        result = classify(["util/io/rust/crates/keyguard-io-core/src/crash_tests.rs"])
        self.assertTrue(result["native_quality"])
        self.assertTrue(result["io"])
        self.assertTrue(result["desktop_regressions"])
        self.assertEqual([row["platform"] for row in result["desktop_matrix"]["include"]], ["macos", "windows"])
        self.assertFalse(result["desktop"])
        self.assertFalse(result["android_run"])

    def test_cfg_test_agent_modules_remain_with_agent_workflows(self):
        for path in (
            "desktopSshAgent/src/src/agent/tests.rs",
            "desktopGpgAgent/src/src/assuan/tests.rs",
        ):
            with self.subTest(path=path):
                result = classify([path])
                self.assertFalse(any(result[flag] for flag in FLAGS))

    def test_standalone_termux_agent_does_not_rebuild_app_bundles(self):
        for path in (
            "androidSshAgent/src/src/main.rs",
            "androidSshAgent/src/Cargo.toml",
            "androidSshAgent/build.gradle.kts",
        ):
            with self.subTest(path=path):
                result = classify([path])
                self.assertFalse(any(result[flag] for flag in FLAGS))

    def test_shared_rust_agents_affect_desktop_helpers_but_not_apk_bundles(self):
        for path in (
            "commonAgent/src/lib.rs",
            "commonAgent/ipc/src/frame.rs",
            "commonSshAgent/src/lib.rs",
        ):
            with self.subTest(path=path):
                result = classify([path])
                self.assertTrue(result["desktop"])
                self.assertTrue(result["desktop_native"])
                self.assertFalse(result["android_run"])

    def test_shared_agent_identity_lints_the_cli_helpers(self):
        for path in (
            "commonAgent/src/caller_guard.rs",
            "commonAgent/ipc/src/frame.rs",
            "commonAgent/proto/caller.proto",
        ):
            with self.subTest(path=path):
                self.assertTrue(classify([path])["native_quality"])
        self.assertFalse(classify(["commonSshAgent/src/lib.rs"])["native_quality"])
        self.assertFalse(classify(["commonAgent/src/tests.rs"])["native_quality"])

    def test_android_test_edits_run_only_the_android_runtime(self):
        result = classify(["androidApp/src/androidTest/kotlin/com/artemchep/keyguard/test/io/NativeIoAtomicDirectorySmokeTest.kt"])
        self.assertTrue(result["android_run"])
        self.assertFalse(result["android"])
        self.assertFalse(result["desktop_run"])

    def test_platform_only_regressions_reuse_hosts_without_linux_duplication(self):
        result = classify(["util/io/src/desktopTest/kotlin/NativeIoTest.kt"])
        self.assertTrue(result["io"])
        self.assertTrue(result["desktop_run"])
        self.assertFalse(result["desktop"])
        self.assertEqual([row["platform"] for row in result["desktop_matrix"]["include"]], ["macos", "windows"])

    def test_shared_probe_and_desktop_jna_loader_trigger_packages(self):
        shared = classify(["common/src/commonMain/kotlin/com/artemchep/keyguard/nativebundle/NativeBundleProbe.kt"])
        self.assertTrue(all(shared[flag] for flag in ("desktop", "android", "apple")))
        desktop = classify(["desktopLibJvm/src/jvmMain/kotlin/com/artemchep/keyguard/desktop/Native/DesktopLibJna.kt"])
        self.assertTrue(desktop["desktop"])
        self.assertFalse(desktop["android"])

    def test_native_apple_app_changes_build_consumers(self):
        for path in (
            "appleApp/build.gradle.kts",
            "appleApp/src/appleMain/kotlin/KeyguardCore.kt",
            "appleUi/Sources/KeyguardUI/Screen.swift",
            "appleAutofill/CredentialProviderViewController.swift",
            "iosApp/iosApp/KeyguardIosApp.swift",
            "macosApp/project.yml",
            "xcode/keyguard-common.yml",
        ):
            with self.subTest(path=path):
                result = classify([path])
                self.assertTrue(result["apple"])
                self.assertFalse(result["desktop"])
                self.assertFalse(result["android_run"])
                # The macOS host of the desktop job builds the Apple apps.
                self.assertTrue(result["desktop_run"])
                self.assertEqual([row["platform"] for row in result["desktop_matrix"]["include"]], ["macos"])

    def test_apple_bridge_tests_select_macos_regressions(self):
        result = classify(["appleApp/src/appleTest/kotlin/NativeBundleSmokeTest.kt"])
        self.assertTrue(result["apple_regressions"])
        self.assertTrue(result["desktop_run"])
        self.assertFalse(result["apple"])

    def test_gpg_helper_changes_build_native_apple_consumers(self):
        for path in ("desktopGpgAgent/src/main.rs", "commonAgent/src/lib.rs", "commonGpgAgent/src/lib.rs"):
            with self.subTest(path=path):
                result = classify([path])
                self.assertTrue(result["apple"])
                self.assertTrue(result["desktop"])

    def test_cli_helper_changes_build_desktop_and_apple_consumers(self):
        for path in (
            "commonCli/src/cli.rs",
            "desktopCli/src/src/main.rs",
            "desktopCliAgent/src/src/broker.rs",
            "desktopCliAgent/src/tests/broker_lifecycle.rs",
        ):
            with self.subTest(path=path):
                result = classify([path])
                for flag in ("desktop", "desktop_native", "apple", "native_quality"):
                    self.assertTrue(result[flag])

    def test_browser_host_changes_build_only_desktop_consumers(self):
        for path in (
            "desktopBrowserHost/src/src/host.rs",
            "desktopBrowserHost/src/Cargo.toml",
            "desktopBrowserHost/build.gradle.kts",
        ):
            with self.subTest(path=path):
                result = classify([path])
                self.assertEqual(
                    {flag for flag in FLAGS if result[flag]},
                    {"desktop", "desktop_native", "native_quality"},
                )
        # Tests run in Rust quality and on Windows, without building packages.
        result = classify(["desktopBrowserHost/src/tests/browser_host.rs"])
        self.assertEqual({flag for flag in FLAGS if result[flag]}, {"desktop_native", "native_quality"})
        self.assertTrue(result["desktop_run"])

    def test_agent_ipc_replays_the_cli_and_helper_clients(self):
        for path in (
            "commonCli/src/transport.rs",
            "desktopCliAgent/proto/fixtures/requests.pbhex",
            "commonAgent/ipc/src/stream.rs",
            "commonAgent/ipc/tests/stream.rs",
            "commonAgent/src/tests.rs",
        ):
            with self.subTest(path=path):
                self.assertTrue(classify([path])["agent_ipc"])
        self.assertFalse(classify(["desktopCli/src/src/main.rs"])["agent_ipc"])
        # Helper tests still build no packages.
        result = classify(["commonAgent/ipc/tests/stream.rs"])
        self.assertEqual({flag for flag in FLAGS if result[flag]}, {"agent_ipc"})

    def test_desktop_agent_services_select_agent_ipc_regressions(self):
        cases = {
            "common/src/commonMain/kotlin/com/artemchep/keyguard/common/service/agent/AgentPacketSession.kt": True,
            "common/src/commonTest/kotlin/com/artemchep/keyguard/common/service/cli/agent/CliAgentConnectionTest.kt": True,
            "common/src/desktopMain/kotlin/com/artemchep/keyguard/common/service/agent/AgentManager.kt": False,
            "common/src/jvmMain/kotlin/com/artemchep/keyguard/common/service/sshagent/SshAgentTcpProtocol.kt": False,
            "common/src/desktopTest/kotlin/com/artemchep/keyguard/common/service/gpgagent/GpgAgentIpcAuthenticationTest.kt": False,
            "common/src/jvmTest/kotlin/com/artemchep/keyguard/common/service/sshagent/SshAgentProtocolTest.kt": False,
        }
        for path, native_macos in cases.items():
            with self.subTest(path=path):
                result = classify([path])
                expected = {"agent_ipc", "desktop_regressions"} | ({"apple_regressions"} if native_macos else set())
                self.assertEqual({flag for flag in FLAGS if result[flag]}, expected)
                self.assertEqual([row["platform"] for row in result["desktop_matrix"]["include"]], ["macos", "windows"])
        for path in (
            "common/src/androidMain/kotlin/com/artemchep/keyguard/common/service/sshagent/AndroidSshAgent.kt",
            "common/src/desktopMain/kotlin/com/artemchep/keyguard/common/service/keyboard/KeyboardShortcuts.kt",
        ):
            with self.subTest(path=path):
                self.assertFalse(classify([path])["agent_ipc"])

    def test_targeted_manual_keeps_representative_hosts(self):
        result = classify([], all_checks=True)
        self.assertTrue(result["desktop"])
        self.assertTrue(result["android"])
        self.assertEqual(len(result["desktop_matrix"]["include"]), 3)
        self.assertFalse(result["wear"])

    def test_shared_toolchain_and_build_plugins_request_all_semantic_checks(self):
        for path in ("rust-toolchain.toml", ".cargo/config.toml", "buildPlugins/src/main/kotlin/Cargo.kt", ".github/actions/prefetch_native/prefetch.sh", "gradle/libs.versions.toml"):
            with self.subTest(path=path):
                result = classify([path])
                self.assertTrue(all(result[flag] for flag in FLAGS if flag != "wear"))

    def test_root_cargo_workspace_requests_all_but_native_crypto_checks(self):
        for path in ("Cargo.toml", "Cargo.lock"):
            with self.subTest(path=path):
                result = classify([path])
                for flag in FLAGS:
                    self.assertEqual(result[flag], flag not in {"crypto", "fuzz", "wear"}, flag)

    def test_security_policy_records_keep_validation(self):
        # The export lists are text files, but not documentation.
        for path in (".github/native-crypto-exceptions.toml", ".github/native-crypto-jni-exports.txt"):
            with self.subTest(path=path):
                self.assertTrue((REPOSITORY / path).is_file())
                result = classify([path])
                for flag in ("crypto", "desktop", "android", "apple"):
                    self.assertTrue(result[flag], flag)

    def test_full_manual_matrix_covers_all_hosts_and_wear(self):
        result = classify([], full=True)
        self.assertTrue(all(result[flag] for flag in FLAGS))
        pairs = {(row["platform"], row["arch"]) for row in result["desktop_matrix"]["include"]}
        self.assertEqual(pairs, {("linux", "x86_64"), ("linux", "aarch64"), ("macos", "x86_64"), ("macos", "aarch64"), ("windows", "x86_64")})
        self.assertEqual(len(result["android_matrix"]["include"]), 2)

    def test_github_outputs_are_single_line_json(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "output"
            subprocess.run([
                sys.executable, str(Path(__file__).with_name("classify_native_changes.py")),
                "--github-output", str(output), "util/io/rust/crates/keyguard-io-core/Cargo.toml",
            ], check=True, stdout=subprocess.PIPE)
            values = {key: json.loads(value) for key, value in (line.split("=", 1) for line in output.read_text().splitlines())}
            self.assertTrue(values["io"])
            self.assertEqual(values["android_matrix"]["include"], [{"api": 26}, {"api": 30}])


class NativeGitComparisonTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.git("init", "--quiet")
        self.git("config", "user.name", "Native CI Test")
        self.git("config", "user.email", "native-ci@example.invalid")
        self.git("config", "commit.gpgsign", "false")
        source = self.root / "util/io/rust/Cargo.toml"
        source.parent.mkdir(parents=True)
        source.write_text("native fixture\n")
        self.git("add", ".")
        self.git("commit", "--quiet", "-m", "fixture")
        self.base = self.git("rev-parse", "HEAD").strip()

    def git(self, *arguments):
        return subprocess.check_output(["git", *arguments], cwd=self.root, text=True)

    def test_rename_out_of_native_tree_preserves_removed_path(self):
        self.git("mv", "util/io/rust/Cargo.toml", "notes.txt")
        self.git("commit", "--quiet", "-m", "move")
        paths = changed_paths(self.base, cwd=self.root)
        self.assertEqual(set(paths), {"util/io/rust/Cargo.toml", "notes.txt"})
        self.assertTrue(classify(paths)["io"])

    def test_missing_history_is_distinct_from_no_changes(self):
        self.assertEqual(changed_paths(self.base, cwd=self.root), [])
        self.assertIsNone(changed_paths("0" * 40, cwd=self.root))
        self.assertIsNone(changed_paths("f" * 40, cwd=self.root))


if __name__ == "__main__":
    unittest.main()
