# Bitwarden test servers

Bitwarden servers in Docker for testing Keyguard, and account commands that work against any of
them. [`bw`](bw) is the single entry point.

| Server                                    | Use it for                                                                             |
|-------------------------------------------|----------------------------------------------------------------------------------------|
| [Vaultwarden](vaultwarden/README.md)      | Fast, API only, in RAM. The E2E tests, seeding accounts, an Android emulator, mTLS.   |
| [Bitwarden Lite](lite/README.md)          | The official server and web vault. Checks against the official clients, such as account encryption v2. |

```bash
server/bw/bw vaultwarden start   # http://127.0.0.1:8000
server/bw/bw lite start          # https://localhost:8001
```

## Account commands

Account commands create and seed accounts with Keyguard's own client and crypto, through the CLI
in `integration/bitwardenE2eTest`.

| Command    | Options                                                                                            | Effect                                                                   |
|------------|----------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------|
| `register` | `--email E --password P [--name N] [--argon2] [--pbkdf2-iterations N]`                             | Creates an account. PBKDF2 with 600000 iterations by default.            |
| `seed`     | `--email E --password P [--folders N] [--logins N] [--notes N] [--attachment] [--send text\|file]` | Adds folders, logins and notes, and optionally an attachment and a Send. |
| `totp`     | `--email E --password P`                                                                           | Turns on authenticator 2FA and prints the secret.                        |
| `code`     | `--secret S`                                                                                       | Prints the current TOTP code. Needs no server.                           |
| `org`      | `--email E --password P --name N [--member EMAIL]`                                                 | Creates an organization. `--member` adds another account to it.          |
| `send`     | `--email E --password P --text T [--password-protect P]`                                           | Creates a text Send.                                                     |
| `attach`   | `--email E --password P --cipher ID --file PATH`                                                   | Uploads a file as an attachment to an item.                              |

All except `code` take `--server URL`. Without it, `bw` uses the only running Vaultwarden server.
All take `--json`.

They print human-readable lines, then one JSON object as the last line of stdout. `--json` prints
only the JSON line. Keyguard's own request log goes to stderr. The first command compiles Keyguard
and takes minutes, so it needs a JDK. A failed command exits non-zero.
