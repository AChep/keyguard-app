---
title: Get started with Keyguard
description: Install Keyguard, protect your local vault with an app password and add your first account.
section: get-started
type: tutorial
order: 10
platforms: all
related: [autofill, lock-and-unlock, backups, migrating, watchtower]
---

In this tutorial, you set up Keyguard on one device and add your first
account. You can then search that account's items in your local vault.

### Before you begin

- To pair your devices, have the device with your private or shared vault ready.
- For Bitwarden or Vaultwarden, have your sign-in details ready.
- For an existing KeePass database, you need the `.kdbx` file and its
  password, key file or both.

## Install the app

1. Download Keyguard for your platform from the [Download](/download/) page.
2. Install Keyguard.
3. Open Keyguard. It asks you to create a vault.

## Create the local vault

The local vault holds data from the accounts you add to this device.
The app password protects it and is separate from your Bitwarden or KeePass
password.

1. In **App password**, enter a new password.
2. Optional: to unlock with biometrics, select **Biometric authentication**.
   It appears only on devices that support it.
3. Select **Create a vault**. Keyguard opens your empty vault.

## Add an account

[Private and shared vaults](/docs/peer-to-peer/vaults/) sync between devices.
If you already have one on another device, follow
[Add a device](/docs/peer-to-peer/vaults/#add-a-device).

1. On the empty vault screen, select an account type.
2. Follow the steps for your account.

   | Option | How to get started |
   | --- | --- |
   | **Private vault** | [Create a vault](/docs/peer-to-peer/vaults/#create-a-vault) for your own devices. |
   | **Shared vault** | [Create a vault](/docs/peer-to-peer/vaults/#create-a-vault) to invite others or [join a shared vault](/docs/peer-to-peer/shared-collections/#join-a-shared-vault) with an invitation. |
   | **Bitwarden** | [Connect to a Bitwarden server](/docs/bitwarden/self-hosted/), including Vaultwarden. |
   | **KeePass** | [Open a database](/docs/keepass/#open-a-database) or [create a database](/docs/keepass/#create-a-database). |

Your account appears in **Settings**. Its items appear in the vault as they sync.

## Search your vault

If you created an empty vault, you can
[import from another password manager](/docs/migrating/) first.

In **Search vault**, enter part of an item's name. Matching items appear as you
type.
