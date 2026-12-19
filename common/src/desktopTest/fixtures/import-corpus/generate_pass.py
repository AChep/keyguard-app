#!/usr/bin/env python3
"""Regenerates the pass stores of the import corpus with the real tools.

Test-only and not part of any build. Run on the host:

- ``keys`` makes the two corpus keys of ``pass-keys/``; every store must be
  regenerated after it;
- ``pass`` writes a store with the pass CLI and GnuPG of the host;
- ``gopass`` and ``pass-import`` build ``pass.Dockerfile`` and run this
  script again inside it, with ``gopass-store`` or ``pass-import-store``,
  without network; the container hands the store back as a tar archive on
  stdout;
- ``all`` runs ``pass``, ``gopass`` and ``pass-import`` and then rewrites
  ``checksums.sha256``.

Every GnuPG home, password store, git and gopass configuration is a fresh
temporary directory, and the tools see none of the user's environment but
``PATH``. Every value is synthetic; the private keys of ``pass-keys/`` are
public test material and must never be reused. See
``common/src/desktopTest/resources/import-corpus/README.md``.
"""

import argparse
import base64
import io
import json
import os
import re
import select
import shutil
import subprocess
import sys
import tarfile
import tempfile
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
DESKTOP_TEST = HERE.parents[1]
CORPUS = DESKTOP_TEST / "resources" / "import-corpus"
KEYS = CORPUS / "pass-keys"
SEED = HERE / "seed"

IMAGE = "keyguard-import-corpus-pass"
CONTAINER_DESKTOP_TEST = "/desktopTest"

KEY_SPECS = {
    "ed25519": {
        "uid": "Keyguard import corpus (pass, ed25519) <pass-ed25519@example.com>",
        "email": "pass-ed25519@example.com",
        "algorithms": ("ed25519", "cv25519"),
        "aead": True,
    },
    "rsa3072": {
        "uid": "Keyguard import corpus (pass, rsa3072) <pass-rsa3072@example.org>",
        "email": "pass-rsa3072@example.org",
        "algorithms": ("rsa3072", "rsa3072"),
        "aead": False,
    },
}
# Made on every run and thrown away: the files for it cannot be decrypted.
MISSING_KEY = {
    "uid": "Keyguard import corpus (pass, missing key) <pass-missing@example.net>",
    "email": "pass-missing@example.net",
    "algorithms": ("ed25519", "cv25519"),
}
# The preferences of a key made before GnuPG 2.3: without AEAD, GnuPG
# encrypts to it with SEIPD v1 and an MDC instead of the OCB packet.
NO_AEAD_PREFERENCES = "AES256 AES192 AES SHA512 SHA384 SHA256 SHA224 ZLIB BZIP2 ZIP Uncompressed"
KEYS_HEADER = ["file", "fingerprint", "encryption_subkey", "uid", "aead"]

PASS_IMPORT_COLUMNS = "title,password,login,email,url,comments,otpauth,group"

ANSI_ESCAPE = re.compile(r"\x1b\[[0-9;?]*[A-Za-z]")
# The version in the output of `pass version`.
PASS_VERSION = re.compile(r"v(\d+(?:\.\d+)+)")
# Lets gpg make and edit keys without a passphrase or a pinentry.
NO_PASSPHRASE = ("--pinentry-mode", "loopback", "--passphrase", "")

# The bookkeeping of generate.py is imported; keep the corpus free of caches.
sys.dont_write_bytecode = True


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument(
        "command",
        choices=["all", "keys", "pass", "gopass", "pass-import", "gopass-store", "pass-import-store"],
    )
    command = parser.parse_args().command
    if command == "keys":
        generate_keys()
    elif command == "gopass-store":
        write_tar(gopass_store())
    elif command == "pass-import-store":
        write_tar(pass_import_store())
    else:
        if command in ("all", "pass"):
            generate_pass_cli()
        if command in ("all", "gopass"):
            generate_in_container("gopass-store", "gopass")
        if command in ("all", "pass-import"):
            generate_in_container("pass-import-store", "pass-import")
        if command == "all":
            from generate import write_checksums

            write_checksums()


#
# Keys
#


def generate_keys():
    KEYS.mkdir(parents=True, exist_ok=True)
    rows = []
    with tempfile.TemporaryDirectory(prefix="kg-keys-") as work:
        with GnuPG(isolated_env(Path(work))) as gpg:
            for name, spec in KEY_SPECS.items():
                fingerprint = gpg.generate(spec)
                if not spec["aead"]:
                    gpg.drop_aead(fingerprint)
                file = f"{name}.asc"
                (KEYS / file).write_text(gpg.run("--armor", "--export-secret-keys", fingerprint))
                rows.append([
                    file,
                    fingerprint,
                    gpg.encryption_subkey(fingerprint),
                    spec["uid"],
                    "yes" if spec["aead"] else "no",
                ])
    lines = ["\t".join(KEYS_HEADER)] + ["\t".join(row) for row in rows]
    (KEYS / "keys.tsv").write_text("\n".join(lines) + "\n")
    log("Wrote the corpus keys; regenerate every store now.")


def read_keys():
    """The corpus keys, by name: their fingerprint, email and file."""
    file = KEYS / "keys.tsv"
    if not file.exists():
        sys.exit(f"{file} is missing; run `{Path(__file__).name} keys` first.")
    lines = file.read_text().splitlines()
    header = lines[0].split("\t")
    keys = {}
    for line in lines[1:]:
        row = dict(zip(header, line.split("\t")))
        name = row["file"].removesuffix(".asc")
        keys[name] = {**row, "email": KEY_SPECS[name]["email"], "path": KEYS / row["file"]}
    return keys


def recipients(specs, keys):
    """Turns `fingerprint:<key>` and `email:<key>` into what `.gpg-id` holds."""
    resolved = []
    for spec in specs:
        kind, name = spec.split(":", 1)
        resolved.append(keys[name]["fingerprint"] if kind == "fingerprint" else keys[name]["email"])
    return resolved


#
# pass, on the host
#


def generate_pass_cli():
    seed = json.loads((SEED / "pass.json").read_text())
    # A short temporary path: gpg-agent's sockets live in the GnuPG home.
    with tempfile.TemporaryDirectory(prefix="kg-pass-") as work:
        work = Path(work)
        store = work / ".password-store"
        env = isolated_env(work, PASSWORD_STORE_DIR=str(store))
        with GnuPG(env) as gpg:
            keys = gpg.import_corpus_keys(read_keys())
            keys["missing"] = {"fingerprint": gpg.generate(MISSING_KEY), "email": MISSING_KEY["email"]}

            def pass_cli(*args, stdin=None, gpg_opts=None):
                extra = {"PASSWORD_STORE_GPG_OPTS": gpg_opts} if gpg_opts else {}
                return run(["pass", *args], env={**env, **extra}, stdin=stdin)

            folders = seed["recipients"]
            pass_cli("init", *recipients(folders[""], keys))
            pass_cli("git", "init")
            for folder, specs in folders.items():
                if folder:
                    pass_cli("init", "--path", folder, *recipients(specs, keys))
            for entry in seed["entries"]:
                pass_cli("insert", "--multiline", entry["path"], stdin=entry_bytes(entry), gpg_opts=entry.get("gpg_opts"))
                if "generate_in_place" in entry:
                    pass_cli("generate", "--in-place", entry["path"], str(entry["generate_in_place"]))

            pass_version = PASS_VERSION.search(pass_cli("version")).group(1)
            gpg_version = gpg.version()

        # The way the docs tell users to zip a store, and a variant that
        # keeps the `.password-store` folder and its git repository.
        zip_folder(store, ["."], CORPUS / "pass" / "pass-cli.zip", exclude=[".git/*"])
        zip_folder(work, [store.name], CORPUS / "pass" / "pass-cli-wrapped.zip")

    from generate import today, write_provenance

    write_provenance([
        [resource, "pass", pass_version, f"gnupg {gpg_version}", today()]
        for resource in ["pass/pass-cli.zip", "pass/pass-cli-wrapped.zip"]
    ])


def entry_bytes(entry):
    if "content_base64" in entry:
        return base64.b64decode(entry["content_base64"])
    return entry["content"].encode()


#
# gopass and pass-import, in the container
#


def generate_in_container(command, exporter):
    run(["docker", "build", "--quiet", "--file", str(HERE / "pass.Dockerfile"), "--tag", IMAGE, str(HERE)])
    archive = run(
        [
            "docker", "run", "--rm", "--network", "none",
            "--volume", f"{DESKTOP_TEST}:{CONTAINER_DESKTOP_TEST}:ro",
            "--workdir", f"{CONTAINER_DESKTOP_TEST}/{HERE.relative_to(DESKTOP_TEST).as_posix()}",
            "--entrypoint", "python3",
            IMAGE, Path(__file__).name, command,
        ],
        text=False,
    )
    with tempfile.TemporaryDirectory(prefix="kg-store-") as work:
        work = Path(work)
        with tarfile.open(fileobj=io.BytesIO(archive), mode="r:") as tar:
            tar.extractall(work, filter="data")
        versions = json.loads((work / "versions.json").read_text())
        resource = f"pass/{exporter}.zip"
        if exporter == "gopass":
            # gopass keeps its root store in a folder called `root`.
            zip_folder(work / "stores", ["root"], CORPUS / resource, exclude=["root/.git/*"])
            server = f"gnupg {versions['gnupg']}"
        else:
            zip_folder(work / "stores" / "store", ["."], CORPUS / resource, exclude=[".git/*"])
            server = f"pass {versions['pass']}, gnupg {versions['gnupg']}"

    from generate import today, write_provenance

    write_provenance([[resource, exporter, versions[exporter], server, today()]])


def gopass_store():
    """Writes the gopass store of `seed/gopass.json`; runs in the container."""
    seed = json.loads((SEED / "gopass.json").read_text())
    work = Path(tempfile.mkdtemp(prefix="gopass-"))
    env = isolated_env(work, GOPASS_NO_REMINDER="true")
    with GnuPG(env) as gpg:
        keys = gpg.import_corpus_keys(read_keys())

        def gopass(*args, stdin=None):
            return run(["gopass", "--nosync", *args], env=env, stdin=stdin)

        gopass("--yes", "init", "--crypto", "gpgcli", "--storage", "gitfs", *recipients(seed["recipients"], keys))
        for step in seed["steps"]:
            command = step["command"]
            if command == "insert-multiline":
                gopass("insert", "--multiline", "--force", step["path"], stdin=step["content"].encode())
            elif command == "insert":
                gopass("insert", "--force", step["path"], stdin=step["content"].encode())
            elif command == "insert-key":
                gopass("insert", "--force", step["path"], step["key"], stdin=step["value"].encode())
            elif command == "create-website":
                # The wizard reads a terminal only.
                answer_prompts(["gopass", "--nosync", "create"], env, [
                    ("Please select the type of secret", "0"),
                    ("Website URL", step["url"]),
                    ("Username", step["username"]),
                    ("Generate Password?", "n"),
                    ("Enter Password for the Website", step["password"]),
                    ("Retype Password for the Website", step["password"]),
                    ("Credentials saved to", None),
                ])
            elif command == "fscopy":
                source = work / "files" / Path(step["path"]).name
                source.parent.mkdir(exist_ok=True)
                source.write_bytes(base64.b64decode(step["content_base64"]))
                gopass("fscopy", str(source), step["path"])
            elif command == "passkey":
                gopass("--yes", "passkey", "create", step["rp_id"], step["user"])
            elif command == "generate":
                gopass("generate", "--force", step["path"], str(step["length"]))
            else:
                sys.exit(f"Unknown gopass step {command}.")
        versions = {
            "gopass": re.search(r"gopass (\S+)", gopass("version")).group(1),
            "gnupg": gpg.version(),
        }
    return work / "home" / ".local" / "share" / "gopass" / "stores", versions


def pass_import_store():
    """Writes the pass-import store of `seed/pass-import.csv`; runs in the container."""
    work = Path(tempfile.mkdtemp(prefix="pass-import-"))
    stores = work / "stores"
    store = stores / "store"
    env = isolated_env(work, PASSWORD_STORE_DIR=str(store))
    with GnuPG(env) as gpg:
        keys = gpg.import_corpus_keys(read_keys())
        run(["pass", "init", keys["rsa3072"]["fingerprint"]], env=env)
        run(
            [
                "pimport", "pass", "csv", str(SEED / "pass-import.csv"),
                "--cols", PASS_IMPORT_COLUMNS,
                "--out", str(store),
            ],
            env=env,
        )
        versions = {
            "pass-import": run(["pimport", "--version"], env=env).split()[-1],
            "pass": PASS_VERSION.search(run(["pass", "version"], env=env)).group(1),
            "gnupg": gpg.version(),
        }
    return stores, versions


def write_tar(result):
    """Hands a store folder and the tool versions to the host on stdout."""
    stores, versions = result
    with tarfile.open(fileobj=sys.stdout.buffer, mode="w|") as tar:
        tar.add(stores, arcname="stores")
        data = json.dumps(versions).encode()
        info = tarfile.TarInfo("versions.json")
        info.size = len(data)
        tar.addfile(info, io.BytesIO(data))


def answer_prompts(args, env, dialogue, timeout=60):
    """Runs args on a pseudo-terminal and answers every prompt of the
    dialogue in turn; a prompt without an answer is only waited for."""
    import pty

    pid, fd = pty.fork()
    if pid == 0:
        try:
            os.execvpe(args[0], args, env)
        finally:
            os._exit(127)
    output = ""
    position = 0
    deadline = time.monotonic() + timeout

    def read():
        nonlocal output
        ready, _, _ = select.select([fd], [], [], 0.2)
        if not ready:
            return True
        try:
            data = os.read(fd, 4096)
        except OSError:
            return False
        output += data.decode(errors="replace")
        return bool(data)

    for prompt, answer in dialogue:
        while True:
            found = ANSI_ESCAPE.sub("", output).find(prompt, position)
            if found >= 0:
                position = found + len(prompt)
                break
            if not read() or time.monotonic() > deadline:
                sys.exit(f"{' '.join(args)} did not ask for {prompt!r}:\n{output}")
        if answer is not None:
            os.write(fd, f"{answer}\r".encode())
    while read() and time.monotonic() < deadline:
        pass
    _, status = os.waitpid(pid, 0)
    if os.waitstatus_to_exitcode(status) != 0:
        sys.exit(f"{' '.join(args)} failed:\n{output}")


#
# GnuPG
#


class GnuPG:
    """A temporary GnuPG home; its daemons are stopped on exit."""

    def __init__(self, env):
        self.env = env
        self.home = env["GNUPGHOME"]
        self.gpg = shutil.which("gpg", path=env["PATH"])
        self.gpgconf = str(Path(self.gpg).parent / "gpgconf")

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        # Only the daemons of this home: never the user's own agent.
        subprocess.run([self.gpgconf, "--homedir", self.home, "--kill", "all"], env=self.env, check=False)

    def run(self, *args, stdin=None):
        return run([self.gpg, "--batch", "--homedir", self.home, *args], env=self.env, stdin=stdin)

    def generate(self, spec):
        primary, subkey = spec["algorithms"]
        self.run(*NO_PASSPHRASE, "--quick-gen-key", spec["uid"], primary, "cert,sign", "never")
        fingerprint = self.fingerprints(spec["email"])[0]
        self.run(*NO_PASSPHRASE, "--quick-add-key", fingerprint, subkey, "encr", "never")
        return fingerprint

    def drop_aead(self, fingerprint):
        self.run(
            *NO_PASSPHRASE,
            "--command-fd", "0", "--edit-key", fingerprint,
            stdin=f"setpref {NO_AEAD_PREFERENCES}\ny\nsave\n".encode(),
        )

    def key_listing(self, query):
        return self.run("--with-colons", "--with-subkey-fingerprints", "--list-keys", query).splitlines()

    def fingerprints(self, query):
        """The primary key's fingerprint, then its subkeys'."""
        return [line.split(":")[9] for line in self.key_listing(query) if line.startswith("fpr:")]

    def encryption_subkey(self, fingerprint):
        lines = self.key_listing(fingerprint)
        for index, line in enumerate(lines):
            fields = line.split(":")
            if fields[0] == "sub" and "e" in fields[11]:
                return lines[index + 1].split(":")[9]
        sys.exit(f"{fingerprint} has no encryption subkey.")

    def import_corpus_keys(self, keys):
        """Imports the corpus keys and trusts them, as an owner trusts their own."""
        self.run("--import", *[str(key["path"]) for key in keys.values()])
        ownertrust = "".join(f"{key['fingerprint']}:6:\n" for key in keys.values())
        self.run("--import-ownertrust", stdin=ownertrust.encode())
        return keys

    def version(self):
        return re.search(r"gpg \(GnuPG\) (\S+)", self.run("--version")).group(1)


def isolated_env(work, **extra):
    """An environment with nothing of the user's but PATH: its own HOME,
    GnuPG home and git configuration, and no PASSWORD_STORE_*, GOPASS_* or
    GIT_* variable other than these."""
    home = work / "home"
    gnupg = work / "gnupg"
    home.mkdir(exist_ok=True)
    gnupg.mkdir(mode=0o700, exist_ok=True)
    # pass runs `gpg2` whenever there is one on PATH, such as the GnuPG 2.2
    # of GPG Suite on macOS: make it the `gpg` that everything else runs.
    gpg = shutil.which("gpg")
    if not gpg:
        sys.exit("gpg is required.")
    shims = work / "bin"
    shims.mkdir(exist_ok=True)
    (shims / "gpg2").symlink_to(gpg)
    gitconfig = home / ".gitconfig"
    gitconfig.write_text(
        "[user]\n"
        "\tname = Keyguard import corpus\n"
        "\temail = corpus@example.com\n"
        "[commit]\n"
        "\tgpgsign = false\n"
        "[init]\n"
        "\tdefaultBranch = main\n",
    )
    return {
        "PATH": os.pathsep.join([str(shims), os.environ.get("PATH", "/usr/bin:/bin")]),
        "HOME": str(home),
        "GNUPGHOME": str(gnupg),
        "GIT_CONFIG_GLOBAL": str(gitconfig),
        "GIT_CONFIG_NOSYSTEM": "1",
        **extra,
    }


#
# Bookkeeping
#


def zip_folder(cwd, members, out, exclude=()):
    """Zips with Info-ZIP, as a user would; a stale archive is replaced, not
    updated."""
    if not shutil.which("zip"):
        sys.exit("zip is required.")
    out.parent.mkdir(parents=True, exist_ok=True)
    out.unlink(missing_ok=True)
    args = ["zip", "--quiet", "--recurse-paths", str(out), *members]
    if exclude:
        args += ["--exclude", *exclude]
    run(args, cwd=cwd)
    log(f"Wrote {out.relative_to(CORPUS)}.")


def run(args, stdin=None, env=None, cwd=None, text=True):
    result = subprocess.run(args, input=stdin, env=env, cwd=cwd, capture_output=True)
    if result.returncode != 0:
        sys.exit(
            f"{' '.join(str(arg) for arg in args[:4])} failed with {result.returncode}:\n"
            f"{result.stderr.decode(errors='replace')}{result.stdout.decode(errors='replace')}",
        )
    return result.stdout.decode() if text else result.stdout


def log(message):
    print(message, file=sys.stderr)


if __name__ == "__main__":
    main()
