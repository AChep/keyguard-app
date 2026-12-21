---
title: Browser extension
description: "Fill logins, one-time passwords, cards, identities, passkeys and public SSH and GPG keys from the Keyguard desktop app in Chrome, Edge, Firefox, Safari and other browsers."
section: autofill
type: feature
order: 70
platforms: [linux, macos, windows]
related: [agent-approvals, url-matching, blocked-uris, passkeys, cli]
---

The extension connects to Keyguard desktop with end-to-end encryption.

Confirmed browsers can fill matching logins while Keyguard is unlocked.
Keyguard asks for **Auth re-prompt** items, unmatched logins and fills in
another site's frame. See [Agent approvals](/docs/agent-approvals/#approval-window).

At HTTPS checkout, focus an empty card field or search the popup by name,
brand or last four digits. Valid cards need saved expiry dates. Select a
card and **Fill**. Check each destination, including the security code,
before approving. Submit the payment yourself.

On HTTPS pages, focus a contact or address field and choose an identity.
Approve each fill in Keyguard. Shipping and billing need separate approvals.
Only visible, empty fields outside frames qualify.

### Before you begin

- A running Keyguard desktop build that supports the extension. See
  [Limitations](#limitations).
- Google Chrome, Chromium, Microsoft Edge, Brave, Brave Origin or Vivaldi,
  based on Chromium 130+, or Firefox, LibreWolf, Waterfox, Zen Browser
  or Floorp based on Firefox 140+. Chrome, Edge and Brave also support
  Beta, Dev, Canary and Nightly.
- Safari 18.4 or later, on macOS.

## Set up the extension

1. In Keyguard, open **Settings > Autofill > Browser extension**.
2. Leave **Enable browser extension** on. Keyguard installs connectors for
   detected browsers, or all supported browsers on Windows.
3. Install the [extension](/download/#browser).
4. Unlock Keyguard. In the browser toolbar, select **Keyguard**, then **Pair**.
5. Compare the 6-digit codes. If they differ, select **Deny**. Otherwise,
   select **Keyguard shows this code** when prompted.
6. Check **Browser name** and select **Approve** in Keyguard.

Pair again after a vault reset or replacement. After resetting a key,
remove its pairings in Keyguard.

Browser or app restarts reset approvals. Select **Confirm** in the popup,
even while locked. Approve **Confirm a browser** only if the codes match.

Both apps choose the strongest shared connection. For post-quantum
verification, unlock Keyguard, select **Verify** and compare codes once
per method. For WebSocket, first select **Pair over WebSocket**.
Hover over the toolbar icon to check for **ML-DSA-87**.

Extension downgrades can disable both methods before verification.
Downgrading Keyguard after a pairing upgrade can disconnect all browsers.
Update both to reconnect.

:::platform[Flatpak]{linux #flatpak}
Flatpak detects only existing host connector folders. Create the folder
and restart Keyguard if needed. Use `~/.mozilla/native-messaging-hosts` for
Firefox, LibreWolf, Waterfox, Zen Browser and Floorp. Other browsers use
`NativeMessagingHosts` under `~/.config/<browser>`. For Flathub browsers,
replace `~` with `~/.var/app/<app ID>`, as in
`~/.var/app/org.mozilla.firefox/.mozilla/native-messaging-hosts`.

Prompts show "Unverified connector: Keyguard couldn’t check the program that
connected." because the sandbox hides the connector's process.
:::

:::platform[Safari]{macos #safari}
1. In Safari, open **Settings > Extensions**, then turn on **Keyguard**.
2. In Keyguard, while **Enable browser extension** is on, turn on
   **Connect over WebSocket**. Safari needs no connector.
3. Select **Pair over WebSocket**, then pair within 5 minutes as in steps 4–6.
4. Optional: in Safari, open **Settings > AutoFill**, then turn off
   **User names and passwords**. Safari's own AutoFill list otherwise opens
   over Keyguard's menu.
:::

## Fill a login

1. Focus a login field. Use the Keyguard icon if needed.
2. Select a login. If prompted, select **Approve**.

Typing filters suggestions by username, then item name. **Show all items**
restores loaded suggestions until you edit the username.

Down Arrow opens or enters the menu. Screen readers announce the shortcut.
Escape dismisses suggestions.

![The inline menu under an email field, with the selected login's details beside it](../../assets/screenshots/browser-extension-inline-menu.png)

In the popup, select a login, then **Fill**. Or press Ctrl+Shift+L
(Cmd+Shift+L on macOS). Customize shortcuts in your browser.

![The popup with the site's logins, the selected login's details and its actions](../../assets/screenshots/browser-extension-popup.png)

**Open** (Shift+Enter) opens the first linked website in a new tab without
filling. For another address, select its open icon under **Linked URIs**.

**Favorites** opens on new tabs and sites without suggestions. Select a
favorite or link count for more addresses. **Favorites on sign-in pages**
shows favorites above logins.

Matches precede **Suggested** logins whose name or username resembles the site.
**Last used** marks the login filled in this tab and origin within
5 minutes, else on this device. The shortcut prefers **Last used**
among matches. Without matches, it opens the menu.

HTTP pages match only HTTP logins ([URL matching](/docs/url-matching/)).
[Blocked URIs](/docs/blocked-uris/) prevent filling unless set to **Saving only**.
Keyguard skips hidden or transparent fields.

Select **Unlock** in the popup or **Unlock Keyguard** in the inline menu.

Set up an email alias provider in the [Generator](/docs/generator/#email-aliases).
On an HTTPS sign-up form, select **Create email alias** in an empty email field.
For 5 minutes in the same tab and origin, select **Use this alias again**
to confirm it. For other forms, select **Create email alias** in the
toolbar popup.

## Fill a one-time password

For 2 minutes, **Fill one-time password** and the shortcut reuse the login
filled in this tab and origin. Otherwise, the shortcut fills a single
matching code or opens the menu. Some sites submit immediately.

The popup offers **Copy one-time password**.

## Save a login

After a sign-in or sign-up, the extension asks "Save this login in
Keyguard?".

![The save bar on a page after sign-up, with Never for this site, Not now and Save](../../assets/screenshots/browser-extension-save-bar.png)

1. Select **Save**, or **New login** in the popup or inline menu. **Save login**
   shows a new login, or the matching one with the new password.
2. Check the fields, then select **Save**.

**Never for this site** adds the site to [Blocked URIs](/docs/blocked-uris/)
as **Saving only**.

## Use passkeys

Select a passkey in Keyguard's prompt or inline menu where supported.
To create one, choose a vault item. Confirm your identity unless the site
doesn't require it or you unlocked the vault for this request.

The browser handles a request itself when Keyguard isn't connected, the tab
is in the background, or it's for **Use another device**, a security
key or another site's frame.

## Manage paired browsers

**Settings > Autofill > Browser extension > Paired browsers** shows last use
and connection status. Select a browser to **Rename** or **Remove** it.
Removed browsers must pair again. Retry interrupted verification in the same browser.

## Review request history

**Settings > Autofill > Browser extension > Request log** lists requests,
browsers and results. Private windows leave no request or item usage history.

## Extension options

| Option | What it does | Default |
| --- | --- | --- |
| **Show the Keyguard icon in form fields** | Enables the inline menu | On |
| **Show autofill suggestions when a form field is in focus** | Shows matches in empty fields while unlocked | On for new installs, off on upgrade |
| **Filter suggestions as you type** | Filters by username at a fixed size | On |
| **Payment cards** | Lists cards in the menu and popup | On |
| **Identities** | Fills contact details and addresses | On |
| **Fill the password step** | Fills the password within 2 minutes of filling a username | On |
| **Fill the one-time password step** | Autofills one authenticator code on HTTPS | On |
| **Sign in after filling** | Selects sign-in or next after filling | Off |
| **Offer to save data** | Prompts after sign-in, sign-up or password changes | On |
| **Turn off browser password saving** | Suppresses browser save prompts with the `privacy` permission | Off |
| **Passkeys support** | Answers websites' passkey requests | On |
| **Connection** | **Browser connector** or **WebSocket** | Browser connector |

## Connector statuses

| Status | Meaning | Fix |
| --- | --- | --- |
| **Installed** | The browser starts this copy of Keyguard's connector. | None |
| **Not installed** | The browser has no connector. | Turn the switch on. |
| **Needs repair** | The connector points at another copy of Keyguard, or differs from the one Keyguard writes. | Follow the error under the list, then select **Retry**. |

While **Enable browser extension** is on, Keyguard repairs connectors at
startup and in its settings. It skips browsers you turned off and files it
didn't write.

Browsers that read one connector share a switch, such as Chrome and Brave on
macOS. On Windows, one switch covers every browser.

## Connection statuses

| Message | Cause | Fix |
| --- | --- | --- |
| "Connector not installed" | The browser has no connector. | Turn on **Enable browser extension**, or the browser's switch under **Browser connectors**. Then switch back to the browser. |
| "Keyguard isn’t running" | The app isn't running or closed the connection. | Open Keyguard. |
| "Browser extension is off" | **Enable browser extension** is off. | Turn on **Enable browser extension**. |
| "Connector needs an update" | The app or its connector is out of date. | Update Keyguard, then open it. |
| "Update the Keyguard extension" | The app no longer supports this extension. | Update the extension. |
| "Update the Keyguard app" | The app can't read its browser pairings. | Update the app, then select **Retry**. |
| "Browser pairing conflict" | Saved identities disagree. | Remove the pairing under [Manage paired browsers](#manage-paired-browsers), then **Retry** and pair again. |
| "Connector not verified" | Keyguard refused a connector it didn't bundle. | Restart Keyguard, which repairs its connectors. |
| "Too many browsers connected" | Keyguard serves at most 8 connector and 4 WebSocket connections. | Close another connection of the same kind, then select **Retry**. |
| "WebAssembly is blocked" | The browser blocks WebAssembly, which the extension needs for encryption. | In Chromium browsers, allow **JavaScript optimization** for the extension in site settings. In Firefox, set `javascript.options.wasm` to `true` in `about:config`. Then restart the browser. |

## Limitations

The menu extends beyond embedded frames, including scaled and rotated
frames. If it doesn’t fit, use the toolbar popup, except for public keys.

For explicitly marked fields, Keyguard can fill expiry on the merchant
page and the security code on a payment provider’s subdomain.

| Build or platform | Limitation |
| --- | --- |
| Mac App Store, native macOS app | No browser extension. Use the DMG build. |
| Microsoft Store, MSIX | Keep the `keyguard-browser-host.exe` app execution alias on. |
| Linux | Snap browsers can't start the connector. Turn on **Connect over WebSocket**, set the extension's **Connection** to **WebSocket**, then pair as in the Safari steps of [Set up the extension](#set-up-the-extension). |
| Safari | No **Connection** or **Turn off browser password saving** option. |

## Troubleshooting

### "Keyguard’s key changed"

Check which copy of Keyguard is running before selecting **Retry**.

After reinstalling Keyguard, select **Pair again** and compare codes.
Never pair after an unexplained key change.

### The popup still shows "Connector not installed" while the connector is on

The browser runs in a Snap sandbox.

Install the vendor's `.deb`, or the Flathub build except Vivaldi's. Then
restart Keyguard.

### A site shows no logins

No login's URL matches the page. Add the site to the login, or change its
match mode as in [URL matching](/docs/url-matching/).

If the popup reads "This site matches a blocked URI. Keyguard doesn’t fill
here.", remove the rule in [Blocked URIs](/docs/blocked-uris/).
