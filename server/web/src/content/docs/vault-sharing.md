---
title: Vault sharing
description: Fill a login from your phone in a trusted browser, choose which logins it can request and end access.
section: vault
type: feature
toc: true
order: 70
platforms: [android, ios]
related: [browser-extension, send-to-another-device, url-matching, blocked-uris, peer-to-peer/shared-collections, bitwarden/sends]
---

**Share with a browser** lets the Keyguard extension request a login from
your phone. You approve each fill without pairing the browser with Keyguard
desktop or syncing your vault to the computer.

- To copy fields or files without the extension, see
  [Send to another device](/docs/send-to-another-device/).
- To share a link to text or a file with someone else, see Bitwarden
  [Sends](/docs/bitwarden/sends/).
- To give someone ongoing access to items, see
  [Shared collections](/docs/peer-to-peer/shared-collections/).

### Before you begin

- Use a computer you trust. Install the [Keyguard extension](/download/#browser).
  For supported browsers, see [Browser extension](/docs/browser-extension/#before-you-begin).
- Open the HTTPS sign-in page in a regular browser tab.
- Keep both devices online and the vault unlocked on your phone. Allow
  Keyguard to use the camera.

:::caution
For login fills, scan only a QR code you opened in the Keyguard extension.
Never scan one from a website or message. Enter your app password only in
Keyguard on your phone.
:::

## Connect your phone

You have 2 minutes from the time the QR code appears to approve the first
fill.

1. In the browser toolbar, select **Keyguard > Use phone**.
2. If prompted, select **Show QR code**. The extension opens a new tab.
3. On your phone, open **Vault > More > Share with a browser**.
4. Select **Scan QR code** and scan the code in the extension tab.
5. In the extension tab, enter the six digits shown on your phone.
6. Select **Confirm**.
7. If the tab says "Code accepted", select **Yes, continue** on your phone.
   Keyguard shows **Ready for requests**.

If you started from **Scan QR code** in the vault, Keyguard shows an extra
check after the scan. Select **Continue** only if you opened **Use phone**
yourself.

Keep the sharing screen open while connected. The six digits confirm the
encrypted connection but can't prove who controls the browser or which
site it has open.

## Fill a login from your phone

1. Return to the sign-in tab.
2. In the Keyguard toolbar popup or the suggestions under a login field,
   select **Fill from phone**. If a panel opens, select **Fill from phone**
   again there. Keep the panel open while you approve the request.
3. On your phone, compare the site with the browser's address bar.
   If **Full address** appears, expand it to check the entire URL.
4. Check the requested fields. If the site or request looks wrong, select
   **Deny**. Otherwise, select a login.
5. Select **Fill once** at the bottom to fill the form and end access.
   For more than one request, follow [Allow more requests](#allow-more-requests) instead.
6. If **Auth re-prompt** is on, confirm with your app password or biometrics.
7. Check the filled fields in the browser and submit the form yourself.

**Suggested** logins can have a similar name or username even when their
saved URL doesn't match. Check the warning before using one.

## Allow more requests

For a site that asks for your username and password on separate pages,
you can keep the connection open between fills.

1. After choosing the first login, select **Allow requests for 5 minutes**.
2. Select any other logins the browser can request from the same account,
   or choose **Select all eligible logins in this account**.
3. Check the selected count and select **Approve and fill**.
4. For each later fill, select **Fill from phone** in the browser.
5. On your phone, check the site, choose a login and select **Approve and fill**.

You approve every fill. For **Auth re-prompt** logins, you also confirm
your identity each time.

New or edited logins stay out of the selection. To change the selection
or extend access, end access and connect again.

## End access

Select **End access** on your phone or in the extension. Closing the setup
tab leaves an active connection open. Locking the vault ends it.

Ending access stops new requests. It can't erase a password the computer
has received or sign you out of a website.

## Data shared during a fill

| Recipient | Data |
| --- | --- |
| Your phone | The full page address, including the path, query and fragment, and the requested field types. The extension sends these when you request a fill, even if you later deny it. |
| The extension | The approved username, password or both. It can't browse your vault or see your list of eligible logins. |
| Keyguard's relay | IP addresses, random connection and room identifiers, message sizes and timing. The relay forwards end-to-end encrypted messages without storing them. |

For one-time passwords, passkeys, cards and identities, see
[Browser extension](/docs/browser-extension/).

## Troubleshooting

### The connection expires before the first fill

The setup timer keeps running after you confirm the code. Each request
allows up to 60 seconds within the remaining time.
Open the sign-in page first, then select **New code** in the extension.

### "No matching logins"

Check the login's saved website and match mode in
[URL matching](/docs/url-matching/). Check [Blocked URIs](/docs/blocked-uris/)
for a rule that blocks the site.

Keyguard skips hidden accounts, archived or deleted items and items whose
collection hides passwords. During timed access, only the selected,
unchanged logins are available.

### "Could not fill this page"

Phone fills need a login form on the main HTTPS page in a regular tab.
If the form is in an embedded frame, open the sign-in page directly.
Keep the tab active and the address unchanged while you approve the fill.

### Switching apps ends access

Keep the sharing screen open on your phone while connected.

:::platform{android}
Once the **Sharing with another device** notification appears, you can switch
apps. Select the notification to return and review a request. Dismissing it
or selecting **Stop** ends sharing.
:::
