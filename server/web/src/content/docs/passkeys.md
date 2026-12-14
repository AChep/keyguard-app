---
title: Passkeys
description: "How passkeys work, why they resist phishing, and how Keyguard stores and signs with them."
section: autofill
type: concept
order: 20
platforms: [android, wear-os, linux, macos, windows]
related: [passkey-provider, browser-extension, credential-exchange, troubleshoot-autofill]
---

A passkey signs you in to a website or app without a password. It's a
discoverable credential from [Web Authentication](https://www.w3.org/TR/webauthn-2/)
(WebAuthn), the W3C standard built on FIDO2: the authenticator finds it for the
site, so you don't enter a username.

## How passkeys work

Each passkey is a key pair created for one site, called the relying party. The
site keeps the public key. The private key stays with the authenticator, here
your Keyguard vault.

At registration, the site sends a random challenge and its relying party ID
(RP ID), which comes from its domain. The authenticator creates a key pair
scoped to that RP ID. The site stores the public key and a credential ID.

At sign-in, the site sends a fresh challenge. The authenticator finds the
passkey for the RP ID, confirms that you're present, and signs the challenge
together with the page's origin. The site checks the signature with the stored
public key.

## Attack resistance

| Attack | Why a passkey resists it |
| --- | --- |
| Server breach | The site stores only public keys, which can't sign in. |
| Phishing | The signature covers the page's origin. A look-alike domain has a different RP ID, so the authenticator doesn't offer the real site's passkey there. |
| Credential stuffing | Each site gets its own key pair. Nothing is reused. |
| Replay | Each sign-in signs a fresh challenge, so a captured response fails the next time. |

## What Keyguard stores

For each passkey, Keyguard stores the private key and its algorithm, credential
ID, RP ID, user handle, username, display name, creation date and signature
counter. Every new
passkey created by Keyguard also has a PRF secret. The site keeps only
the public key and the credential ID.

A passkey is part of a login item. It's encrypted with the rest of your vault
and syncs with that item's account. Bitwarden accounts store it in Bitwarden's
passkey format, and the PRF secret in a hidden custom field. Bitwarden clients
limited to ES256 can't use P-384 or ML-DSA passkeys.

In a KeePass database, Keyguard writes the first passkey to KeePassXC fields
if it's a compatible P-256 passkey. It stores all other passkeys in concealed
Keyguard fields.

## How Keyguard handles passkeys

- **Algorithm.** Keyguard creates ES256 passkeys (ECDSA on P-256). The site
  must accept ES256 to register a passkey. You can also sign in with existing
  ES384 (ECDSA on P-384), ML-DSA-44 and ML-DSA-65 passkeys you import or
  sync. ML-DSA keys must contain a seed. If the PKCS#8 key also includes
  the expanded key, Keyguard checks that it matches the seed. An expanded
  key alone can appear in the picker after sync, but can't sign you in.
- **Attestation.** Keyguard uses "none" attestation: it sends no attestation
  statement.
- **Signature counter.** WebAuthn defines a
  [signature counter](https://www.w3.org/TR/webauthn-2/#sctn-sign-counter) to
  reveal cloned authenticators. Keyguard creates passkeys with a counter of
  zero and never increments it. Copies of a vault on several devices can't keep
  one counter in step.
- **Backup eligibility.** Keyguard marks its passkeys as backup eligible, which
  tells the site that a passkey can sync between devices.
- **PRF.** Keyguard supports the
  [PRF extension](https://www.w3.org/TR/webauthn-3/#prf-extension), which lets a
  site derive encryption keys from a passkey. Every new passkey created by
  Keyguard supports PRF and returns PRF responses only when requested, including
  after registration. On Windows, sites receive PRF results only on recent
  Windows 11 updates.
- **Use in apps and browsers.** Keyguard can answer passkey requests from the
  system. See [Use Keyguard as a passkey provider](/docs/passkey-provider/).
  In desktop browsers, the [browser extension](/docs/browser-extension/#use-passkeys)
  answers them.
- **Transfer.** [Export your vault](/docs/export/) and
  [Credential Exchange](/docs/credential-exchange/) both carry passkeys and
  their PRF secrets with their items.
- **Watchtower.** The **Available Passkeys** check in
  [Watchtower](/docs/watchtower/) lists logins for sites that support passkeys
  but have none.
