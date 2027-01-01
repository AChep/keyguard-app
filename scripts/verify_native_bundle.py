#!/usr/bin/env python3
"""Verify final native bundles using one platform-aware packaging contract."""

from __future__ import annotations

import argparse
import json
import os
import plistlib
import subprocess
import sys
import tempfile
import zipfile
import uuid
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path
from typing import Sequence

if __package__:
    from . import check_bouncycastle_policy as dependencies
    from . import native_bundle_android as android
    from . import native_bundle_binary as binary
    from .run_native_package_smoke import find_windows_launcher, run_smoke
else:
    import check_bouncycastle_policy as dependencies
    import native_bundle_android as android
    import native_bundle_binary as binary
    from run_native_package_smoke import find_windows_launcher, run_smoke

REPOSITORY = Path(__file__).resolve().parent.parent
InspectionError = binary.InspectionError
LIBRARY_SUFFIX = {"linux": ".so", "macos": ".dylib", "windows": ".dll"}


@dataclass(frozen=True)
class NativeModule:
    name: str
    jni_class: str | None
    jni_methods: tuple[str, ...]
    c_methods: tuple[str, ...]

    @property
    def jni_prefix(self) -> str:
        return f"Java_{self.jni_class}_"

    def exports(self, interface: str) -> frozenset[str]:
        if self.name == "crypto":
            suffix = "jni" if interface == "jni" else "apple"
            return binary.load_policy(REPOSITORY / f".github/native-crypto-{suffix}-exports.txt").exact
        prefix = self.jni_prefix if interface == "jni" else f"keyguard_{self.name}_"
        methods = self.jni_methods if interface == "jni" else self.c_methods
        return frozenset(prefix + method for method in methods)


# These are reviewed ABI contracts, not symbols inferred from the artifact being
# checked. ZIP is native on Apple only; instance and agent IPC are desktop/macOS only;
# WebRTC is everywhere except Wear OS.
MODULES = {
    "windows_passkeys": NativeModule("windows_passkeys", "com_artemchep_keyguard_util_windowspasskeys_NativeWindowsPasskeys",
                                      ("abiVersion", "create", "execute", "cancel", "close"), ()),
    "crypto": NativeModule("crypto", "com_artemchep_keyguard_nativecrypto_NativeCryptoJni", (), ()),
    "io": NativeModule("io", "com_artemchep_keyguard_util_io_NativeIoJni", (
        "abiVersion", "directoryOpen", "directoryClose", "txnBegin", "txnBeginAtDirectory",
        "txnWrite", "txnCommit", "txnAbort", "scratchOpen", "scratchWrite", "scratchSeal",
        "scratchLength", "scratchReadAt", "scratchClose", "sweepOrphans",
    ), (
        "abi_version", "directory_open", "directory_close", "txn_begin", "txn_begin_at_directory",
        "txn_write", "txn_commit", "txn_abort", "scratch_open", "scratch_write", "scratch_seal",
        "scratch_length", "scratch_read_at", "scratch_close", "sweep_orphans",
    )),
    "age": NativeModule("age", "com_artemchep_keyguard_util_age_NativeAgeJni",
                        ("abiVersion", "create", "execute", "close"),
                        ("abi_version", "create", "execute", "close")),
    "zxcvbn": NativeModule("zxcvbn", "com_artemchep_keyguard_util_zxcvbn_NativeZxcvbnJni",
                          ("abiVersion", "estimate"), ("abi_version", "estimate")),
    "launch_at_login": NativeModule("launch_at_login", "com_artemchep_keyguard_util_launchatlogin_NativeLaunchAtLoginJni",
                                   ("abiVersion", "execute", "lastError"),
                                   ("abi_version", "execute", "last_error")),
    "network_cost": NativeModule("network_cost", "com_artemchep_keyguard_util_networkcost_NativeNetworkCostJni",
                                ("abiVersion", "open", "waitChange", "close"), ()),
    "instance": NativeModule("instance", "com_artemchep_keyguard_util_instance_NativeInstanceJni",
                            ("abiVersion", "acquireOrActivate", "acquire", "acquireOwnership", "waitEvent", "stop", "close", "lastError"),
                            ("abi_version", "acquire_or_activate", "acquire", "acquire_ownership", "wait_event", "stop", "close", "last_error",
                             "clear_error")),
    "fido2": NativeModule("fido2", "com_artemchep_keyguard_util_fido2_NativeFido2Jni",
                         ("abiVersion", "create", "execute", "cancel", "close"),
                         ("abi_version", "create", "execute", "cancel", "close")),
    "yubikey": NativeModule("yubikey", "com_artemchep_keyguard_util_yubikey_NativeYubiKeyJni",
                           ("abiVersion", "create", "execute", "cancel", "close"),
                           ("abi_version", "create", "execute", "cancel", "close")),
    "zip": NativeModule("zip", None, (), (
        "abi_version", "writer_open", "writer_begin_entry", "writer_write", "writer_end_entry",
        "writer_finish", "writer_abort", "reader_open", "reader_next_entry", "reader_read", "reader_close",
        "memory_open", "memory_read", "memory_close",
    )),
    "agent_ipc": NativeModule("agent_ipc", "com_artemchep_keyguard_util_agentipc_NativeAgentIpcJni", (
        "abiVersion", "lastError", "listen", "endpoint", "accept", "closeListener", "peerPid",
        "read", "write", "awaitInput", "close",
    ), (
        "abi_version", "last_error", "clear_error", "listen", "endpoint", "accept", "close_listener",
        "peer_pid", "read", "write", "await_input", "close",
    )),
    "webrtc": NativeModule("webrtc", "com_artemchep_keyguard_util_webrtc_NativeWebrtcJni", (
        "abiVersion", "runtimeNew", "runtimeShutdown", "peerNew", "peerCreateOffer", "peerCreateAnswer",
        "peerSetRemote", "peerAddIceCandidate", "peerCreateChannel", "channelSend", "channelBufferedAmount",
        "peerNextEvent", "peerClose",
    ), (
        "abi_version", "runtime_new", "runtime_shutdown", "peer_new", "peer_create_offer", "peer_create_answer",
        "peer_set_remote", "peer_add_ice_candidate", "peer_create_channel", "channel_send", "channel_buffered_amount",
        "peer_next_event", "peer_close",
    )),
}
DESKTOP_MODULES = ("crypto", "io", "age", "zxcvbn", "webrtc", "instance", "launch_at_login", "network_cost", "yubikey", "fido2", "agent_ipc")
# The passkey provider exists only on Windows; other desktop packages do not bundle it.
WINDOWS_DESKTOP_MODULES = DESKTOP_MODULES + ("windows_passkeys",)
# The executables that desktop packages bundle next to the libraries, without
# the `.exe` of Windows.
DESKTOP_HELPERS = ("keyguard-ssh-agent", "keyguard-gpg-agent", "keyguard-cli-agent", "keyguard", "keyguard-browser-host")
ANDROID_MODULES = ("crypto", "io", "age", "zxcvbn", "webrtc")
# Wear does not ship WebRTC, so Wear packages must not bundle WebRTC.
WEAR_MODULES = ("crypto", "io", "age", "zxcvbn")
WEAR_FORBIDDEN_MODULES = ("webrtc",)
APPLE_APP_MODULES = ("crypto", "io", "age", "zxcvbn", "zip", "webrtc")
BRIDGE_EXPORTS = frozenset((
    "autoTypeCaptureTarget", "autoTypePermission", "autoTypeLogin",
    "getSystemAccentColor", "biometricsIsSupported", "biometricsVerify",
    "biometricsPrepareEnrollment", "biometricsDeleteCredential", "biometricsTransformSecret",
    "keychainAddPassword",
    "keychainGetPassword", "keychainDeletePassword", "keychainContainsPassword",
    "postNotification", "registerNativeGlobalHotKey", "unregisterNativeGlobalHotKey", "freePointer",
))
PLATFORM_BRIDGE_EXPORTS = {
    "linux": {"disableLinuxProcessDumps"},
    "windows": {
        "excludeWindowsHeapFromErrorReports",
        "windowsErrorReportsExcludeHeap",
        "Java_com_artemchep_desktop_WindowsPackageIdentityJni_familyName",
    },
}


def require_architecture(path: Path, data: bytes, target_platform: str, arch: str) -> None:
    if target_platform == "linux":
        if len(data) < 20 or data[:6] != b"\x7fELF\x02\x01":
            raise InspectionError(f"{path}: expected a little-endian ELF64 image")
        expected = {"x86_64": 62, "aarch64": 183}[arch]
        actual = binary.unpack("<H", data, 18, str(path))[0]
        if binary.unpack("<H", data, 16, str(path))[0] not in {2, 3}:
            raise InspectionError(f"{path}: expected an ELF executable/shared library")
    elif target_platform == "macos":
        if len(data) < 8 or data[:4] != b"\xcf\xfa\xed\xfe":
            raise InspectionError(f"{path}: expected a thin little-endian Mach-O 64 image")
        expected = {"x86_64": 0x01000007, "aarch64": 0x0100000C}[arch]
        actual = binary.unpack("<I", data, 4, str(path))[0]
    else:
        if len(data) < 64 or data[:2] != b"MZ":
            raise InspectionError(f"{path}: expected a PE image")
        offset = binary.unpack("<I", data, 0x3C, str(path))[0]
        if data[offset:offset + 4] != b"PE\0\0":
            raise InspectionError(f"{path}: missing PE signature")
        expected = {"x86_64": 0x8664, "aarch64": 0xAA64}[arch]
        actual = binary.unpack("<H", data, offset + 4, str(path))[0]
    if actual != expected:
        raise InspectionError(f"{path}: wrong architecture for {arch}: {actual:#x}, expected {expected:#x}")


def require_exports(label: str, symbols: set[str], required: frozenset[str], prefix: str | None) -> None:
    missing = sorted(required - symbols)
    unexpected = sorted(symbol for symbol in symbols if prefix and symbol.startswith(prefix) and symbol not in required)
    if missing:
        raise InspectionError(f"{label}: missing exports: {', '.join(missing)}")
    if unexpected:
        raise InspectionError(f"{label}: unreviewed API exports: {', '.join(unexpected)}")


def read_exports(path: Path, suffix: str, macos: bool = False) -> set[str]:
    if suffix == ".dll":
        return binary.read_pe_exports(path, path.read_bytes())
    reader, output = binary.read_symbol_output(path, suffix)
    symbols = binary.parse_symbols(output, reader)
    # Mach-O C symbols carry an underscore, including the older desktop bridge.
    if macos:
        symbols = {symbol[1:] if symbol.startswith("_") and symbol[1:] in BRIDGE_EXPORTS else symbol for symbol in symbols}
    return symbols


def library_filename(module: str, target_platform: str) -> str:
    prefix = "" if target_platform == "windows" else "lib"
    return f"{prefix}keyguard_{module}_jni{LIBRARY_SUFFIX[target_platform]}"


def find_resources(root: Path, target_platform: str) -> Path:
    name = library_filename("crypto", target_platform)
    candidates = sorted({path.parent.resolve() for path in root.rglob(name) if path.is_file()})
    if len(candidates) != 1:
        raise InspectionError(f"{root}: expected one bundled native resource directory; found {len(candidates)}")
    return candidates[0]


def inspect_desktop(root: Path, target_platform: str, arch: str, msix_flavor: str | None = None) -> None:
    if not root.is_dir():
        raise InspectionError(f"{root}: expected an extracted/installed package directory")
    if target_platform == "windows":
        inspect_windows_runtime(root, arch)
        if msix_flavor or (root / "AppxManifest.xml").is_file():
            inspect_msix_passkey_provider(root)
            inspect_msix_browser_host_alias(root)
            inspect_msix_cli_alias(root, msix_flavor)
            inspect_msix_startup(root)
    resources = find_resources(root, target_platform)
    suffix = LIBRARY_SUFFIX[target_platform]
    modules = WINDOWS_DESKTOP_MODULES if target_platform == "windows" else DESKTOP_MODULES
    libraries = [(library_filename(name, target_platform), MODULES[name].exports("jni"), MODULES[name].jni_prefix) for name in modules]
    bridge_exports = BRIDGE_EXPORTS | PLATFORM_BRIDGE_EXPORTS.get(target_platform, set())
    libraries.append(("keyguard-lib.dll" if target_platform == "windows" else "keyguard-lib", bridge_exports, None))
    for name, exports, prefix in libraries:
        path = resources / name
        if not path.is_file():
            raise InspectionError(f"{root}: missing bundled library {name}")
        data = path.read_bytes()
        require_architecture(path, data, target_platform, arch)
        require_exports(str(path), read_exports(path, suffix, target_platform == "macos"), exports, prefix)
        # Preserve the existing format-specific crypto hardening policy. The
        # other libraries previously had no package hardening gate.
        hardening = binary.inspect_hardening(path) if name == library_filename("crypto", target_platform) else "exports and architecture"
        print(f"OK {path} ({hardening})")
    for name in DESKTOP_HELPERS:
        path = resources / (name + (".exe" if target_platform == "windows" else ""))
        if not path.is_file():
            raise InspectionError(f"{root}: missing bundled helper {path.name}")
        require_architecture(path, path.read_bytes(), target_platform, arch)
        if target_platform != "windows" and not os.access(path, os.X_OK):
            raise InspectionError(f"{path}: bundled helper is not executable")
        print(f"OK {path} (helper architecture and executable permissions)")


# The Safari web extension's app extension, which macOS packages embed.
SAFARI_APPEX = "Contents/PlugIns/KeyguardSafari.appex"
SAFARI_EXTENSION_POINT = "com.apple.Safari.web-extension"
MACOS_ARCH = {"aarch64": "arm64", "x86_64": "x86_64"}


def inspect_safari_extension(root: Path, arch: str, required: bool) -> None:
    """The appex must be signed on its own, sandboxed, `<app>.safari`, and carry the web extension.

    The app is signed again around it, so its signature is checked too.
    """
    # Keyguard.app/Contents/app/resources, as inspect_desktop finds it: the root may be the app itself.
    app = find_resources(root, "macos").parents[2]
    appex = app / SAFARI_APPEX
    if not appex.is_dir():
        if required:
            raise InspectionError(f"{app}: missing the Safari extension {SAFARI_APPEX}")
        print(f"SKIP {appex} (no Safari extension)")
        return
    try:
        app_info = plistlib.loads((app / "Contents/Info.plist").read_bytes())
        info = plistlib.loads((appex / "Contents/Info.plist").read_bytes())
        expected_id = app_info["CFBundleIdentifier"] + ".safari"
        if info.get("CFBundleIdentifier") != expected_id:
            raise ValueError(f"bundle ID {info.get('CFBundleIdentifier')!r}, expected {expected_id!r}")
        if info.get("NSExtension", {}).get("NSExtensionPointIdentifier") != SAFARI_EXTENSION_POINT:
            raise ValueError(f"not a {SAFARI_EXTENSION_POINT} extension")
        manifest = json.loads((appex / "Contents/Resources/manifest.json").read_text(encoding="utf-8"))
        if manifest.get("manifest_version") != 3:
            raise ValueError("manifest.json is not Manifest V3")
        # The Safari build of WXT, not the Chromium one: a background page, and Safari's settings.
        if "safari" not in manifest.get("browser_specific_settings", {}) or "scripts" not in manifest.get("background", {}):
            raise ValueError("manifest.json is not the Safari build")
        executable = appex / "Contents/MacOS" / info["CFBundleExecutable"]
        subprocess.run(["lipo", str(executable), "-verify_arch", MACOS_ARCH[arch]],
                       check=True, capture_output=True, timeout=60)
        for bundle in (appex, app):
            subprocess.run(["codesign", "--verify", "--strict", "--verbose=2", str(bundle)],
                           check=True, capture_output=True, timeout=120)
        signed = subprocess.run(["codesign", "-d", "--entitlements", "-", "--xml", str(appex)],
                                check=True, capture_output=True, timeout=60)
        entitlements = plistlib.loads(signed.stdout) if signed.stdout.strip() else {}
        if entitlements.get("com.apple.security.app-sandbox") is not True:
            raise ValueError("the signature has no app sandbox entitlement")
    except subprocess.CalledProcessError as error:
        output = (error.stderr or error.stdout or b"").decode("utf-8", "replace").strip()
        raise InspectionError(f"{appex}: {' '.join(map(str, error.cmd))} failed: {output}") from error
    except (OSError, ValueError, KeyError, TypeError, AttributeError, plistlib.InvalidFileException) as error:
        raise InspectionError(f"{appex}: invalid Safari extension: {error}") from error
    print(f"OK {appex} (bundle ID, manifest, architecture, signatures and sandbox)")


def inspect_msix_startup(root: Path) -> None:
    """The packaged task must remain opt-in and deliver the automatic launch intent."""
    try:
        manifest = ET.parse(root / "AppxManifest.xml")
        uap5 = "http://schemas.microsoft.com/appx/manifest/uap/windows10/5"
        uap10 = "http://schemas.microsoft.com/appx/manifest/uap/windows10/10"
        extensions = manifest.findall(f".//{{{uap5}}}Extension[@Category='windows.startupTask']")
        if len(extensions) != 1:
            raise ValueError("expected one startup task extension")
        extension = extensions[0]
        if extension.get("Executable") != "Keyguard.exe" or extension.get("EntryPoint") != "Windows.FullTrustApplication":
            raise ValueError("startup task must target the full-trust Keyguard launcher")
        if extension.get(f"{{{uap10}}}Parameters") != "--launch-at-login":
            raise ValueError("startup task must deliver --launch-at-login")
        tasks = extension.findall(f"{{{uap5}}}StartupTask")
        if len(tasks) != 1 or tasks[0].get("TaskId") != "KeyguardStartup" or tasks[0].get("Enabled") != "false":
            raise ValueError("KeyguardStartup must be declared once and disabled by default")
    except (OSError, ValueError, ET.ParseError) as error:
        raise InspectionError(f"{root}: invalid MSIX startup task: {error}") from error
    print(f"OK {root} (opt-in startup task and launch intent)")


def inspect_portable_zip(directory: Path, arch: str) -> None:
    suffix = "x64" if arch == "x86_64" else "arm64"
    packages = list(directory.glob("*.zip"))
    if len(packages) != 1 or not packages[0].match(f"Keyguard-*-windows-{suffix}-portable.zip"):
        raise InspectionError(f"{directory}: expected one {suffix} portable ZIP")
    with tempfile.TemporaryDirectory(prefix="Keyguard portable ") as temp:
        root = Path(temp) / "Keyguard"
        with zipfile.ZipFile(packages[0]) as package:
            package.extractall(temp)
        config = root / "app/Keyguard.cfg"
        options = config.read_text(encoding="utf-8").splitlines()
        if options.count("java-options=-Dkeyguard.distribution=portable") != 1 or (root / "data").exists():
            raise InspectionError(f"{config}: expected a portable launcher with no bundled profile")
        inspect_desktop(root, "windows", arch)
        inspect_dependency_policy([root])
        run_smoke(root, "windows")
        if not (root / "data").is_dir():
            raise InspectionError("The portable launcher did not initialize its own profile")


def inspect_windows_runtime(root: Path, arch: str) -> None:
    try:
        launcher = find_windows_launcher(root)
    except RuntimeError as error:
        raise InspectionError(str(error)) from error
    for path in (launcher, launcher.parent / "runtime/bin/server/jvm.dll"):
        if not path.is_file():
            raise InspectionError(f"{root}: missing bundled runtime binary {path}")
        require_architecture(path, path.read_bytes(), "windows", arch)
        print(f"OK {path} (launcher/runtime architecture)")


def inspect_msix_passkey_provider(root: Path) -> None:
    """COM activation and the native bridge must agree on the packaged CLSID."""
    try:
        manifest = ET.parse(root / "AppxManifest.xml")
        namespace = "http://schemas.microsoft.com/appx/manifest/com/windows10"
        servers = manifest.findall(f".//{{{namespace}}}ExeServer")
        servers = [server for server in servers if server.get("Arguments") == "--windows-passkey-provider"]
        if len(servers) != 1 or servers[0].get("Executable") != "Keyguard.exe":
            raise ValueError("expected one Keyguard passkey COM server")
        classes = servers[0].findall(f"{{{namespace}}}Class")
        if len(classes) != 1:
            raise ValueError("expected one passkey COM class")
        clsid = uuid.UUID(classes[0].attrib["Id"])
        config = json.loads((root / "keyguard-passkeys.json").read_text(encoding="utf-8"))
        if uuid.UUID(config["clsid"]) != clsid:
            raise ValueError("passkey CLSID does not match the manifest")
    except (OSError, ValueError, KeyError, TypeError, ET.ParseError) as error:
        raise InspectionError(f"{root}: invalid MSIX passkey provider: {error}") from error
    print(f"OK {root} (passkey COM activation and identity)")


def inspect_msix_browser_host_alias(root: Path) -> None:
    """Browsers start the packaged browser connector only through its execution alias."""
    try:
        manifest = ET.parse(root / "AppxManifest.xml")
        uap3 = "http://schemas.microsoft.com/appx/manifest/uap/windows10/3"
        desktop = "http://schemas.microsoft.com/appx/manifest/desktop/windows10"
        aliases = [
            (extension.get("Executable", ""), alias.get("Alias"))
            for extension in manifest.findall(f".//{{{uap3}}}Extension")
            if extension.get("Category") == "windows.appExecutionAlias"
            for alias in extension.findall(f".//{{{desktop}}}ExecutionAlias")
        ]
        name = "keyguard-browser-host.exe"
        executables = [executable for executable, alias in aliases if alias == name]
        if len(executables) != 1:
            raise ValueError(f"expected one {name} alias")
        executable = root.joinpath(*executables[0].split("\\"))
        if executable.name != name or not executable.is_file():
            raise ValueError(f"the alias does not start a bundled {name}: {executables[0]}")
    except (OSError, ValueError, ET.ParseError) as error:
        raise InspectionError(f"{root}: invalid MSIX browser connector alias: {error}") from error
    print(f"OK {root} (browser connector execution alias)")


def inspect_msix_cli_alias(root: Path, flavor: str | None = None) -> None:
    """Only sideload packages can register the hidden CLI until the Store grants HeadlessAppBypass."""
    try:
        manifest = ET.parse(root / "AppxManifest.xml")
        ns = {
            "appx": "http://schemas.microsoft.com/appx/manifest/foundation/windows10",
            "uap": "http://schemas.microsoft.com/appx/manifest/uap/windows10",
            "uap5": "http://schemas.microsoft.com/appx/manifest/uap/windows10/5",
        }
        desktop4 = "http://schemas.microsoft.com/appx/manifest/desktop/windows10/4"
        subsystem = f"{{{desktop4}}}Subsystem"
        executable = r"app\resources\keyguard.exe"
        apps = manifest.findall("appx:Applications/appx:Application", ns)
        options = (root / "app/Keyguard.cfg").read_text(encoding="utf-8").splitlines()
        is_store = "java-options=-Dkeyguard.distribution=msix-store" in options
        if flavor and is_store != (flavor == "store"):
            raise ValueError(f"launcher distribution does not match the {flavor} package")
        if is_store:
            hidden = manifest.find(".//uap:VisualElements[@AppListEntry='none']", ns)
            if hidden is not None or any(app.get("Id") == "KeyguardCli" for app in apps):
                raise ValueError("Store package must not declare a hidden application or KeyguardCli")
            if any(element.get("Alias", "").lower() == "keyguard.exe" for element in manifest.iter()):
                raise ValueError("Store package must not register the CLI alias")
            print(f"OK {root} (Store package without a hidden CLI application)")
            return
        aliases = [
            (app, extension, alias)
            for app in apps
            for extension in app.findall("appx:Extensions/uap5:Extension[@Category='windows.appExecutionAlias']", ns)
            for alias in extension.findall("uap5:AppExecutionAlias", ns)
            for _ in alias.findall("uap5:ExecutionAlias[@Alias='keyguard.exe']", ns)
        ]
        if len(aliases) != 1:
            raise ValueError("expected one keyguard.exe alias")
        app, extension, alias = aliases[0]
        if (app.get("Executable") != executable or app.get("EntryPoint") != "Windows.FullTrustApplication"
                or extension.get("Executable", executable) != executable
                or extension.get("EntryPoint", "Windows.FullTrustApplication") != "Windows.FullTrustApplication"
                or not (root / "app/resources/keyguard.exe").is_file()):
            raise ValueError("the alias must start the bundled CLI")
        if app.find("uap:VisualElements[@AppListEntry='none']", ns) is None:
            raise ValueError("the CLI application must be hidden")
        if (app.get(subsystem) != "console" or alias.get(subsystem) != "console"
                or app.get(f"{{{desktop4}}}SupportsMultipleInstances") != "true"):
            raise ValueError("the CLI application and alias must support concurrent console invocations")
    except (OSError, ValueError, ET.ParseError) as error:
        raise InspectionError(f"{root}: invalid MSIX CLI alias: {error}") from error
    print(f"OK {root} (CLI execution alias)")


def inspect_android(paths: Sequence[Path], expected_abis: Sequence[str], split_package: bool = False,
                    wear: bool = False) -> None:
    if split_package and any(path.suffix.lower() != ".apk" for path in paths):
        raise InspectionError("--split-package requires APK inputs from one package")
    groups = [paths] if split_package else [[path] for path in paths]
    modules, forbidden = (WEAR_MODULES, WEAR_FORBIDDEN_MODULES) if wear else (ANDROID_MODULES, ())
    for group in groups:
        for name in forbidden:
            if android.collect_libraries(group, f"libkeyguard_{name}_jni.so"):
                raise InspectionError(f"{', '.join(map(str, group))}: Wear package bundles {name}")
        for name in modules:
            module = MODULES[name]
            libraries = android.collect_libraries(group, f"libkeyguard_{name}_jni.so")
            found = {library.abi for library in libraries}
            expected = set(expected_abis)
            if found != expected:
                raise InspectionError(f"{', '.join(map(str, group))}: {name} ABI coverage differs: missing={sorted(expected-found)}, unexpected={sorted(found-expected)}")
            # Native files for the same ABI may not be spread over two splits.
            if split_package and len(libraries) != len(found):
                raise InspectionError(f"{name}: duplicate native ABI in split package")
            for library in libraries:
                segments, bind_now = android.inspect_elf(library, 16 * 1024)
                count = android.inspect_exports(library, module.exports("jni"), module.jni_prefix)
                print(f"OK {library.label} ({segments} segments, {count} exports, 16 KiB aligned, {'BIND_NOW' if bind_now else 'lazy binding'})")


def archive_members(path: Path, data: bytes) -> list[bytes]:
    if not data.startswith(b"!<arch>\n"):
        raise InspectionError(f"{path}: expected an ar static archive")
    members = []
    offset = 8
    while offset < len(data):
        header = data[offset:offset + 60]
        if len(header) != 60 or header[58:] != b"`\n":
            raise InspectionError(f"{path}: malformed archive header")
        try:
            size = int(header[48:58])
        except ValueError as error:
            raise InspectionError(f"{path}: invalid archive member size") from error
        offset += 60
        if size < 0 or offset + size > len(data):
            raise InspectionError(f"{path}: truncated archive member")
        member = data[offset:offset + size]
        name = header[:16].rstrip()
        if name.startswith(b"#1/"):
            try:
                name_size = int(name[3:])
            except ValueError as error:
                raise InspectionError(f"{path}: invalid extended member name") from error
            if name_size > len(member):
                raise InspectionError(f"{path}: truncated extended member name")
            name, member = member[:name_size].rstrip(b"\0"), member[name_size:]
        if name not in {b"/", b"//", b"/SYM64/"} and not name.startswith(b"__.SYMDEF"):
            members.append(member)
        offset += size + size % 2
    if not members:
        raise InspectionError(f"{path}: empty static archive")
    return members


def inspect_apple(paths: Sequence[Path], arch: str, require_crypto_exports: bool) -> None:
    for path in paths:
        data = path.read_bytes()
        if path.suffix == ".a":
            module = next((module for name, module in MODULES.items() if path.name.startswith(f"libkeyguard_{name}_")), None)
            if module is None:
                raise InspectionError(f"{path}: unrecognized Keyguard static library")
            for member in archive_members(path, data):
                require_architecture(path, member, "macos", arch)
            require_exports(str(path), read_exports(path, ".a", True), module.exports("c"), f"keyguard_{module.name}_")
        else:
            require_architecture(path, data, "macos", arch)
            binary.inspect_macho_hardening(path, data, frozenset({binary.MH_EXECUTE}))
            symbols = read_exports(path, ".dylib", True)
            if require_crypto_exports:
                require_exports(str(path), symbols, MODULES["crypto"].exports("c"), "keyguard_crypto_")
            else:
                required = frozenset(f"keyguard_{name}_abi_version" for name in APPLE_APP_MODULES)
                require_exports(str(path), symbols, required, None)
        print(f"OK {path} (Apple arm64 final-link/static-archive contract)")


def inspect_dependency_policy(paths: Sequence[Path]) -> None:
    for path in paths:
        violations = dependencies.scan_artifact(path)
        if violations:
            raise InspectionError("Forbidden packaged dependencies:\n" + "\n".join(violations))
        print(f"OK {path} (packaged dependency policy)")


def parse_arguments(argv: Sequence[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_subparsers(dest="mode", required=True)
    portable = modes.add_parser("portable", help="extract and verify a Windows portable ZIP")
    portable.add_argument("root", type=Path)
    portable.add_argument("--arch", choices=("x86_64", "aarch64"), required=True)
    desktop = modes.add_parser("desktop", help="inspect and execute a final Desktop package")
    desktop.add_argument("root", type=Path)
    desktop.add_argument("--platform", choices=tuple(LIBRARY_SUFFIX), required=True)
    desktop.add_argument("--arch", choices=("x86_64", "aarch64"), required=True)
    desktop.add_argument("--msix-flavor", choices=("store", "sideload"),
                         help="require an MSIX manifest and check the launcher's distribution")
    launch = desktop.add_mutually_exclusive_group()
    launch.add_argument("--launcher", type=Path)
    launch.add_argument("--flatpak-app-id")
    desktop.add_argument("--require-safari-extension", action="store_true",
                         help="require the Safari app extension in a macOS package")
    for mode, description in (("android", "phone"), ("wear", "Wear OS")):
        mobile = modes.add_parser(mode, help=f"inspect each final {description} package independently")
        mobile.add_argument("artifacts", type=Path, nargs="+")
        mobile.add_argument("--expected-abi", choices=android.DEFAULT_ABIS, action="append")
        mobile.add_argument("--split-package", action="store_true", help="treat APK inputs as splits of one package")
    apple = modes.add_parser("apple", help="inspect linked Apple app tests or native static archives")
    apple.add_argument("artifacts", type=Path, nargs="+")
    apple.add_argument("--arch", choices=("aarch64",), required=True)
    apple.add_argument("--require-crypto-exports", action="store_true", help="require the complete crypto C ABI in a crypto test executable")
    return parser.parse_args(argv)


def main(argv: Sequence[str] | None = None) -> int:
    args = parse_arguments(sys.argv[1:] if argv is None else argv)
    try:
        if args.mode == "portable":
            inspect_portable_zip(args.root, args.arch)
        elif args.mode == "desktop":
            inspect_desktop(args.root, args.platform, args.arch, args.msix_flavor)
            if args.platform == "macos":
                inspect_safari_extension(args.root, args.arch, args.require_safari_extension)
            inspect_dependency_policy([args.root])
            run_smoke(args.root, args.platform, args.launcher, args.flatpak_app_id)
        elif args.mode in {"android", "wear"}:
            inspect_android(args.artifacts, args.expected_abi or android.DEFAULT_ABIS, args.split_package,
                            wear=args.mode == "wear")
            inspect_dependency_policy(args.artifacts)
        else:
            inspect_apple(args.artifacts, args.arch, args.require_crypto_exports)
    except (InspectionError, android.InspectionError, dependencies.PolicyError, OSError, RuntimeError, ValueError, subprocess.TimeoutExpired) as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
