---
title: Troubleshoot network connections
description: "Fix servers that Keyguard can't reach, and problems with the network proxy."
section: sync
type: troubleshooting
order: 50
platforms: all
related: [bitwarden/self-hosted, keepass, troubleshoot-peer-to-peer-sync]
---

These fixes apply to the connections to Bitwarden servers and to KeePass storage.

## Keyguard can't reach the server

Your network blocks the server or its hosting provider. In **Settings > Other >
Network proxy**, select **HTTP** or **SOCKS5**, then enter the proxy's host and
port, and a username and password if it needs them. A SOCKS5 proxy also resolves
the host names.

The proxy applies while Keyguard is unlocked. Before you unlock, Keyguard uses
the proxy settings of the device.

## Nothing connects after you set a proxy

Keyguard does not fall back to a direct connection when the proxy is down or
rejects the credentials. Check the host, port, username and password, or select
**System** to use the proxy settings of the device.

## "This page can't load through the network proxy"

On Android, the Duo page can't use a SOCKS5 proxy with a password, and older
WebView versions can't use a proxy at all. Use an HTTP proxy, or update Android
System WebView.

## Some connections don't use the proxy

The proxy covers the connections that Keyguard makes itself. These don't use it:

- connections before you unlock Keyguard;
- sign-in with SSO, and FIDO2 sign-in, which open your browser;
- direct connections between [linked devices](/docs/linked-devices/). The relay
  that they fall back to uses the proxy;
- the Wear OS app, which uses the proxy settings of the watch;
- the native macOS app, which has no proxy setting. Use the DMG build.

**Auto-discover server** is unavailable while a proxy is set, because the DNS
lookup would skip the proxy.
