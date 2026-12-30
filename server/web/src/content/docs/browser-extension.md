---
title: Browser extension
description: "Fill logins from your phone or desktop in Chrome, Edge, Firefox and Safari, plus codes, cards, identities, passkeys and public SSH and GPG keys from desktop."
section: autofill
type: feature
order: 70
platforms: [linux, macos, windows]
related: [agent-approvals, url-matching, blocked-uris, passkeys, cli]
---

Fills are end-to-end encrypted. **Use phone** connects through Keyguard’s
relay without desktop pairing.

Confirmed browsers fill matching logins from unlocked Keyguard desktop.
**Auth re-prompt** items, unmatched logins and cross-site frames need
approval. See [Agent approvals](/docs/agent-approvals/#approval-window).

At HTTPS checkout, focus an empty card field or search by name, brand or
last four digits. Choose **Fill** for a valid card with a saved expiry date.
Check destinations, including the security code, before approving. Submit
payment yourself.

On HTTPS, choose an identity for visible, empty contact or address fields
outside frames. Approve each fill, including shipping and billing separately.

### Before you begin

- For desktop pairing, see [Limitations](#limitations).
- Chromium 130+ (Chrome, Edge, Brave, Brave Origin, Vivaldi) or Firefox 140+
  (including LibreWolf, Waterfox, Zen Browser and Floorp). Chrome, Edge and
  Brave pre-release channels work too.
- Safari 18.4+ on macOS.

## Set up the extension

Select **Use phone**, then **Show QR code** if prompted. Use **Scan QR code**
on your phone to scan a trusted computer’s extension tab. Enter the six
digits there and confirm on your phone.

1. On desktop, open **Settings > Autofill > Browser extension**.
2. Keep **Enable browser extension** on. Keyguard installs connectors for
   detected browsers (all supported browsers on Windows).
3. Install the [extension](/download/#browser).
4. Unlock Keyguard. In the browser toolbar, select **Keyguard**, then **Pair**.
5. Compare the 6-digit codes. If they differ, select **Deny**. Otherwise,
   select **Keyguard shows this code** when prompted.
6. Check **Browser name** and select **Approve** in Keyguard.

For WebSocket, select **Connection > WebSocket** in the extension popup
or options (automatic in Safari). In Keyguard, enable **Connect over WebSocket**,
select **Pair over WebSocket**, then complete steps 4–6 within 5 minutes.

Pair again after resetting or replacing the vault. Remove pairings after
resetting a key.

After restarts, select **Confirm** even while locked.
Approve **Confirm a browser** only for matching codes.

For post-quantum verification, unlock Keyguard, select **Verify** and
compare codes once per method. For WebSocket, select **Pair over WebSocket** first.
Check the tooltip for **ML-DSA-87**.

Extension downgrades can disable both methods before verification. App
downgrades after verification can disconnect all browsers. Update both.

:::platform[Flatpak]{linux #flatpak}
Flatpak detects only existing host connector folders. Create the folder
and restart Keyguard if needed. Use `~/.mozilla/native-messaging-hosts` for
Firefox, LibreWolf, Waterfox, Zen Browser and Floorp. Other browsers use
`NativeMessagingHosts` under `~/.config/<browser>`. For Flathub browsers,
replace `~` with `~/.var/app/<app ID>`, as in
`~/.var/app/org.mozilla.firefox/.mozilla/native-messaging-hosts`.

The sandbox hides the connector process. Prompts show "Unverified connector:
Keyguard couldn’t check the program that connected."
:::

:::platform[Safari]{macos #safari}
1. Enable **Keyguard** under **Settings > Extensions**.
2. For desktop pairing, follow the WebSocket steps above.
3. To prevent overlapping menus, turn off **Settings > AutoFill > User names
   and passwords** in Safari.
:::

## Fill a login

Choose **Fill from phone** on an HTTPS form. Your phone receives the full
address, including query and fragment. Check it and any warning before
approving. See [URL matching](/docs/url-matching/).

Choose **Fill once** or allow requests for five minutes. Approve each fill.
For **Auth re-prompt** logins, confirm separately with your app password or biometrics.

**End access** cannot erase filled passwords.

On desktop, focus a login field or select its Keyguard icon. Choose a
login and **Approve** if prompted. Typing filters by username, then name.
**Show all items** restores loaded suggestions until you edit the username.

Down Arrow opens or enters suggestions. Screen readers announce the shortcut.
Escape dismisses them.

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

Select **Unlock** (popup) or **Unlock Keyguard** (inline menu).

Set up an email alias provider in the [Generator](/docs/generator/#email-aliases).
On an HTTPS sign-up form, select **Create email alias** in an empty email field.
For 5 minutes, **Use this alias again** confirms it in the same tab and
origin. For other forms, select **Create email alias** in the popup.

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
| **Needs repair** | The connector changed or points to another Keyguard installation. | Follow the instructions and select **Retry**. |

When enabled, Keyguard repairs connectors at startup and in settings.
It skips disabled browsers and files it didn't write.

Browsers sharing a connector share a switch (Chrome and Brave on macOS,
all browsers on Windows).

## Connection statuses

For bug reports, open **Error details** and select **Copy details**.

| Message | Cause | Fix |
| --- | --- | --- |
| "Connector not installed" | No connector. | Check **Enable browser extension** and **Browser connectors**. |
| "Can’t connect to Keyguard" | Connection failed or closed. | Open Keyguard and retry. |
| "Can’t reach Keyguard" | WebSocket unavailable. | Enable **Connect over WebSocket** in Keyguard. |
| "Can’t access pairing data" | Browser storage unavailable. | Check storage permissions and disk space. |
| "Encryption couldn’t start" | Encryption module unavailable. | Restart the browser. |
| "Secure connection failed" | Connection setup failed. | Update both app and extension. |
| "Secure connection timed out" | Setup took too long. | Restart the desktop app. |
| "Browser extension is off" | Integration disabled. | Turn on **Enable browser extension**. |
| "Connector needs an update" | Outdated app or connector. | Update and reopen Keyguard. |
| "Update the Keyguard extension" | Unsupported extension version. | Update the extension. |
| "Update the Keyguard app" | The app can't read its browser pairings. | Update the app, then select **Retry**. |
| "Browser pairing conflict" | Saved identities disagree. | Remove the pairing under [Manage paired browsers](#manage-paired-browsers), then **Retry** and pair again. |
| "Connector not verified" | Keyguard refused a connector it didn't bundle. | Restart Keyguard, which repairs its connectors. |
| "Too many browsers connected" | Limit of 8 connector or 4 WebSocket connections. | Close another connection of that kind and retry. |
| "WebAssembly is blocked" | Encryption requires WebAssembly. | In Chromium, allow **JavaScript optimization** for the extension in site settings. In Firefox, set `javascript.options.wasm` to `true` in `about:config`. Restart the browser. |

## Limitations

The menu extends beyond embedded frames, including scaled and rotated
frames. If it doesn’t fit, use the toolbar popup, except for public keys.

For explicitly marked fields, Keyguard can fill expiry on the merchant
page and the security code on a payment provider’s subdomain.

| Build or platform | Limitation |
| --- | --- |
| Mac App Store, native macOS app | No browser extension. Use the DMG build. |
| Microsoft Store, MSIX | Keep the `keyguard-browser-host.exe` app execution alias on. If Firefox can't start it, use WebSocket. |
| Linux | Snap browsers need WebSocket. See [Set up the extension](#set-up-the-extension). |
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
