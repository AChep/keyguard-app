#!/usr/bin/env python3
"""Generate or check the repository's native bridge protocols."""

import argparse
from pathlib import Path
import re
import subprocess


ROOT = Path(__file__).resolve().parent.parent
MANIFEST = "util/ffi/tools/native-protocol/Cargo.toml"
PROTOCOLS = {
    "crypto": (
        "util/crypto/schema/native_crypto.proto",
        "keyguard.nativecrypto.v1.rs",
        "util/crypto/rust/crates/keyguard-crypto-core/src/protocol/generated.rs",
    ),
    "windows-passkeys": (
        "util/windows-passkeys/schema/windows_passkeys.proto",
        "keyguard.windowspasskeys.v1.rs",
        "util/windows-passkeys/rust/crates/keyguard-windows-passkeys-core/src/protocol/generated.rs",
    ),
}
CRYPTO_WIRE_MODEL = (
    "util/crypto/src/commonMain/kotlin/com/artemchep/keyguard/nativecrypto/NativeCryptoProtocol.kt"
)


def find_enum_lists(source):
    """Yield the line, name and type of each List property of an enum class declared in source."""
    enums = set(re.findall(r"\benum\s+class\s+(\w+)", source))
    for match in re.finditer(r"\bva[lr]\s+(\w+)\s*:\s*List\s*<\s*(\w+)\s*>", source):
        name, element = match.groups()
        if element in enums:
            yield source.count("\n", 0, match.start()) + 1, name, element


def check_crypto_wire_model():
    """Rust packs repeated enums, and kotlinx.serialization can't read a packed enum list."""
    source = (ROOT / CRYPTO_WIRE_MODEL).read_text(encoding="utf-8")
    errors = [
        f"{CRYPTO_WIRE_MODEL}:{line}: {name} is a List<{element}>, which can't be decoded. "
        f"Write '@ProtoPacked val {name}: List<Int>' and convert the numbers to the enum by hand."
        for line, name, element in find_enum_lists(source)
    ]
    if errors:
        raise SystemExit("\n".join(errors))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=("generate", "check"))
    parser.add_argument("protocol", choices=PROTOCOLS, nargs="?")
    args = parser.parse_args()
    protocols = [args.protocol] if args.protocol else PROTOCOLS
    for name in protocols:
        if name == "crypto" and args.command == "check":
            check_crypto_wire_model()
        subprocess.run(
            ["cargo", "run", "--manifest-path", MANIFEST, "--locked", "--",
             args.command, *PROTOCOLS[name]],
            cwd=ROOT,
            check=True,
        )


if __name__ == "__main__":
    main()
