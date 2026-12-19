# Autofill sites

Tests Keyguard's Android autofill on live login pages in real browsers. It does not run in CI: run
it when you want to know whether a change helped or hurt.

The runner (`scripts/run_autofill_sites.py`) opens each site in each browser, taps the username
field like a user, picks Keyguard's suggestion and reads the page to see what landed where. An agent
steps in only for cases the runner cannot bring to a login form. The skill
`.agents/skills/autofill-sites/` describes that loop for Codex and Claude.

## Rules

- Never submit a form on a live site. The runner only fills.
- The logins are fake: `kg-<site>@example.test` and a fixed password per site. Never add a real
  account.
- No captcha solving and no sign-in. Such a case is `BLOCKED`.
- Use the harness emulator, never one another session runs. Leave it alone during a `run`.
- Username-first sites (Google, Microsoft, Amazon, Apple): only the first page is tested. The
  second one needs a real account.

## Set up the emulator

Once per machine.

1. Create the AVD from the Google APIs image, not the Play Store one: it allows `adb root` and needs
   no Google account.

   ```sh
   sdkmanager --sdk_root="$ANDROID_HOME" 'system-images;android-36;google_apis;arm64-v8a'
   avdmanager create avd -n Keyguard_Autofill_Sites_API_36 \
     -k 'system-images;android-36;google_apis;arm64-v8a' -d pixel_7
   ```

   Set `hw.ramSize=4G` in the AVD's `config.ini`. Without `--sdk_root`, Homebrew's `sdkmanager`
   installs into its own folder, which the emulator does not read.
2. Boot it on a port of its own:
   `emulator -avd Keyguard_Autofill_Sites_API_36 -no-window -no-audio -port 5590`.
3. Sideload the browsers. Firefox: `archive.mozilla.org/pub/fenix/releases/`. Brave: its GitHub
   releases, `Bravearm64Universal.apk`. Chrome, Edge and Samsung Internet have no official APK: bring
   your own and check the signer with `apksigner verify --print-certs`. Current Chrome is split in
   two: install its `TrichromeLibrary` first.

   The image's own Chrome 133 gets no fill requests: it predates Chrome's third-party autofill
   setting, and Android does not allow compat mode for Chrome (see
   `settings get global autofill_compat_mode_allowed_packages`).
4. Open each browser once and finish its first run.
   - Chromium browsers: Settings, Autofill services, **Autofill using another service**. The
     browser restarts.
   - Firefox: Settings, **Remote debugging via USB** on; Settings, Translations, **Offer to
     translate when possible** off. Its sheet covers the page on sites in another language. After
     some launches it asks to be the default browser: tick "Don't ask again", then Cancel.
   - `adb shell locksettings set-pin 1111`: without a screen lock, sites that ask for passkeys
     open a sheet that asks to set one up.
   - `adb shell "echo '_ --disable-fre --no-default-browser-check --no-first-run' > /data/local/tmp/chrome-command-line"`
     skips the first run of Brave. Chrome 133 ignored it.
5. Clear the app (`adb shell pm clear com.artemchep.keyguard.debug`) if it is installed, then save a
   snapshot: `adb -s emulator-5590 emu avd snapshot save autofill-sites`.

Later boots start from the snapshot and discard what a run changes:

```sh
emulator -avd Keyguard_Autofill_Sites_API_36 -read-only -snapshot autofill-sites \
  -no-snapshot-save -no-window -no-audio -port 5590
adb -s emulator-5590 root
```

More instances on other ports run browsers in parallel. Every instance then needs `-read-only`,
the first one too.

## Run

```sh
./gradlew :androidApp:assembleNoneDebug
adb -s emulator-5590 install -r androidApp/build/outputs/apk/none/debug/androidApp-none-debug.apk
python3 scripts/run_autofill_sites.py --device emulator-5590 prepare
python3 scripts/run_autofill_sites.py --device emulator-5590 run --browsers brave,firefox
```

`prepare` picks Gboard, creates or unlocks the vault, adds one login per site of `sites.toml`,
turns off the vault's auto-lock and makes Keyguard the autofill service. Run it again after installing a build:
an update locks the vault. After changing the site list, clear the app first:
`adb shell pm clear com.artemchep.keyguard.debug`.

`run` takes every installed browser and every site unless `--browsers` or `--sites` narrow it. It
prints a verdict per case. Each run gets a folder in `build/autofill-sites/runs/`, named after its
start and device; `current` points at the latest. The folder keeps `run.json` (versions),
`results.json`, and per case `case.json` with screenshots.

## Verdicts

| Verdict | Meaning |
|---|---|
| `PASS` | The right values landed in the right fields |
| `PARTIAL` | Only some of the fields were filled |
| `NOT_FILLED` | A suggestion was offered, but picking it filled nothing |
| `WRONG_FIELD` | Keyguard filled fields the user cannot see or that are not part of the login |
| `WRONG_ENTRY` | Another site's login was filled |
| `FALSE_POSITIVE` | A negative case got a suggestion: the field is not a login |
| `NO_MATCH` | Keyguard saw the form but matched no vault entry |
| `NO_DATASET` | Keyguard got the request but offered nothing; `detail` has its reason |
| `NO_REQUEST` | Keyguard never got a fill request |
| `NO_SUGGESTION_UI` | Keyguard answered, but its suggestion was not the keyboard's first |
| `NO_KEYBOARD` | Keyboard mode: Keyguard's keyboard did not show its panel |
| `SITE_UNKNOWN` | Keyboard mode: the keyboard could not tell the page's website |
| `NO_FORM` | No login form on screen: an agent must navigate |
| `BLOCKED` | No form: a captcha, a bot wall, or a site this network cannot reach |
| `HARNESS_ERROR` | The harness failed, such as a tap that missed; fix it, not the verdict |

`NO_REQUEST` can be the browser's doing: see [Known limits](#known-limits). A negative case passes
when Keyguard offers nothing. A page can copy the filled values into hidden twins of its form; when
Keyguard filled no more fields than the visible ones, that is a `PASS` with a note.

`report [run folder]` prints a run's verdict counts and a line per case that did not pass. It needs
no device.

## How a case runs

1. Stops the browsers, clears the log and opens the site. Chromium browsers reuse one tab and
   frozen tabs are closed; Firefox's restored tabs are deleted first (`session_state` in
   `browsers.toml`, needs root).
2. Replays the site's saved `steps`, such as a tap on "Log in" that opens the form.
3. Waits for a stable form and picks the username field: by `autocomplete`, then by name or id,
   then the text field before the password. A site's `field` overrides the choice. Without a form,
   the page's text decides between `BLOCKED` and `NO_FORM`; `case.json` keeps its start.
4. Presses back while a sheet covers the page (a passkey prompt, an offer to translate) and lists
   the sheets in `overlays`. Closes the keyboard, then taps the field. The tap is placed from the
   page's accessibility root (Chrome, Firefox) or the browser's `top_bar` (Brave); a field that
   ends up unfocused is a missed tap.
5. Reads Keyguard's decision: debug builds log one JSON line per fill request under the logcat tag
   `KeyguardAutofillProbe`.
6. Taps the first inline suggestion on the keyboard and reads the page's fields. Chromium pages are
   read over DevTools, Firefox pages over its remote debugging socket. Neither sets
   `navigator.webdriver`. When nothing was filled, taps the field once more and tries again:
   `first_focus` in `case.json` says `missed`, and `report` counts how often.

## Repeat a case

A problem that shows in a few percent of cases needs many runs of one case. The site `local-login`
is a page of the harness's own (`fixtures/`), served to the device at `127.0.0.1:8732`: it has no
scripts of its own, so a result there is not a site's doing.

```sh
python3 scripts/run_autofill_sites.py --device emulator-5590 run --browsers brave \
  --sites local-login --repeat 150 --evidence
```

- `--evidence` keeps, per case, the system's autofill log in `logcat.txt`, `dumpsys autofill` right
  after the tap, and screenshots 0.5 to 3 s after it. `timeline <case folder>` prints the system's
  fill steps, in milliseconds from the fill request.
- `--fill-delay <ms>` holds every answer of the debug app back, to test how timing matters.
  Keyguard answers a request for keyboard suggestions no sooner than 500 ms after it came, so a
  shorter delay changes nothing there. Without that wait, Gboard dropped about 1 in 25 answers.
- `--settle <s>` sets how long a case waits for the suggestion after a tap, and for the fill
  after picking it; 3 s by default. On a busy machine a slow suggestion looks like a missing one:
  raise it before you count misses.
- `use-service control` makes `integration/autofillControlService` the autofill service: it
  answers at once with one fixed login for `local-login`, and logs the same probe line. If a
  problem shows with it too, it is not Keyguard's. `use-service keyguard` switches back.

## Keyboard mode

`run --keyboard` fills with Keyguard's own keyboard instead of the autofill suggestion. Each
case picks the keyboard (`ime set`), taps the field, and reads the keyboard's panel from a dump
of every window (`uiautomator dump --windows`); the panel's test tags (`kb:state:<state>`,
`kb:item:<n>`, `kb:fill:<key>`, `kb:fields`, `kb:field:<field>`) are its resource ids. It selects
the site's item, taps Username, then Password on the password field, and judges the fields as
an autofill case does. The autofill service stays Keyguard's: the keyboard learns the page's
website from the browser's fill requests.

- A panel that lists no items maps to a verdict: no items is `NO_MATCH`, an unknown website
  `SITE_UNKNOWN`, a locked vault `HARNESS_ERROR`.
- The site `local-otp` (`fixtures/otp.html`) holds a code split into six boxes, and runs in
  keyboard mode only (`modes` in `sites.toml`). Its login has one-time codes; the case types the
  code digit by digit from the Fields view and checks the boxes against the current code.
- Negative cases do not run: the user picks the keyboard, so its offer on such a field is no
  false positive.
- A fill that ends with the password switches back to the previous keyboard, so every case
  picks Keyguard's keyboard again. `use-keyboard keyguard|gboard` picks one by hand.

```sh
python3 scripts/run_autofill_sites.py --device emulator-5590 run --keyboard \
  --browsers brave,chrome,firefox --sites local-login,local-otp,github
```

## Commands for agents

All but `report` and `timeline` take `--device <serial>`. `observe` saves a screenshot and prints
the screen's elements, numbered for `tap <n>`.

| Command | Does |
|---|---|
| `observe [--no-screenshot]` | Screenshot and numbered element list |
| `tap <n>` or `tap <x>,<y>` | Taps an element of the last `observe`, or a point |
| `type <text>`, `key <name>`, `scroll up\|down` | Types ASCII text, presses `back`, `enter`, `tab`; scrolls |
| `open <browser> <url>`, `open-site <browser> <id>` | Opens a page |
| `fields <browser> [--json]` | The page's text fields and their values |
| `tap-field <browser> <n>` | Taps field `n` of `fields` |
| `tap-text <browser> <text>` | Taps the page element labelled `text`, as a saved step does |
| `probe [--clear]` | Keyguard's fill decisions since the log was cleared |
| `autofill-state` | `dumpsys autofill` |
| `calibrate <browser>` | Checks the tap placement with a test tap; the page sees it |
| `evaluate <browser> <js>` | Runs a JavaScript expression in the page, prints the result |
| `use-service keyguard\|control` | Picks the autofill service |
| `use-keyboard keyguard\|gboard` | Picks the keyboard |
| `timeline <case folder>` | The system's fill steps of an evidence case |

## Known limits

- Firefox sends no fill request for a form without a password field, as on username-first pages,
  or with its fields in shadow DOM, as on Reddit.
- Firefox passes hidden fields to the autofill service, Chromium mostly does not. Username-first
  pages often hold a hidden password field for password managers; Keyguard fills it in Firefox:
  `WRONG_FIELD`.
- Brave keeps the page out of the accessibility tree: `observe` shows its toolbar only. Use
  `fields` and `tap-field`.
- Keyboard suggestions are not in the accessibility tree. The runner taps the first one by its place
  on the keyboard, measured on the snapshot's Gboard.
- Fields in cross-origin frames are not read, so a form inside one, like Apple's, is `NO_FORM`.
- Sites answer in the language of the machine's IP address, and some cannot be reached from some
  networks: `BLOCKED`.

## Add a site

Add a `[[site]]` to `sites.toml`; its header explains the keys. Give `vault_urls` the origin a real
save would record: the page the form is on, which can differ from the site's own domain.
Wikipedia's form is on `auth.wikimedia.org`. Then clear the app and run `prepare` again: the vault
holds one login per site.

When the form only shows after a tap, find the tap with `observe` and `tap-text`, then save it as
`steps`, so later runs need no agent.
