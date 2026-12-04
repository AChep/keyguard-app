# Vaultwarden

A Bitwarden-compatible server for testing Keyguard: [Vaultwarden](https://github.com/dani-garcia/vaultwarden)
in Docker, API only. Its database lives on a tmpfs, so it is in RAM and is gone when the container
stops. [`vaultwarden.env`](vaultwarden.env) holds the image pin and every server setting.
[`mtls/`](mtls/README.md) runs it behind a proxy that requires a client certificate.

## Quick start

```bash
server/bw/bw vaultwarden start  # http://127.0.0.1:8000
server/bw/bw register --email me@keyguard.test --password 'test password'
server/bw/bw seed --email me@keyguard.test --password 'test password'
# Keyguard: add a Bitwarden account, pick Custom (self-hosted), enter http://127.0.0.1:8000
server/bw/bw vaultwarden stop
```

The account commands are described in the [main README](../README.md).

## Commands

Run each as `server/bw/bw vaultwarden <command>`.

| Command  | Options                  | Effect                                                                     |
|----------|--------------------------|----------------------------------------------------------------------------|
| `run`    | server options           | Runs in the foreground. Ctrl+C stops it.                                   |
| `start`  | server options           | Runs in the background, waits up to 60 s for `GET /alive`, prints the URL. |
| `stop`   | `[--port N \| --all]`    | Removes a server. Without options, removes the only one.                   |
| `status` |                          | Lists servers and probes `/alive`. Exits 1 when none run.                  |
| `logs`   | `[--port N] [-f]`        | Prints the server log.                                                     |

Containers are named `keyguard-bw-<port>` and carry the `com.artemchep.keyguard.bw` label. Several
servers can run on different ports.

Server options for `run` and `start`:

| Option         | Default                   | Effect                                                           |
|----------------|---------------------------|------------------------------------------------------------------|
| `--port N`     | `8000`                    | Host port.                                                       |
| `--bind ADDR`  | `127.0.0.1`               | Host address. `0.0.0.0` lets an Android emulator use `10.0.2.2`. |
| `--domain URL` | `http://127.0.0.1:<port>` | Public base URL, passed as `DOMAIN`.                             |
| `--web-vault`  | off                       | Enables the web vault.                                           |
| `--env K=V`    |                           | Sets a server setting over `vaultwarden.env`. Repeatable.        |

For an Android emulator:

```bash
server/bw/bw vaultwarden start --bind 0.0.0.0 --domain http://10.0.2.2:8000
```

`--bind 0.0.0.0` also exposes the tokenless `/admin` API to your network.

## Requirements

- Docker: Docker Desktop, OrbStack, Colima or Podman. The script calls the `docker` CLI with its
  current context.
- `curl`, for `start` and `status`.

## Manual web vault

```bash
server/bw/bw vaultwarden start --web-vault
```

Open `http://127.0.0.1:8000/#/register` to create an account in a browser. `127.0.0.1` is a secure
context, so the web vault works over plain HTTP.

Without `--web-vault`, `GET /` returns 404. `/api`, `/identity` and `/notifications/hub` still work,
and `GET /alive` answers once the database is up.

## Settings

[`vaultwarden.env`](vaultwarden.env) explains each setting. `DOMAIN` is added at launch, because it
carries the host port. The container listens on port 80; the host port maps onto it.

## E2E tests

`integration/bitwardenE2eTest` uses Testcontainers. It starts the pinned image, reads
`vaultwarden.env`, picks a free host port, sets `DOMAIN` and waits for `GET /alive`. The suite
shares one server. A test that overrides settings, for example to lower a rate limit, starts its
own.

```bash
./gradlew :integration:bitwardenE2eTest:bitwardenE2eTest
```

The task first runs `docker version` and fails if the daemon does not answer. Testcontainers
pulls its `ryuk` cleanup sidecar from Docker Hub on the first run. CI disables it, because the
runner is ephemeral.

Testcontainers finds Docker Desktop on its own. Other runtimes need environment variables:

```bash
# OrbStack
export DOCKER_HOST="unix://$HOME/.orbstack/run/docker.sock"

# Colima
export DOCKER_HOST="unix://${HOME}/.colima/default/docker.sock"
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock

# Rootless Podman
export TESTCONTAINERS_RYUK_DISABLED=true
```

See the [Testcontainers docs](https://java.testcontainers.org/supported_docker_environment/) for
other setups.

## Bump the image

Edit `VAULTWARDEN_IMAGE` in `vaultwarden.env`. Get the digest for a tag:

```bash
docker buildx imagetools inspect ghcr.io/dani-garcia/vaultwarden:<tag>
```

Or read the `Docker-Content-Digest` header of a registry `HEAD` request for the manifest. Pin the
multi-arch index digest, not a per-platform one. It is the same on Docker Hub
(`docker.io/vaultwarden/server`).

## Limits

- No SMTP, so no email 2FA and no invite emails.
- Keyguard refuses PBKDF2 below 600000 iterations and Argon2id below 2 iterations or 16 MiB. The
  `register` defaults pass; a lower `--pbkdf2-iterations` does not.
- CI runs the suite on Linux only. GitHub macOS runners have no Docker.
- Vaultwarden is AGPL-3.0. This repo only runs the published image and does not vendor its code.
