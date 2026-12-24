---
title: Self-host a relay server
description: Run a private Keyguard relay and a TURN server with Docker Compose to sync app settings between linked devices.
section: accounts
type: how-to
order: 80
platforms: all
related: [linked-devices, passkey-provider]
---

To sync app settings between [Linked devices](/docs/linked-devices/), run the
[Keyguard relay](https://github.com/AChep/keyguard-app/pkgs/container/keyguard-relay)
and coturn on one server.

### Before you begin

- A Linux host with Docker Compose 2.23.1 or later, OpenSSL and curl.
- A domain pointing to the host's public IP address. Replace
  `relay.example.com` with your domain throughout.
- A TLS reverse proxy on the same host. The example uses Caddy.

Allow these incoming connections through your firewall.

| Port | Protocol | Service |
| --- | --- | --- |
| 443 | TCP | HTTPS and WebSockets |
| 3478 | UDP | STUN and TURN |
| 49152–49999 | UDP | TURN relay traffic |

## Configure the relay

1. Download [compose.yaml](/relay/compose.yaml) into a new directory.

   ```sh
   mkdir keyguard-relay && cd keyguard-relay
   curl -fsSLO https://keyguard.dev/relay/compose.yaml
   ```

2. Create a private `.env` file alongside `compose.yaml`. For each placeholder,
   run this command once and paste the result in its place.

   ```sh
   openssl rand -hex 32
   ```

   ```sh
   RELAY_TOKEN=<ACCESS_TOKEN>
   TURN_SECRET=<TURN_SECRET>
   TURN_REALM=relay.example.com
   STUN_URLS=stun:relay.example.com:3478
   TURN_URLS=turn:relay.example.com:3478?transport=udp
   ```

Keep `TURN_SECRET` on the server. An empty `RELAY_TOKEN` lets anyone use
the relay for sync.

| Optional setting in `.env` | When to use it |
| --- | --- |
| `TURN_EXTERNAL_IP=<PUBLIC_IP>` | The host is behind one-to-one NAT. |
| `RELAY_MAILBOX_DIR=` | Turn off relay storage. |

## Start the services

1. Create the network and trust its gateway for per-client rate limits.

   ```sh
   docker compose create
   docker network inspect keyguard-relay_default \
     --format 'TRUST_PROXY={{(index .IPAM.Config 0).Gateway}}' >> .env
   ```

2. Start the relay and coturn. Repeat this command after changing `.env`.

   ```sh
   docker compose up -d
   ```

3. Add this site to your Caddyfile, then reload Caddy.

   ```text
   relay.example.com {
       @sync path /healthz /v1/*
       reverse_proxy @sync 127.0.0.1:7400
   }
   ```

Keep query strings out of proxy logs. They can contain access tokens.
For other proxies, see [Reverse proxy and TLS](https://github.com/AChep/keyguard-app/blob/master/server/relay/README.md#reverse-proxy-and-tls).

## Connect your devices

1. Check the relay over HTTPS. Expect `{"status":"ok"}`.

   ```sh
   curl -fsS https://relay.example.com/healthz
   ```

2. On each device, follow [Use your own relay](/docs/linked-devices/#use-your-own-relay)
   with these values.

   | Field | Value |
   | --- | --- |
   | **Relay URL** | `wss://relay.example.com` |
   | **Access token** | The value of `RELAY_TOKEN` |
   | **ICE servers URL** | Leave empty |

3. [Link a device](/docs/linked-devices/#link-a-device). Each device appears
   in the other's **Other devices** list.

## Enable passkey tunnels

This optional service lets an Android phone answer passkey requests from a
nearby computer. **You must own the domain Keyguard generates for your relay.**

After you scan the QR code, Keyguard sends the **Domain ID** to the computer
over Bluetooth. The [FIDO protocol](https://fidoalliance.org/specs/fido-v2.2-ps-20250714/fido-client-to-authenticator-protocol-v2.2-ps-20250714.html#hybrid-qr-initiated)
reserves only two bytes to identify the relay. Both devices derive the same
hostname from that number and connect to it over the internet.

### Generate and register a domain

Each ID generates a fixed hostname. You can't assign an ID to your existing
sync hostname, such as `relay.example.com`.

1. On Android, open the vault menu and select
   **Use passkeys on another device > Relay server > Custom**.
2. In **Domain ID**, enter any number from 256 to 65535. Keyguard immediately
   shows the generated name under **Relay hostname**.
3. At a domain registrar, check whether the part after `cable.` is available.
   If someone else owns it, enter another ID to generate a different name.
4. Register the domain unless you already own it.

For example, ID `266` generates `cable.wufkweyy3uaxb.com`. You would need
to own `wufkweyy3uaxb.com` and create the `cable` subdomain in DNS.

### Connect the hostname to your relay

:::caution
Anyone who can reach the tunnels can use them, even with `RELAY_TOKEN` set.
Keep tunnel IDs out of proxy logs by excluding request paths.
:::

1. In your domain's DNS settings, create a CNAME record named `cable`
   pointing to your proxy, such as `relay.example.com`.
2. Add the full **Relay hostname** to your Caddyfile and reload Caddy.

   ```text
   <DISPLAYED_HOSTNAME> {
       reverse_proxy /cable/* 127.0.0.1:7400
   }
   ```

3. Add `RELAY_CABLE_ENABLED=true` to `.env` and run the start command again.
4. In Keyguard, select **Save** and test with a fresh QR code.
   See [Sign in with a passkey](/docs/passkey-provider/#sign-in-with-a-passkey).
