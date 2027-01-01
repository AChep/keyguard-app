---
title: Linked devices
description: Link Keyguard on your devices to sync app settings, such as email forwarders and wordlists, between them directly, without a server of your own.
section: sync
type: feature
toc: true
order: 20
platforms: [android, ios, linux, macos, windows]
premium: true
stage: beta
related: [blocked-uris, email-relays, generator, security, url-overrides, watchtower]
---

Linked devices syncs app settings, such as email forwarders and wordlists,
between the Keyguard apps on your devices. Vault items sync through their
own accounts. Linking alone gives a device no vault access. To send an
invitation to a linked Android or desktop device, see
[Add a device](/docs/peer-to-peer/vaults/#add-a-device).

### Before you begin

- An up-to-date Keyguard on every device you want to link.
- A [Premium](/docs/premium/) purchase or a self-hosted relay server.
- Network access to Keyguard's relay, or to your own. See
  [Use your own relay](#use-your-own-relay).

## How syncing works

Devices sync while Keyguard is open and unlocked on both at once.
If they can't connect directly, a relay forwards the changes.

**Relay storage** lets devices sync without being online together. It's on by
default and works only while every linked device has it on. Turn it off in
**Settings > Linked devices > Relay server**.

When an invitation arrives, open the sync status and select **Review**
beside **Vault invitations**. On phones, the shortcut appears briefly.
You can always open **Settings > Linked devices > Vault invitations**.

The two devices you link prepare automatically. On other devices in
the group or after updating an existing link, unlock Keyguard on the
receiving device with its app password.
If you use biometrics, open **Vault invitations** and choose
**Enable vault invitations**. Enter your app password when prompted.
Keep Keyguard online until it says **Ready to receive invitations**.
Check each device’s readiness under **Linked devices**.
On a Mac, use the desktop edition. The native macOS app doesn’t support
vault invitations.

## Choose what a device syncs

In **Settings > Linked devices**, under **Sync on this device**, turn on the
categories this device should sync. Set them before or after you link the
device.

| Category | Data |
| --- | --- |
| [Email forwarders](/docs/email-relays/) | Services and their API keys |
| Wordlists | [Custom wordlists](/docs/generator/#custom-wordlists) and their words |
| [URL overrides](/docs/url-overrides/) | All but the built-in **HTTPS-ify** |
| [Blocked URIs](/docs/blocked-uris/) | Rules and their switches |
| Privileged apps | **User apps** only |
| Watchtower alert read status | Which [Watchtower](/docs/watchtower/) alerts you've read for the same vault items |

A new wordlist shows up on the other devices once its words arrive.

What is off stays on this device. When you turn it on again, the newest
change wins for settings. For Watchtower, an alert read on any device counts
as read on all of them. A changed alert appears as new. If the same alert
returns, it stays read for at least 14 days after it cleared and while
another linked device still shares its read status.

To sync Watchtower read status, Keyguard shares identifiers for read alerts.
The item must first sync through its own account.

A device with an older Keyguard may not support every category. It catches up
once you update it.

## Link a device

One device shows a code and the other scans it. Let the device with a camera
scan.

Before pairing, check **Device name** and **Relay server** under **This device**.
Keyguard suggests your device's name or model when available.

1. On the first device, in **Settings > Linked devices**, select
   **Link a device > Show a code**, then enter your app password. A pairing
   code appears.
2. On the other device, in **Settings > Linked devices**, select
   **Link a device > Scan a code**.
3. Enter your app password, then scan the code. Without a camera, paste the
   text into **Pairing code**.
4. The scanning device shows 6 digits. Type them into **Digits** on the other
   device, which then shows **The digits match**.
5. On the scanning device, select **Yes, they match**. The devices are linked.

On a linked device, select **Link another device** instead. The new device
joins the link of the linked one. If both devices are linked to other devices,
unlink one of them first.

On Android and iPhone, you can also start step 2 with **Scan QR code** in
the vault. After scanning, enter your app password and continue with step 4.

A code works once, for 3 minutes. **New code** makes another. Anyone who scans
the code can ask to join, so show it only to your own devices.

Adding, removing or unlinking a device needs your app password. Biometrics
are not enough, so a stolen device, even unlocked, can't change your devices.

Matching digits prove that no one sat between the two devices. If they differ,
select **No** or **Cancel**.

## Manage devices

Select a device under **Other devices** or **This device** to open **Device details**.
You can see when it joined the link and which device added it. Select the
fingerprint or device ID to copy it.

For another device, you can also check the last contact and connection method.
On Android and desktop, **Vault invitations** shows whether that device can
receive an invitation, even without a live connection.

| Action | Result |
| --- | --- |
| **Rename** | Under **This device**, select the pencil beside the device name. Your other devices show the new name after they sync. |
| **Remove** | Open the menu beside another device and select **Remove**. Confirm, then enter your app password. The device stops syncing with your linked devices, and so do the devices it added that you select. If it connects to one of them within 7 days, it learns that it was removed. It can't find your other devices on the relay. To link it again, add it from another device. |
| **Unlink this device** | Enter your app password. This device stops syncing and tries to notify connected devices. Its data, name and relay server stay. |

Offline devices learn from a notified device. Otherwise, remove the unlinked
device from their lists.

:::caution
A removed device keeps the data it already has. Keyguard can't wipe it
remotely. If it knows your app password, it can still remove your other
devices through one that missed its removal. Keyguard warns when only
devices that are no longer linked removed a device. If you didn't remove
it, link your devices again.
:::

## Use your own relay

For Docker setup instructions, see [Self-host a relay server](/docs/self-host-relay/).
Once the relay is running, configure each device.

1. In **Settings > Linked devices**, under **This device**, select
   **Relay server**.
2. Enter the **Relay URL**, such as `wss://relay.example.com`.
3. If your relay requires an **Access token**, enter it.
4. Select **Save**.

An empty **ICE servers URL** means the relay's own endpoint. An ICE
endpoint on another host doesn't get the access token. An empty **Relay URL**
means Keyguard's relay. Turn off **Allow local network** to use only TURN and
the relay.

A pairing code carries the relay URLs, but not the access token, which Keyguard
sends only to the relay it was saved for. On the device you add, set the
same relay URL and the token in **Relay server** before you scan a code.

## Connections

The devices list shows which connection each device last used.

| Connection | When Keyguard uses it |
| --- | --- |
| Local network | Both devices are on the same network, and **Allow local network** is on. |
| Direct connection | The devices are on different networks, and a STUN server helps them connect directly. |
| TURN server | No direct connection works. A TURN server forwards the encrypted traffic. |
| Relay | Nothing else connects quickly. The relay forwards the encrypted traffic. |

## Data the relay sees

The relay passes connection details between your devices.

Devices encrypt all traffic end to end with the Noise protocol, on top of the
encryption WebRTC adds, and seal each stored item for your linked devices. The
relay and the TURN server can't read or change them.

| They see | They never see |
| --- | --- |
| Your devices' IP addresses | Synced data and API keys |
| When devices connect or store items, and the sizes of encrypted messages and items, padded to size steps | Device names |
| A room ID for each pair of devices, and a random ID per connection | A room's group |

A device's rooms share one connection: the relay can link them to its IP
address.

The [Privacy policy](/privacy/) says how long Keyguard's relay keeps this data.

## Network permissions

| Platform | Prompt |
| --- | --- |
| Android | The **Local network** permission. See [Android permissions](/docs/security/#android-permissions). |
| macOS | Local network access. With the firewall on, macOS also asks to allow incoming connections. |
| Windows | Windows Firewall asks to allow Keyguard. Allow it on private networks. |

## Limitations

| Area | Limitation |
| --- | --- |
| Sync | Without relay storage, both devices must have Keyguard open and unlocked. |
| Relay storage | Best effort. The relay deletes items after 7 days, or earlier when its disk runs low. |
| Network | Devices on the same network still need the relay to find each other. |
| Wordlists | A list larger than 16 MiB, or of more than 1,048,576 words, stays on its device. A word that is in a list twice syncs once. |

## Troubleshooting

### "The code expired"

The code wasn't scanned within 3 minutes, or it was used before. Start the
pairing again, and scan the new code within 3 minutes.

### "The digits didn't match. Nothing was shared"

The code came from another device, or something on the network sat between
the devices. Pair again with a code from your own device. If the digits
differ again, use another network or your own relay.

### "Update Keyguard on this device" or "on the other device"

The devices use different pairing protocols. Update the device it names, then
pair again.

### A device shows "Never connected"

The two devices haven't connected since the device was added. Open Keyguard
and unlock it on both devices at the same time. If the screen shows "Not
connected to the relay", check the network and **Relay server** on that
device.
