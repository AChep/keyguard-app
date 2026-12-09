---
title: Autofill
description: "Fill logins in other apps and browsers with Keyguard: turn it on, allow it in browsers, and adjust its options."
section: autofill
type: feature
order: 10
platforms: all
related: [url-matching, troubleshoot-autofill, passkey-provider, autofill-keyboard, totp]
---

Keyguard fills usernames and passwords in other apps and browsers. It suggests
the logins whose URLs match the app or website you're on. On desktop, the
[browser extension](/docs/browser-extension/) fills logins in browsers.

## Turn on autofill

:::platform{android #android}
1. In Keyguard, open **Settings > Autofill**.
2. Turn on **Autofill service**. Android opens its autofill settings.
3. Select **Keyguard**.
4. Confirm the choice. Back in Keyguard, **Autofill service** is on.

Chrome and some other browsers use their own autofill until you
allow a third-party service. Under **Autofill service**, Keyguard lists the
installed browsers that have this setting, marked **Enabled** or **Disabled**.

1. In **Settings > Autofill**, select a browser marked **Disabled**. The
   browser opens its autofill settings.
2. Choose to autofill using another service. In Chrome, select
   **Autofill using another service**.
3. Restart the browser.
:::

:::platform{linux macos windows #linux-macos-and-windows}
Set up the [browser extension](/docs/browser-extension/). It fills logins in
Chrome, Edge, Firefox, Safari and other browsers.
:::

## Verify

In another app or a browser, select a username field. Keyguard suggests
matching logins. On Android, they appear in the keyboard or under the field.

## Options

These options are in **Settings > Autofill**.

| Option | What it does | Default | Platforms |
| --- | --- | --- | --- |
| **Default match detection** | Sets how the URLs on your items match a website or app. See [URL matching](/docs/url-matching/). | Base domain | Android, Linux, macOS, Windows |
| **Inline suggestions** | Shows suggestions in compatible keyboards | On | Android 11 and later |
| **Manual selection** | Adds an option to search the vault next to the suggested items | On | Android |
| **Respect Autofill disabled flag** | Skips browser fields that have autofill turned off | Off | Android |
| **Auto-copy one-time passwords** | Copies the item's one-time password after you fill a login | On | Android, Linux, macOS, Windows |
| **Ask to save data** | Offers to update your vault after you fill in a form | On | Android |
| **Auto-save app or website info** | Adds the app or website to the item you fill | Off | Android |
| **Block autofill** | Turns off autofill for the URIs you list. See [Blocked URIs](/docs/blocked-uris/). | None blocked | Android, Linux, macOS, Windows |
| **Move to the next field after filling** | After the Keyguard keyboard fills a field with a Next action, moves to the next field | On | Android |
| **Switch back after filling the password** | Returns to your keyboard after the Keyguard keyboard fills the password, unless the item has a one-time password | On | Android |
