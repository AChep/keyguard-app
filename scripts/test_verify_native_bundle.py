"""Synthetic package fixtures exercise omissions without building native code."""

from __future__ import annotations

import json
import os
import plistlib
import struct
import subprocess
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

from scripts import verify_native_bundle as verify
from scripts import native_bundle_android as android

# The parts of WXT's Safari manifest that the verifier checks.
SAFARI_MANIFEST = {
    "manifest_version": 3,
    "background": {"scripts": ["background.js"], "persistent": False},
    "browser_specific_settings": {"safari": {"strict_min_version": "18.4"}},
}


class MsixPasskeyProviderTest(unittest.TestCase):
    def test_requires_matching_com_activation_and_native_identity(self):
        clsid = "3182b386-7a7e-4f75-80af-a60876594f5d"
        template = (verify.REPOSITORY / "desktopApp/msix/AppxManifest.xml").read_text(encoding="utf-8")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "AppxManifest.xml").write_text(template.replace("@PASSKEY_CLSID@", clsid), encoding="utf-8")
            config = root / "keyguard-passkeys.json"
            with self.assertRaises(verify.InspectionError):
                verify.inspect_msix_passkey_provider(root)
            config.write_text('{"clsid":"' + clsid + '"}', encoding="utf-8")
            verify.inspect_msix_passkey_provider(root)
            config.write_text('{"clsid":"00000000-0000-0000-0000-000000000000"}', encoding="utf-8")
            with self.assertRaises(verify.InspectionError):
                verify.inspect_msix_passkey_provider(root)
            (root / "AppxManifest.xml").write_text(template, encoding="utf-8")
            with self.assertRaises(verify.InspectionError):
                verify.inspect_msix_passkey_provider(root)


class MsixBrowserHostAliasTest(unittest.TestCase):
    def test_requires_an_alias_of_the_bundled_connector(self):
        template = (verify.REPOSITORY / "desktopApp/msix/AppxManifest.xml").read_text(encoding="utf-8")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "AppxManifest.xml").write_text(template, encoding="utf-8")
            with self.assertRaisesRegex(verify.InspectionError, "does not start a bundled"):
                verify.inspect_msix_browser_host_alias(root)
            host = root / "app/resources/keyguard-browser-host.exe"
            host.parent.mkdir(parents=True)
            host.touch()
            verify.inspect_msix_browser_host_alias(root)
            (root / "AppxManifest.xml").write_text(
                template.replace('Alias="keyguard-browser-host.exe"', 'Alias="keyguard.exe"'), encoding="utf-8")
            with self.assertRaisesRegex(verify.InspectionError, "expected one"):
                verify.inspect_msix_browser_host_alias(root)


class MsixCliAliasTest(unittest.TestCase):
    def test_requires_a_hidden_full_trust_console_alias_of_the_bundled_cli(self):
        template = (verify.REPOSITORY / "desktopApp/msix/AppxManifest.xml").read_text(encoding="utf-8")
        changes = (
            ('Alias="keyguard.exe"', 'Alias="other.exe"'),
            (r'Executable="app\resources\keyguard.exe"', 'Executable="Keyguard.exe"'),
            ('AppListEntry="none"', 'AppListEntry="default"'),
            ('desktop4:Subsystem="console"', 'desktop4:Subsystem="windows"'),
            ('desktop4:SupportsMultipleInstances="true"', 'desktop4:SupportsMultipleInstances="false"'),
        )
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            manifest = root / "AppxManifest.xml"
            manifest.write_text(template, encoding="utf-8")
            with self.assertRaisesRegex(verify.InspectionError, "must start the bundled CLI"):
                verify.inspect_msix_cli_alias(root)
            cli = root / "app/resources/keyguard.exe"
            cli.parent.mkdir(parents=True)
            cli.touch()
            verify.inspect_msix_cli_alias(root)
            for before, after in changes:
                with self.subTest(change=after):
                    manifest.write_text(template.replace(before, after), encoding="utf-8")
                    with self.assertRaisesRegex(verify.InspectionError, "invalid MSIX CLI alias"):
                        verify.inspect_msix_cli_alias(root)


class StartupMetadataTest(unittest.TestCase):
    def test_msix_requires_opt_in_and_login_intent(self):
        template = (verify.REPOSITORY / "desktopApp/msix/AppxManifest.xml").read_text(encoding="utf-8")
        changes = (
            ('Enabled="false"', 'Enabled="true"'),
            ('TaskId="KeyguardStartup"', 'TaskId="AnotherTask"'),
            ('uap10:Parameters="--launch-at-login"', 'uap10:Parameters="--background"'),
            ('uap10:Parameters="--launch-at-login"', ''),
            ('Category="windows.startupTask"', 'Category="windows.otherTask"'),
            ('Executable="Keyguard.exe"', 'Executable="helper.exe"'),
            ('<uap5:StartupTask TaskId="KeyguardStartup" Enabled="false" DisplayName="Keyguard" />',
             '<uap5:StartupTask TaskId="KeyguardStartup" Enabled="false" DisplayName="Keyguard" />' * 2),
        )
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            manifest = root / "AppxManifest.xml"
            manifest.write_text(template, encoding="utf-8")
            verify.inspect_msix_startup(root)
            for before, after in changes:
                with self.subTest(change=after):
                    manifest.write_text(template.replace(before, after), encoding="utf-8")
                    with self.assertRaisesRegex(verify.InspectionError, "invalid MSIX startup task"):
                        verify.inspect_msix_startup(root)


def elf(abi: str = "arm64-v8a", exports: frozenset[str] = frozenset(), alignment: int = 16384) -> bytes:
    elf_class, machine = android.ABI_ELF[abi]
    strings = b"\0" + b"".join(symbol.encode() + b"\0" for symbol in sorted(exports))
    string_offset = 448
    symbol_offset = (string_offset + len(strings) + 7) // 8 * 8
    symbol_count = len(exports) + 1
    symbol_size = 24 if elf_class == 2 else 16
    data = bytearray(symbol_offset + symbol_count * symbol_size)
    data[:16] = b"\x7fELF" + bytes((elf_class, 1, 1)) + bytes(9)
    if elf_class == 2:
        struct.pack_into("<HHIQQQIHHHHHH", data, 16, 3, machine, 1, 0, 64, 256, 0, 64, 56, 3, 64, 3, 0)
        struct.pack_into("<IIQQQQQQ", data, 64, 1, 5, 0, 0, 0, len(data), len(data), alignment)
        struct.pack_into("<IIQQQQQQ", data, 120, android.PT_GNU_STACK, 6, 0, 0, 0, 0, 0, 16)
        struct.pack_into("<IIQQQQQQ", data, 176, android.PT_GNU_RELRO, 4, 0, 0, 0, 0, 0, 1)
        struct.pack_into("<IIQQQQIIQQ", data, 320, 0, 3, 0, 0, string_offset, len(strings), 0, 0, 1, 0)
        struct.pack_into("<IIQQQQIIQQ", data, 384, 0, 11, 0, 0, symbol_offset, symbol_count * 24, 1, 0, 8, 24)
    else:
        struct.pack_into("<HHIIIIIHHHHHH", data, 16, 3, machine, 1, 0, 52, 256, 0, 52, 32, 3, 40, 3, 0)
        struct.pack_into("<IIIIIIII", data, 52, 1, 0, 0, 0, len(data), len(data), 5, alignment)
        struct.pack_into("<IIIIIIII", data, 84, android.PT_GNU_STACK, 0, 0, 0, 0, 0, 6, 16)
        struct.pack_into("<IIIIIIII", data, 116, android.PT_GNU_RELRO, 0, 0, 0, 0, 0, 4, 1)
        struct.pack_into("<IIIIIIIIII", data, 296, 0, 3, 0, 0, string_offset, len(strings), 0, 0, 1, 0)
        struct.pack_into("<IIIIIIIIII", data, 336, 0, 11, 0, 0, symbol_offset, symbol_count * 16, 1, 0, 4, 16)
    data[string_offset:string_offset + len(strings)] = strings
    name_offset = 1
    for index, symbol in enumerate(sorted(exports), 1):
        if elf_class == 2:
            struct.pack_into("<IBBHQQ", data, symbol_offset + index * 24, name_offset, 0x12, 0, 1, 1, 1)
        else:
            struct.pack_into("<IIIBBH", data, symbol_offset + index * 16, name_offset, 1, 1, 0x12, 0, 1)
        name_offset += len(symbol.encode()) + 1
    return bytes(data)


def macho(arch: str = "aarch64", file_type: int = 6) -> bytes:
    cpu = {"aarch64": 0x0100000C, "x86_64": 0x01000007}[arch]
    header = struct.pack("<IiiIIIII", 0xFEEDFACF, cpu, 0, file_type, 1, 72, 0x84, 0)
    segment = struct.pack("<II16sQQQQiiII", 0x19, 72, b"__TEXT", 0, 0, 0, 0, 5, 5, 0, 0)
    return header + segment


def archive(member: bytes) -> bytes:
    header = b"member.o/".ljust(16) + b"0".ljust(12) + b"0".ljust(6) + b"0".ljust(6) + b"100644".ljust(8) + str(len(member)).encode().ljust(10) + b"`\n"
    return b"!<arch>\n" + header + member + (b"\n" if len(member) % 2 else b"")


def pe_exports(
    symbols: tuple[str, ...] = ("exportedFunction",),
    machine: int = 0x8664,
) -> bytes:
    """PE32+ DLL with real exports and no COFF symbols (a stripped release)."""
    data = bytearray(1536)
    data[:2] = b"MZ"
    struct.pack_into("<I", data, 0x3C, 64)
    data[64:68] = b"PE\0\0"
    struct.pack_into("<HHIIIHH", data, 68, machine, 1, 0, 0, 0, 240, 0x2000)
    struct.pack_into("<H", data, 88, 0x20B)
    struct.pack_into("<I", data, 88 + 60, 512)
    struct.pack_into("<H", data, 88 + 70, 0x140)
    struct.pack_into("<I", data, 88 + 108, 1)
    struct.pack_into("<II", data, 88 + 112, 0x1000, 512)
    struct.pack_into("<IIII", data, 328 + 8, 1024, 0x1000, 1024, 512)
    struct.pack_into("<IIHHIIIIIII", data, 512, 0, 0, 0, 0, 0, 1, len(symbols), len(symbols), 0x1040, 0x1080, 0x10C0)
    offset = 256
    for index, symbol in enumerate(symbols):
        struct.pack_into("<I", data, 512 + 64 + index * 4, 0x1300 + index)
        struct.pack_into("<I", data, 512 + 128 + index * 4, 0x1000 + offset)
        struct.pack_into("<H", data, 512 + 192 + index * 2, index)
        encoded = symbol.encode() + b"\0"
        data[512 + offset:512 + offset + len(encoded)] = encoded
        offset += len(encoded)
    return bytes(data)


def apk(path: Path, abis: tuple[str, ...] = ("arm64-v8a",),
        omit: str | None = None, compressed: bool = False, aligned: bool = True,
        modules: tuple[str, ...] = verify.ANDROID_MODULES) -> None:
    with zipfile.ZipFile(path, "w") as package:
        for abi in abis:
            for name in modules:
                if name == omit:
                    continue
                info = zipfile.ZipInfo(f"lib/{abi}/libkeyguard_{name}_jni.so")
                info.compress_type = zipfile.ZIP_DEFLATED if compressed else zipfile.ZIP_STORED
                if aligned:
                    offset = package.fp.tell() + 30 + len(info.filename.encode())
                    padding = (-offset) % 16384
                    if padding < 4:
                        padding += 16384
                    info.extra = struct.pack("<HH", 0xCAFE, padding - 4) + bytes(padding - 4)
                package.writestr(info, elf(abi, verify.MODULES[name].exports("jni")))


def desktop_exports(platform: str, modules, bridge: str):
    """A fake `read_exports` for a desktop bundle: the bridge and each JNI module's library."""
    libraries = {verify.library_filename(name, platform): set(verify.MODULES[name].exports("jni")) for name in modules}

    def exports(path, *_args):
        if path.name == bridge:
            return verify.BRIDGE_EXPORTS | verify.PLATFORM_BRIDGE_EXPORTS.get(platform, set())
        return libraries[path.name]

    return exports


class NativeBundleTest(unittest.TestCase):
    def setUp(self) -> None:
        printing = patch("builtins.print")
        printing.start()
        self.addCleanup(printing.stop)

    def test_android_requires_each_module_in_each_package(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            complete, missing = Path(tmp, "complete.apk"), Path(tmp, "missing.apk")
            apk(complete)
            apk(missing, omit="zxcvbn")
            verify.inspect_android([complete], ["arm64-v8a"])
            with self.assertRaisesRegex(verify.InspectionError, "zxcvbn ABI coverage"):
                verify.inspect_android([complete, missing], ["arm64-v8a"])

    def test_device_sync_libraries_ship_everywhere_but_webrtc_on_wear(self) -> None:
        # Noise runs in the crypto library, which every package bundles.
        self.assertNotIn("noise", verify.MODULES)
        for modules in (verify.DESKTOP_MODULES, verify.ANDROID_MODULES, verify.APPLE_APP_MODULES):
            self.assertIn("webrtc", modules)
        self.assertIn("crypto", verify.WEAR_MODULES)
        self.assertNotIn("webrtc", verify.WEAR_MODULES)
        self.assertEqual(("webrtc",), verify.WEAR_FORBIDDEN_MODULES)
        self.assertEqual((13, 13), (len(verify.MODULES["webrtc"].exports("jni")), len(verify.MODULES["webrtc"].exports("c"))))

    def test_wear_requires_crypto_and_rejects_webrtc(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            watch, phone = Path(tmp, "wear.apk"), Path(tmp, "phone.apk")
            apk(watch, modules=verify.WEAR_MODULES)
            apk(phone)
            verify.inspect_android([watch], ["arm64-v8a"], wear=True)
            self.assertEqual(0, verify.main(["wear", str(watch), "--expected-abi", "arm64-v8a"]))
            with self.assertRaisesRegex(verify.InspectionError, "Wear package bundles webrtc"):
                verify.inspect_android([phone], ["arm64-v8a"], wear=True)
            with self.assertRaisesRegex(verify.InspectionError, "webrtc ABI coverage"):
                verify.inspect_android([watch], ["arm64-v8a"])
            apk(watch, modules=verify.WEAR_MODULES, omit="crypto")
            with self.assertRaisesRegex(verify.InspectionError, "crypto ABI coverage"):
                verify.inspect_android([watch], ["arm64-v8a"], wear=True)

    def test_device_sync_archives_hold_exactly_the_reviewed_c_abi(self) -> None:
        for name in ("webrtc",):
            module = verify.MODULES[name]
            with self.subTest(module=name), tempfile.TemporaryDirectory() as tmp:
                path = Path(tmp, f"libkeyguard_{name}_c.a")
                path.write_bytes(archive(macho()))
                with patch.object(verify, "read_exports", return_value=set(module.exports("c"))):
                    verify.inspect_apple([path], "aarch64", False)
                unreviewed = f"keyguard_{name}_unreviewed"
                with patch.object(verify, "read_exports", return_value=set(module.exports("c")) | {unreviewed}):
                    with self.assertRaisesRegex(verify.InspectionError, f"unreviewed API exports: {unreviewed}"):
                        verify.inspect_apple([path], "aarch64", False)

    def test_android_default_contract_covers_all_four_abis(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp, "complete.apk")
            apk(path, abis=("arm64-v8a", "armeabi-v7a", "x86", "x86_64"))
            self.assertEqual(0, verify.main(["android", str(path)]))

    def test_existing_hardening_requirements_remain_enforced(self) -> None:
        for offset, value, message in ((124, 7, "GNU_STACK is executable"),
                                       (176, 0, "missing GNU_RELRO")):
            data = bytearray(elf())
            struct.pack_into("<I", data, offset, value)
            with self.subTest(message=message), self.assertRaisesRegex(android.InspectionError, message):
                android.inspect_elf(android.Library("test", "arm64-v8a", data), 16384)
            with self.assertRaisesRegex(verify.InspectionError, message):
                verify.binary.inspect_elf_hardening(Path("test"), data)
        data = bytearray(macho())
        struct.pack_into("<I", data, 24, 0x20084)
        with self.assertRaisesRegex(verify.InspectionError, "ALLOW_STACK_EXECUTION"):
            verify.binary.inspect_macho_hardening(Path("test"), data)
        data = bytearray(macho())
        struct.pack_into("<I", data, 32 + 60, 7)
        with self.assertRaisesRegex(verify.InspectionError, "writable/executable"):
            verify.binary.inspect_macho_hardening(Path("test"), data)

    def test_static_archive_readers_avoid_embedded_rust_llvm_bitcode(self) -> None:
        commands = verify.binary.candidate_commands(Path("lib.a"))
        self.assertIn("--no-llvm-bc", commands[0])
        self.assertIn("--no-llvm-bc", commands[1])

    def test_android_split_grouping_is_explicit(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            arm, x86 = Path(tmp, "arm.apk"), Path(tmp, "x86.apk")
            apk(arm)
            apk(x86, abis=("x86_64",))
            with self.assertRaisesRegex(verify.InspectionError, "missing=.*x86_64"):
                verify.inspect_android([arm, x86], ["arm64-v8a", "x86_64"])
            verify.inspect_android([arm, x86], ["arm64-v8a", "x86_64"], split_package=True)
            with self.assertRaisesRegex(verify.InspectionError, "duplicate"):
                verify.inspect_android([arm, arm], ["arm64-v8a"], split_package=True)

    def test_android_rejects_compressed_and_misaligned_packages(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp, "app.apk")
            apk(path, compressed=True)
            with self.assertRaisesRegex(android.InspectionError, "compressed"):
                verify.inspect_android([path], ["arm64-v8a"])
            apk(path, aligned=False)
            with self.assertRaisesRegex(android.InspectionError, "boundary"):
                verify.inspect_android([path], ["arm64-v8a"])

    def test_android_checks_noncrypto_export_contracts(self) -> None:
        module = verify.MODULES["io"]
        required = module.exports("jni")
        for symbols, message in ((required - {module.jni_prefix + "txnWrite"}, "missing JNI"),
                                 (required | {module.jni_prefix + "unreviewed"}, "unreviewed JNI")):
            library = android.Library("io", "arm64-v8a", elf(exports=symbols))
            with self.subTest(message=message), self.assertRaisesRegex(android.InspectionError, message):
                android.inspect_exports(library, required, module.jni_prefix)

    def test_android_rejects_wrong_elf_architecture_and_alignment(self) -> None:
        with self.assertRaisesRegex(android.InspectionError, "machine"):
            android.inspect_elf(android.Library("wrong", "arm64-v8a", elf("x86_64")), 16384)
        with self.assertRaisesRegex(android.InspectionError, "alignment"):
            android.inspect_elf(android.Library("wrong", "arm64-v8a", elf(alignment=4096)), 16384)

    def test_target_architecture_is_checked_for_elf_macho_and_pe(self) -> None:
        pe = bytearray(128)
        pe[:2] = b"MZ"
        struct.pack_into("<I", pe, 0x3C, 64)
        pe[64:68] = b"PE\0\0"
        struct.pack_into("<H", pe, 68, 0x8664)
        for target, data, good, wrong in (("linux", elf(), "aarch64", "x86_64"),
                                          ("macos", macho(), "aarch64", "x86_64"),
                                          ("windows", bytes(pe), "x86_64", "aarch64")):
            verify.require_architecture(Path("test"), data, target, good)
            with self.subTest(target=target), self.assertRaisesRegex(verify.InspectionError, "wrong architecture"):
                verify.require_architecture(Path("test"), data, target, wrong)
            with self.assertRaises(verify.InspectionError):
                verify.require_architecture(Path("test"), data[:3], target, good)

    def test_pe_export_parser_reads_stripped_dll_without_external_tools(self) -> None:
        symbols = ("exportedFunction", "secondFunction")
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp, "native.dll")
            path.write_bytes(pe_exports(symbols))
            with patch.object(verify.binary, "read_symbol_output", side_effect=AssertionError("external tool")):
                self.assertEqual(set(symbols), verify.read_exports(path, ".dll"))
            verify.binary.inspect_pe_hardening(path, path.read_bytes())

    def test_pe_hardening_requires_aslr_and_nx_on_every_architecture(self) -> None:
        for machine in (0x8664, 0xAA64):
            data = bytearray(pe_exports(machine=machine))
            with self.subTest(machine=machine):
                verify.binary.inspect_pe_hardening(Path("native.dll"), data)
            for flags in (0x40, 0x100):  # Only DYNAMIC_BASE, only NX_COMPAT.
                struct.pack_into("<H", data, 88 + 70, flags)
                with self.subTest(machine=machine, flags=flags), \
                        self.assertRaisesRegex(verify.InspectionError, "missing DYNAMIC_BASE or NX_COMPAT"):
                    verify.binary.inspect_pe_hardening(Path("native.dll"), data)

    def test_pe_coff_symbols_do_not_satisfy_export_contract(self) -> None:
        data = bytearray(pe_exports())
        # Add a defined external COFF symbol that is absent from the export table.
        struct.pack_into("<II", data, 64 + 12, 1400, 1)
        data[1400:1408] = b"private\0"
        struct.pack_into("<IhHBB", data, 1408, 0, 1, 0x20, 2, 0)
        struct.pack_into("<I", data, 1418, 4)
        exports = verify.binary.read_pe_exports(Path("native.dll"), data)
        self.assertEqual({"exportedFunction"}, exports)
        with self.assertRaisesRegex(verify.InspectionError, "missing exports: private"):
            verify.require_exports("native.dll", exports, frozenset({"private"}), None)

    def test_pe_export_parser_handles_missing_and_truncated_tables(self) -> None:
        data = bytearray(pe_exports())
        struct.pack_into("<II", data, 88 + 112, 0, 0)
        self.assertEqual(set(), verify.binary.read_pe_exports(Path("native.dll"), data))
        for offset, value, message in ((88 + 112, 0x2000, "unmapped"),
                                       (512 + 24, 0xFFFFFFFF, "truncated"),
                                       (512 + 32, 0, "missing PE export table"),
                                       (512 + 128, 0x2000, "unmapped")):
            data = bytearray(pe_exports())
            struct.pack_into("<I", data, offset, value)
            with self.subTest(offset=offset), self.assertRaisesRegex(verify.InspectionError, message):
                verify.binary.read_pe_exports(Path("native.dll"), data)
        with self.assertRaisesRegex(verify.InspectionError, "truncated"):
            verify.binary.read_pe_exports(Path("native.dll"), pe_exports()[:400])
        data = bytearray(pe_exports())
        struct.pack_into("<H", data, 512 + 192, 5)
        with self.assertRaisesRegex(verify.InspectionError, "invalid ordinal"):
            verify.binary.read_pe_exports(Path("native.dll"), data)

    def test_desktop_requires_helpers_and_each_library(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            names = [verify.library_filename(name, "macos") for name in verify.DESKTOP_MODULES]
            names += ["keyguard-lib", *verify.DESKTOP_HELPERS]
            for name in names:
                (root / name).write_bytes(macho())
                (root / name).chmod(0o755)

            exports = desktop_exports("macos", verify.DESKTOP_MODULES, "keyguard-lib")
            with patch.object(verify, "read_exports", side_effect=exports):
                verify.inspect_desktop(root, "macos", "aarch64")
                for name in names[1:]:
                    path = root / name
                    data = path.read_bytes()
                    path.unlink()
                    with self.subTest(name=name), self.assertRaisesRegex(verify.InspectionError, "missing bundled"):
                        verify.inspect_desktop(root, "macos", "aarch64")
                    path.write_bytes(data)
                    path.chmod(0o755)
                if os.name != "nt":
                    (root / "keyguard-gpg-agent").chmod(0o644)
                    with self.assertRaisesRegex(verify.InspectionError, "not executable"):
                        verify.inspect_desktop(root, "macos", "aarch64")

    def test_macos_safari_extension_is_checked_and_required_on_request(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            # Resolved, as the launcher is: macOS's temporary directory is behind a symlink.
            root = Path(tmp).resolve()
            app = root / "Keyguard.app"
            (app / "Contents/app/resources").mkdir(parents=True)
            (app / "Contents/app/resources" / verify.library_filename("crypto", "macos")).write_bytes(b"")
            (app / "Contents/Info.plist").write_bytes(plistlib.dumps({"CFBundleIdentifier": "com.artemchep.keyguard"}))

            # A package without the appex passes unless it is required, whether
            # the root holds the app or is the app.
            verify.inspect_safari_extension(root, "aarch64", required=False)
            verify.inspect_safari_extension(app, "aarch64", required=False)
            with self.assertRaisesRegex(verify.InspectionError, "missing the Safari extension"):
                verify.inspect_safari_extension(root, "aarch64", required=True)

            appex = app / verify.SAFARI_APPEX
            (appex / "Contents/Resources").mkdir(parents=True)
            info = {
                "CFBundleIdentifier": "com.artemchep.keyguard.safari",
                "CFBundleExecutable": "KeyguardSafari",
                "NSExtension": {"NSExtensionPointIdentifier": verify.SAFARI_EXTENSION_POINT},
            }
            (appex / "Contents/Info.plist").write_bytes(plistlib.dumps(info))
            manifest = appex / "Contents/Resources/manifest.json"
            manifest.write_text(json.dumps(SAFARI_MANIFEST), encoding="utf-8")
            sandboxed = plistlib.dumps({"com.apple.security.app-sandbox": True})

            def tools(command, **_kwargs):
                return subprocess.CompletedProcess(command, 0, stdout=sandboxed if "-d" in command else b"", stderr=b"")

            with patch.object(verify.subprocess, "run", side_effect=tools) as run:
                verify.inspect_safari_extension(root, "aarch64", required=True)
                commands = [call.args[0] for call in run.call_args_list]
                self.assertIn(["codesign", "--verify", "--strict", "--verbose=2", str(appex)], commands)
                self.assertIn(["codesign", "--verify", "--strict", "--verbose=2", str(app)], commands)
                self.assertIn([
                    "lipo", str(appex / "Contents/MacOS/KeyguardSafari"), "-verify_arch", "arm64",
                ], commands)

                sandboxed = plistlib.dumps({})
                with self.assertRaisesRegex(verify.InspectionError, "no app sandbox"):
                    verify.inspect_safari_extension(root, "aarch64", required=True)
                sandboxed = plistlib.dumps({"com.apple.security.app-sandbox": True})

                (appex / "Contents/Info.plist").write_bytes(plistlib.dumps({**info, "CFBundleIdentifier": "other.safari"}))
                with self.assertRaisesRegex(verify.InspectionError, "bundle ID"):
                    verify.inspect_safari_extension(root, "aarch64", required=True)
                (appex / "Contents/Info.plist").write_bytes(plistlib.dumps(info))

                # Chromium's build, packaged by mistake.
                manifest.write_text(json.dumps({"manifest_version": 3, "background": {"service_worker": "background.js"}}),
                                    encoding="utf-8")
                with self.assertRaisesRegex(verify.InspectionError, "not the Safari build"):
                    verify.inspect_safari_extension(root, "aarch64", required=True)

                manifest.unlink()
                with self.assertRaisesRegex(verify.InspectionError, "invalid Safari extension"):
                    verify.inspect_safari_extension(root, "aarch64", required=True)

            # The signature check fails; the other tools pass.
            def broken_signature(command, **kwargs):
                if command[:2] == ["codesign", "--verify"]:
                    raise subprocess.CalledProcessError(1, command, stderr=b"a sealed resource is missing or invalid")
                return tools(command, **kwargs)

            manifest.write_text(json.dumps(SAFARI_MANIFEST), encoding="utf-8")
            with patch.object(verify.subprocess, "run", side_effect=broken_signature), \
                    self.assertRaisesRegex(verify.InspectionError, "sealed resource"):
                verify.inspect_safari_extension(root, "aarch64", required=True)

    def test_only_windows_desktop_requires_the_passkey_provider(self) -> None:
        self.assertNotIn("windows_passkeys", verify.DESKTOP_MODULES)
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            names = [verify.library_filename(name, "windows") for name in verify.WINDOWS_DESKTOP_MODULES]
            names += ["keyguard-lib.dll", *(helper + ".exe" for helper in verify.DESKTOP_HELPERS)]
            for name in names:
                (root / name).write_bytes(b"MZ")

            exports = desktop_exports("windows", verify.WINDOWS_DESKTOP_MODULES, "keyguard-lib.dll")
            with patch.object(verify, "inspect_windows_runtime"), \
                    patch.object(verify, "require_architecture"), \
                    patch.object(verify, "read_exports", side_effect=exports), \
                    patch.object(verify.binary, "inspect_hardening", return_value="hardened"):
                verify.inspect_desktop(root, "windows", "x64")
                (root / verify.library_filename("windows_passkeys", "windows")).unlink()
                with self.assertRaisesRegex(verify.InspectionError, "missing bundled library keyguard_windows_passkeys_jni.dll"):
                    verify.inspect_desktop(root, "windows", "x64")

    def test_every_desktop_package_requires_the_agent_ipc_library(self) -> None:
        # Edited in the DESKTOP_MODULES literal, so Windows inherits it.
        self.assertIn("agent_ipc", verify.WINDOWS_DESKTOP_MODULES)
        self.assertNotIn("agent_ipc", verify.APPLE_APP_MODULES)
        for platform, bridge, suffix in (("linux", "keyguard-lib", ""), ("macos", "keyguard-lib", ""),
                                         ("windows", "keyguard-lib.dll", ".exe")):
            with self.subTest(platform=platform), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                modules = verify.WINDOWS_DESKTOP_MODULES if platform == "windows" else verify.DESKTOP_MODULES
                names = [verify.library_filename(name, platform) for name in modules] + [bridge]
                names += [helper + suffix for helper in verify.DESKTOP_HELPERS]
                for name in names:
                    (root / name).write_bytes(b"")
                    (root / name).chmod(0o755)

                exports = desktop_exports(platform, modules, bridge)
                with patch.object(verify, "inspect_windows_runtime"), \
                        patch.object(verify, "require_architecture"), \
                        patch.object(verify, "read_exports", side_effect=exports), \
                        patch.object(verify.binary, "inspect_hardening", return_value="hardened"):
                    verify.inspect_desktop(root, platform, "x86_64")
                    library = verify.library_filename("agent_ipc", platform)
                    (root / library).unlink()
                    with self.assertRaisesRegex(verify.InspectionError, f"missing bundled library {library}"):
                        verify.inspect_desktop(root, platform, "x86_64")

    def test_apple_archive_checks_members_and_full_module_contract(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp, "libkeyguard_io_c.a")
            path.write_bytes(archive(macho()))
            with patch.object(verify, "read_exports", return_value=set(verify.MODULES["io"].exports("c"))):
                verify.inspect_apple([path], "aarch64", False)
                path.write_bytes(archive(macho("x86_64")))
                with self.assertRaisesRegex(verify.InspectionError, "wrong architecture"):
                    verify.inspect_apple([path], "aarch64", False)
            with self.assertRaisesRegex(verify.InspectionError, "truncated"):
                verify.archive_members(path, archive(macho())[:-10])

    def test_launch_at_login_is_desktop_only_and_has_a_reviewed_bridge_contract(self) -> None:
        module = verify.MODULES["launch_at_login"]
        self.assertIn("launch_at_login", verify.DESKTOP_MODULES)
        self.assertIn("launch_at_login", verify.WINDOWS_DESKTOP_MODULES)
        self.assertNotIn("launch_at_login", verify.ANDROID_MODULES)
        self.assertEqual(module.jni_methods, ("abiVersion", "execute", "lastError"))
        self.assertEqual(module.c_methods, ("abi_version", "execute", "last_error"))
        for interface, prefix in (("jni", module.jni_prefix), ("c", "keyguard_launch_at_login_")):
            required = module.exports(interface)
            verify.require_exports("fixture", set(required), required, prefix)
            with self.subTest(interface=interface), self.assertRaisesRegex(verify.InspectionError, "missing exports"):
                verify.require_exports("fixture", set(), required, prefix)
            with self.subTest(interface=interface), self.assertRaisesRegex(verify.InspectionError, "unreviewed API exports"):
                verify.require_exports("fixture", set(required) | {prefix + "unreviewed"}, required, prefix)
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "libkeyguard_launch_at_login_c.a"
            path.write_bytes(archive(macho()))
            with patch.object(verify, "read_exports", return_value=set(module.exports("c"))):
                verify.inspect_apple([path], "aarch64", False)

    def test_network_cost_is_desktop_jni_only_and_has_a_reviewed_bridge_contract(self) -> None:
        module = verify.MODULES["network_cost"]
        self.assertIn("network_cost", verify.WINDOWS_DESKTOP_MODULES)
        # Android and the Apple apps read the platform APIs in Kotlin.
        self.assertNotIn("network_cost", verify.ANDROID_MODULES)
        self.assertNotIn("network_cost", verify.APPLE_APP_MODULES)
        required = module.exports("jni")
        self.assertEqual(
            {module.jni_prefix + name for name in ("abiVersion", "open", "waitChange", "close")},
            required,
        )
        with self.assertRaisesRegex(verify.InspectionError, "unreviewed API exports"):
            verify.require_exports("fixture", set(required) | {module.jni_prefix + "unreviewed"}, required, module.jni_prefix)

    def test_agent_ipc_archive_holds_exactly_the_reviewed_c_abi(self) -> None:
        module = verify.MODULES["agent_ipc"]
        self.assertEqual((11, 12), (len(module.exports("jni")), len(module.exports("c"))))
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp, "libkeyguard_agent_ipc_c.a")
            path.write_bytes(archive(macho()))
            with patch.object(verify, "read_exports", return_value=set(module.exports("c"))):
                verify.inspect_apple([path], "aarch64", False)
            with patch.object(verify, "read_exports", return_value=set(module.exports("c")) | {"keyguard_agent_ipc_unreviewed"}):
                with self.assertRaisesRegex(verify.InspectionError, "unreviewed API exports: keyguard_agent_ipc_unreviewed"):
                    verify.inspect_apple([path], "aarch64", False)

    def test_apple_app_and_crypto_link_contracts_are_distinct(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp, "test.kexe")
            path.write_bytes(macho(file_type=2))
            sentinels = {f"keyguard_{name}_abi_version" for name in verify.APPLE_APP_MODULES}
            with patch.object(verify, "read_exports", return_value=sentinels):
                verify.inspect_apple([path], "aarch64", False)
                with self.assertRaisesRegex(verify.InspectionError, "missing exports"):
                    verify.inspect_apple([path], "aarch64", True)
            with patch.object(verify, "read_exports", return_value=set(verify.MODULES["crypto"].exports("c"))):
                verify.inspect_apple([path], "aarch64", True)
                with self.assertRaisesRegex(verify.InspectionError, "keyguard_io_abi_version"):
                    verify.inspect_apple([path], "aarch64", False)

    def test_default_cli_runs_dependency_policy_and_packaged_launcher(self) -> None:
        with patch.object(verify, "inspect_desktop") as inspect, patch.object(verify, "inspect_dependency_policy") as policy, patch.object(verify, "run_smoke") as run:
            self.assertEqual(0, verify.main(["desktop", "package", "--platform", "linux", "--arch", "x86_64"]))
            inspect.assert_called_once()
            policy.assert_called_once_with([Path("package")])
            run.assert_called_once_with(Path("package"), "linux", None, None)
        with patch.object(verify, "dependencies") as policy:
            policy.scan_artifact.return_value = ["bcprov.jar"]
            with self.assertRaisesRegex(verify.InspectionError, "bcprov.jar"):
                verify.inspect_dependency_policy([Path("package")])


class WindowsRuntimeTest(unittest.TestCase):
    def test_requires_matching_launcher_and_jvm(self) -> None:
        for arch, machine, wrong in (("x86_64", 0x8664, 0xAA64), ("aarch64", 0xAA64, 0x8664)):
            for prefix in ("", "Program Files/Keyguard"):
                with self.subTest(arch=arch, prefix=prefix), tempfile.TemporaryDirectory() as tmp:
                    root = Path(tmp)
                    app = root / prefix
                    resources = app / "app/resources"
                    resources.mkdir(parents=True)
                    (resources / "keyguard.exe").write_bytes(pe_exports(machine=machine))
                    (app / "app/Keyguard.cfg").touch()
                    launcher = app / "Keyguard.exe"
                    runtime = app / "runtime/bin/server/jvm.dll"
                    runtime.parent.mkdir(parents=True)
                    for path in (launcher, runtime):
                        path.write_bytes(pe_exports(machine=machine))
                    verify.inspect_windows_runtime(root, arch)
                    for path in (launcher, runtime):
                        path.write_bytes(pe_exports(machine=wrong))
                        with self.assertRaisesRegex(verify.InspectionError, "wrong architecture"):
                            verify.inspect_windows_runtime(root, arch)
                        path.unlink()
                        message = "launcher is missing" if path == launcher else "missing bundled runtime binary"
                        with self.assertRaisesRegex(verify.InspectionError, message):
                            verify.inspect_windows_runtime(root, arch)
                        path.write_bytes(pe_exports(machine=machine))
                    (root / "duplicate/app").mkdir(parents=True)
                    (root / "duplicate/app/Keyguard.cfg").touch()
                    with self.assertRaisesRegex(verify.InspectionError, "Expected one Windows application root"):
                        verify.inspect_windows_runtime(root, arch)

    def test_requires_application_config(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "Keyguard.exe").write_bytes(pe_exports())
            with self.assertRaisesRegex(verify.InspectionError, "Expected one Windows application root"):
                verify.inspect_windows_runtime(root, "x86_64")


if __name__ == "__main__":
    unittest.main()
