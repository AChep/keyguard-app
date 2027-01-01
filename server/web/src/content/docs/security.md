---
title: Security model
description: "How Keyguard protects the local copy of your vault, what it can't protect against, and its known limitations."
section: security
type: concept
order: 30
platforms: all
related: [lock-and-unlock, security-settings, watchtower, report-vulnerability, architecture]
---

Keyguard keeps an encrypted copy of your vault on each device.
**Settings > Other > Data safety** summarizes its protection.

## Threat model

| Situation | Your vault |
| --- | --- |
| Someone copies Keyguard's files, or takes the device while the vault is locked | Protected. They need the app password or another unlock method you set up. |
| Your Bitwarden server or your KeePass storage is breached | Protected by your account's own encryption. See [Account encryption](#account-encryption). |
| Someone controls a relay or TURN server | They see connection metadata and can interrupt delivery. Your data stays encrypted end to end. See [Sync and relay protocol](/docs/protocol/sync/) for vaults and [Data the relay sees](/docs/linked-devices/#data-the-relay-sees) for app settings. |
| Someone uses the device while the vault is unlocked | Not protected. They can see what you can. |
| Malware runs as your user while the vault is unlocked | Not protected. It may be able to read the screen, the clipboard or Keyguard's memory. |
| An attacker controls the operating system, or the device is rooted | Not protected. They can capture the app password as you enter it. |
| Someone knows your app password | Not protected. Treat it like the master password of an account. |

## App password

The app password never touches the disk or the network. One Argon2id run turns
it and a random 512-bit salt into a key that encrypts the vault key, a random
256-bit key. By default Argon2id uses 64 MiB of memory, 3 passes and 4 lanes.
Memory and passes make each guess expensive; lanes only split the work. See
[Key derivation](/docs/security-settings/#key-derivation).

Vaults from older versions of Keyguard derive the vault key from the app
password, some with PBKDF2, which is far cheaper to guess. Changing the app
password moves them to the new scheme. See
[Change the app password](/docs/lock-and-unlock/#change-the-app-password).

## Encrypted database

The vault key encrypts Keyguard's local database in the SQLCipher format.
The database holds, among other data:

- vault items
- account data, including keys and storage credentials
- generator history, wordlists and email forwarder settings
- usage history

### Data readable while locked

Keyguard stores these details outside the vault.

- SSH and GPG public keys, fingerprints, optional names, and SSH certificates
  with key IDs and principals. The [SSH agent](/docs/ssh-agent/) and
  [GPG agent](/docs/gpg-agent/) can list keys. Using one requires unlocking
  and approval.
- Account names for Android [Credential Exchange](/docs/credential-exchange/).
- [Blocked URIs](/docs/blocked-uris/) marked for use while locked.
- On Android phones and tablets, Keyguard stores login names, masked
  usernames, favorite status, item and account IDs, field types, app signing
  fingerprints and hashes of app and website identifiers by default. These
  can reveal which services you use. Turn off **Suggest logins while locked**
  in **Settings > Autofill** to clear the index.
- Settings and some UI state.

## Account encryption

Your Bitwarden server keeps your items encrypted with your account's keys.
Keyguard decrypts them on the device, as the official apps do. A KeePass
database stays encrypted with its own password and key file wherever you store
it.

[Private and shared vaults](/docs/peer-to-peer/vaults/) encrypt each
collection separately. The [Peer-to-peer security model](/docs/protocol/security/)
explains who holds the keys and which edits a device accepts.

The license server never receives vault data. See [License keys](/docs/license-keys/).

## Vault key in memory

By default, the key that opens the database exists only in memory. Unloading
the app locks the vault. The **Persist vault key on a disk** option writes the
key to disk instead, which trades security for fewer unlocks. See
[Auto-lock](/docs/lock-and-unlock/#auto-lock).

Biometric unlock uses keys protected by the operating system. YubiKey and
security key unlock encrypt the vault key with a secret that only your key can
compute.

## Known limitations

- **Memory.** While the vault is unlocked, decrypted items stay in memory.
- **Clipboard.** A copied value stays until
  [Automatically clear clipboard](/docs/security-settings/#automatically-clear-clipboard)
  removes it. Keyguard marks copied passwords as sensitive, but some clipboard
  managers record them anyway.
- **Auth re-prompt.** It's a check in the app, not extra encryption. See
  [Per-item protection](/docs/items/#per-item-protection).
- **Audits.** Keyguard hasn't had an independent security audit or penetration
  test. Those are very expensive and the maintainer can't currently sponsor it.

## Vault content checks

[Watchtower](/docs/watchtower/) checks the contents of your vault, such as
leaked and reused passwords. Most checks run on the device. See
[How the checks respect your privacy](/docs/watchtower/#how-the-checks-respect-your-privacy).

## Android permissions

Keyguard asks for an Android permission when a feature first needs it.
**Settings > Other > Permissions** lists each one, and turns it on or off.

| Permission | Used to |
| --- | --- |
| **Camera** | Scan QR codes |
| **Post notifications** | Show download progress and [Vault sharing](/docs/vault-sharing/) requests. Android 13 and later. |
| **Local network** | Sync linked devices on the same network, and reach self-hosted Bitwarden, WebDAV and S3 servers on your local network |
| **Write external storage** | Save exports to the Downloads folder. Android 10 and earlier. |

The screen also lists the other permissions the app holds.

## Crash reports and source code

On Android, Keyguard sends crash reports through Firebase Crashlytics, only
after you turn on **Send crash reports**. The desktop apps don't send crash
reports. The source code is open on
[GitHub](https://github.com/AChep/keyguard-app), and you can
[report a vulnerability](/docs/report-vulnerability/) privately.
