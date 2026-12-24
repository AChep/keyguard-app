---
title: Use Keyguard as a passkey provider
description: "Register Keyguard as the system's passkey provider to create and sign in with passkeys stored in your vault."
section: autofill
type: how-to
order: 30
platforms: [android, windows]
related: [passkeys, autofill, browser-extension, troubleshoot-autofill]
---

To create and use passkeys from your vault in apps and browsers, register
Keyguard as the system's passkey provider.

### Before you begin

| Platform | Requirement |
| --- | --- |
| Android | Android 14 or later, on a device with credential provider support |
| Windows | Windows 11 with support for third-party passkey providers, and Keyguard from the Microsoft Store or an MSIX package |

In desktop browsers, the [browser extension](/docs/browser-extension/#use-passkeys)
can answer passkey requests instead, without this registration.

## Register Keyguard

:::platform{android #android}
1. In Keyguard, open **Settings > Autofill**.
2. Select **Credential provider**. Android opens its passwords and passkeys
   settings.
3. Turn on **Keyguard**.

**Passkeys support** and **Passwords support**, in **Settings > Autofill**,
set which requests Keyguard answers. Both are on by default.
:::

:::platform{windows #windows}
1. In Keyguard, open **Settings > Autofill**.
2. Turn on **Passkeys**. Keyguard asks to let Windows store the websites and
   account names of your passkeys. Private keys stay in your vault.
3. Select **OK**. The switch reads "Registered. Enable Keyguard in your
   system's passkey settings."
4. Select **Open passkey settings**. Windows opens its passkey settings.
5. Turn on **Keyguard**. In Keyguard, the switch reads "Keyguard can save and
   use passkeys."
:::

## Create a passkey

1. On a website or in an app, start creating a passkey.
2. In the system prompt, select **Keyguard**.
3. If Keyguard is locked, unlock it.
4. Select the login to store the passkey in.
5. Select **Save to**. Keyguard adds the passkey to the login.

## Sign in with a passkey

1. On the website or in the app, choose to sign in with a passkey.
2. In the system prompt, select a passkey from Keyguard.
3. If Keyguard is locked, unlock it.

:::platform{android description="Use passkeys on a nearby computer."}
You can also use passkeys on a nearby computer without installing
Keyguard there. Open the vault menu and select **Use passkeys on another device**. Choose
**Use another device** in the computer's passkey prompt, scan its QR code in
Keyguard, select a passkey or choose where to save a new one, and verify your
identity. Both devices need internet access and Bluetooth. This flow supports sign-in,
passkey creation, and PRF.

You can also select **Scan QR code** above **Recents** in the vault.
Scan the code on your computer, check the relay and select **Continue**.
Use the camera for passkeys. A screenshot cannot start a passkey session.

Under **Relay server**, Google is the default. You can also
choose **Keyguard**, Apple (experimental), or **Custom**. Requests are encrypted
between the phone and computer. The relay can see connection times and IP addresses.

For a custom relay, enter the domain ID (256 to 65535) from your relay operator.
Check that the displayed hostname matches the operator's hostname, then select
**Save**. Both devices must be able to reach that hostname. A URL alone won't work.
To run your own relay, see
[Enable passkey tunnels](/docs/self-host-relay/#enable-passkey-tunnels).

Keyguard remembers your choice. To edit the ID, select **Custom** again. If the
connection fails, you can switch relays and scan a new QR code.
:::

## Verify

Open the login in Keyguard. The item shows the new passkey.
