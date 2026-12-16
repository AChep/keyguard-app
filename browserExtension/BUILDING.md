# Building the Keyguard browser extension

This directory is part of the [Keyguard repository](https://github.com/AChep/keyguard-app).
The build also reads, from outside it:

- [The shared browser package](../browserShared/README.md) for the Noise client,
  protobuf bindings and third-party notices.
- The root pnpm workspace and lockfile.
- `../util/crypto`: the Rust crypto, compiled to WebAssembly with Emscripten.
  The extension uses the build with Noise and browser identity. The `keyguard-crypto-wasm`
  dependency links to its output, `../util/crypto/build/wasm/npm-noise`.
- `../gradle/libs.versions.toml`: the extension's version, `appVersionName`.
- The app's strings in `../common`, from which `pnpm generate` makes `_locales`.
- The email alias provider logos in `../common/src/commonMain/composeResources/drawable-xhdpi`.

So build from a full checkout or a tag's source archive.

## Prerequisites

- A JDK, 17 or newer, to start Gradle. Gradle downloads the JetBrains Runtime 21
  it runs on, see `gradle/gradle-daemon-jvm.properties`.
- Rust through rustup: `util/crypto/rust-toolchain.toml` selects the toolchain.
- libclang, for the bindings of AWS-LC: `libclang-dev` on Ubuntu.
- A C compiler for the Rust build scripts: `build-essential` on Ubuntu.
- Python 3.10 or newer, for Emscripten. Gradle installs Emscripten 4.0.23 into
  `~/.gradle/keyguard/emsdk/` on the first build.
- Node.js and pnpm: the versions in `engines` and `packageManager` of
  the root `package.json`. `.nvmrc` pins the Node.js version of CI.
- cargo-about 0.9.1, which lists the licenses of the Rust crates for
  `THIRD_PARTY_NOTICES.txt`:
  `cargo install --locked cargo-about --version 0.9.1 --features cli`.

No Android SDK, `local.properties` or `google-services.json`: Gradle configures
the Android modules without them, and the tasks below don't use them.

CI (`.github/workflows/check_browser_extension.yml`) runs the steps below on Ubuntu
24.04.

## Build

From the root of a clean checkout:

```sh
(cd util/crypto && rustup target add wasm32-unknown-emscripten)
./gradlew :util:crypto:buildNativeCryptoWasmNoise

pnpm --filter 'keyguard-browser-extension...' install --frozen-lockfile
cd browserExtension
pnpm generate
pnpm zip          # .output/keyguard-<version>-chrome.zip
pnpm zip:firefox  # .output/keyguard-<version>-firefox.zip
```

`pnpm build` and `pnpm build:firefox` write the unpacked extension to
`.output/chrome-mv3/` and `.output/firefox-mv3/`. `pnpm build:safari` writes
`.output/safari-mv3/`. Safari 18.4 can load it as a temporary extension, but
the clipboard and the popover need the app extension below.

All builds include [temporary phone access](protocol/temporary-vault-access.md).
In a regular window, select **Use phone** in the toolbar popup or suggestions.
Select **Show QR code** if prompted. In Keyguard on Android or iOS, choose
**Scan QR code** in the vault. Use synthetic test logins. Desktop
pairing is optional for this flow, including in Safari.

After building all three release packages above, check the packaged pages
in Chromium, Firefox and WebKit. The tests use simulated extension ports,
an expired QR code and local files. They do not contact the relay.

```sh
pnpm exec playwright install chromium firefox webkit
pnpm build:dev
pnpm exec wxt build -b firefox --mode development
pnpm exec wxt build -b safari --mode development
pnpm test:phone
```

The [website](../server/web/CONTRIBUTING.md) builds the static receiver separately.
Both clients import the shared package through their own entry points.

### Safari

`safari/` packages `.output/safari-mv3/` as an app extension,
`KeyguardSafari.appex`: an XcodeGen project, the Swift handler of
`runtime.sendNativeMessage`, and a stub host app for runs from Xcode. It needs
macOS, Xcode and XcodeGen (`brew install xcodegen`).

```sh
pnpm build:safari
safari/build-appex.sh [--web-extension <dir>] <output dir> [<codesign identity>]
```

Without an identity, the script signs the appex ad hoc. Safari loads it only
with Develop > Developer Settings > Allow unsigned extensions. To run it from
Xcode, run `../xcode/scripts/generate-projects.sh`, then the
`KeyguardSafariHost` scheme of `safari/KeyguardSafari.xcodeproj`.

On macOS, the desktop app's packaging tasks, such as
`./gradlew :desktopApp:createDistributable`, run `pnpm build:safari` and the
script, and embed the appex in `Keyguard.app/Contents/PlugIns/`. A DEV build,
without `buildkonfig.flavor=release`, packages the development build,
`.output/safari-mv3-dev/`, which dials the DEV app's port. They sign it
with the app's `cert_identity`, or ad hoc. The release ships it in the
Developer ID-signed, notarized DMG: Safari 18.4 and newer run such extensions
outside the App Store. `-Pkeyguard.safariExtension=false` skips the appex.

## Release

The extension's version is the app's `appVersionName`, and the stores refuse a
version they already have. Several release tags can share one
`appVersionName`: bump it before you tag a release that changes the extension.

A release tag builds both zips in `.github/workflows/new_tag_release.yaml`. They
are artifacts of the workflow run, `app-browser-extension`, for 90 days, and not
files of the GitHub release. The release's jobs submit the Firefox zip to
Firefox Add-ons, and the Chromium zip to the Chrome Web Store and Edge Add-ons.

The release's `deploy-firefox-add-ons` job submits the Firefox zip and the tag's
source archive to Firefox Add-ons (AMO) for review, with the reviewer notes in
`amo-metadata.json`. Like the other stores' jobs, it runs once `dist` has
published the GitHub release, when the `amo` environment has the API key. It
skips a version that AMO already has, listed or not. If it fails, re-run the
job. The job needs the add-on's listing on AMO: create it with the first
version by hand.

The job attaches the source archive after it creates the version. If that step
fails, a re-run skips the version, which AMO then has: attach the tag's source
archive to that version by hand, in the Developer Hub.

`version` in `amo-metadata.json` holds fields of the new version, see
[Version Create](https://mozilla.github.io/addons-server/topics/api/addons.html#version-create).
Other top-level fields edit the add-on's listing on every submission.

To set it up:

1. On AMO, open Developer Hub > Tools > Manage API Keys
   (<https://addons.mozilla.org/developers/addon/api/key/>) and generate
   credentials.
2. In the repository's settings, create the environment `amo` with the secrets
   `AMO_JWT_ISSUER` (the JWT issuer) and `AMO_JWT_SECRET` (the JWT secret).
   Optionally, add required reviewers to approve each submission. If the
   environment limits deployment branches and tags, allow the tags `r*`, and
   the branch you run the check from.
3. Create the add-on's listing on AMO and upload its first version by hand,
   with the source archive. The check below fails until the listing exists.
4. Run the "Check AMO credentials" workflow,
   `.github/workflows/check_amo_credentials.yml`, from the Actions tab. It
   looks up the next version with the key and dry-runs the submission. It
   uploads nothing.

### Source code for Firefox Add-ons

AMO asks for the source of the bundled code: the source archive of the
release's tag, the GitHub release's "Source code (zip)".
`deploy-firefox-add-ons` makes it with:

```sh
git archive --format=zip -o keyguard-<tag>-source.zip <tag>
```

AMO's reviewers build on Ubuntu 24.04 for ARM64, with Node.js 24.14 and npm.
The release zips are built on Ubuntu 24.04 for x86-64: build there. The build
also needs:

- Node.js 24.16 or newer, for example `nvm install 24.16.0`;
- pnpm 12.18: `corepack enable`, or `npm install -g pnpm@12.18.0`;
- `sudo apt-get install build-essential openjdk-21-jdk-headless python3 libclang-dev`;
- Rust through [rustup](https://rustup.rs);
- cargo-about: `cargo install --locked cargo-about --version 0.9.1 --features cli`.

From the root of the archive:

```sh
(cd util/crypto && rustup target add wasm32-unknown-emscripten)
./gradlew :util:crypto:buildNativeCryptoWasmNoise

pnpm --filter 'keyguard-browser-extension...' install --frozen-lockfile
cd browserExtension
pnpm generate
pnpm zip:firefox  # .output/keyguard-<version>-firefox.zip
```

### Chrome Web Store

The release's `deploy-chrome-web-store` job uploads the Chromium zip to the
Chrome Web Store and submits it for review. The store publishes the version
once it's approved. Like the AMO job, it runs once `dist` has published the
GitHub release, when the `chrome-web-store` environment has the service account
and the publisher ID. It skips a version that the store has in review, staged
or published. If it fails, re-run the job.

While an older version is in review or staged, the job skips the version with a
warning. Once the review ends, or after you publish or cancel the staged version
in the Developer Dashboard, re-run the job.

With verified CRX uploads on, the store takes only a CRX signed with your key.
If `CWS_CRX_PRIVATE_KEY` is set, the job signs the zip into a CRX with
`scripts/crx.ts` and uploads that. If not, it uploads the zip. Keep a backup of
the key: without it, you can't upload until Chrome Web Store support replaces
it, which can take a week.

To set it up:

1. Upload the extension's first version in the Developer Dashboard by hand: the
   API can't create an item. The check below fails until the item exists.
2. In a Google Cloud project, enable the Chrome Web Store API, create a service
   account, and create a JSON key for it.
3. In the Developer Dashboard, add the service account's email under Account. A
   publisher can have one service account. Copy the publisher ID from
   Publisher > Settings.
4. For verified CRX uploads, generate an RSA key and print its public half:

   ```sh
   openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out cws-crx-key.pem
   openssl rsa -in cws-crx-key.pem -pubout
   ```

   Paste the public key in the item's Package > Verified CRX Uploads.

5. In the repository's settings, create the environment `chrome-web-store` with
   the variable `CWS_PUBLISHER_ID` and the secrets:
   - `CWS_SERVICE_ACCOUNT_EMAIL`: `client_email` of the JSON key;
   - `CWS_SERVICE_ACCOUNT_PRIVATE_KEY`: `private_key` of the JSON key. Its `\n`
     escapes can stay;
   - `CWS_CRX_PRIVATE_KEY`, for verified CRX uploads: the content of
     `cws-crx-key.pem`.

   Any job in the environment can sign with the CRX key: limit its deployment
   branches and tags to the tags `r*` and the branch `master`, and run the
   check from `master`. Required reviewers are optional.

6. Run the "Check Chrome Web Store credentials" workflow,
   `.github/workflows/check_chrome_web_store_credentials.yml`. It looks up the
   next version with the service account and signs an empty zip with the CRX
   key. It uploads nothing. Compare the public key it prints with the one in
   Package > Verified CRX Uploads.

### Edge Add-ons

The release's `deploy-edge-add-ons` job uploads the Chromium zip to Microsoft
Edge Add-ons and submits it for certification, with the testers' notes in
`edge-certification-notes.txt`. It runs once `dist` has published the GitHub
release, when the `edge-web-store` environment has the API key and the product
ID. The API can't read versions, so the job asks the Edge Add-ons website, which
shows the published version. It skips a version that the website shows. If the
website doesn't answer, the job warns and submits anyway. If it fails, re-run
the job.

While a submission is in review, Edge Add-ons takes no new one. The job then
leaves the zip as the draft in Partner Center and ends with a warning. The API
doesn't say which version is in review. If it's the same version, there's
nothing to do. If not, re-run the job once that review ends.

The API key expires after 72 days. Submissions then fail with HTTP 401, in this
job only. To rotate the key, create a new one in Partner Center > Microsoft
Edge > Publish API, replace `EDGE_API_KEY`, and run the check below.

To set it up:

1. Submit the extension's first version in Partner Center by hand: the API
   can't create a product.
2. In Partner Center, open Microsoft Edge > Publish API and create API
   credentials. Copy the Client ID and the API key.
3. Copy the product ID from the extension's Extension overview page.
4. In the repository's settings, create the environment `edge-web-store` with
   the secrets `EDGE_CLIENT_ID` (the Client ID) and `EDGE_API_KEY` (the API
   key), and the variable `EDGE_PRODUCT_ID` (the product ID). As for `amo`,
   you can add required reviewers. If the environment limits branches and
   tags, allow the tags `r*` and the branch you run the check from.
5. Run the "Check Edge Add-ons credentials" workflow,
   `.github/workflows/check_edge_add_ons_credentials.yml`. It checks the key
   without uploading anything, and looks up the next version on the website.
   It doesn't check the product ID: the first submission does. Run it again
   after each new key.

## Icons

The extension's icons, `public/icon/<size>.png`, are checked in. They and
`../artwork/browser-extension-icon.svg` come from the logo in
`src/lib/ui/logo.ts`. The toolbar's state icons,
`public/toolbar/<state>-<size>.png`, and
`../artwork/browser-extension-toolbar-<state>.svg` come from
`src/lib/ui/toolbarIconArt.ts`. After you change either file, render them again:

```sh
pnpm exec playwright install chromium
pnpm render:icons
```

To use another Chrome or Chromium, set `CHROME_PATH` to its executable.

## Screenshots

The screenshots of the extension are checked in: the Chrome Web Store's, with
a headline, in `../screenshots/chrome-web-store/`, and the website's, the
browser window alone, as `browser-extension-*.png` and, for the home page's
device carousel, `browser.png` in `../server/web/src/assets/screenshots/`.
They show the built pages with sample
data, in the scenes of `scripts/screenshots/`. After you change those pages,
build and render them again on macOS, whose system font and shortcut keys they
show:

```sh
pnpm render:screenshots
```

`CHROME_PATH` works as for the icons.

## Checks

```sh
pnpm --filter @keyguard/browser-shared test
pnpm typecheck
pnpm lint
pnpm format:check
pnpm test
pnpm build:firefox && pnpm lint:firefox
```

To check typing, focus and positioning in nested, scaled and rotated Chromium frames, run
`pnpm exec playwright install chromium`, then `pnpm build` and
`node scripts/check-frame-focus.ts`. The check uses local fixtures.

To check that a fixed-height inline menu asks for one height whatever its rows,
run `node scripts/check-menu-height.ts` after `pnpm build`.

Run `pnpm test:identities chromium` to check identity fills on local HTTPS
fixtures. With Chromium, Firefox and WebKit installed, `pnpm test:identities`
runs all three engines. The tests supply synthetic identity values.

Run `pnpm format` to apply Prettier formatting to the extension source.

The build fails when it bundles an npm package under a license outside the
allowlist in `wxt.config.ts`.

Every build includes `THIRD_PARTY_NOTICES.txt`, which the options page links: the
license texts of the bundled npm packages, the Material icons and the Rust
crates. A package that publishes no license file fails the build; add its
texts to `licenses/npm/<package>/`.

`pnpm lint:firefox` runs `web-ext lint`, which reports three expected warnings:

- `BACKGROUND_SERVICE_WORKER_IGNORED`: the Firefox manifest names the
  background script as both `service_worker` and `scripts`. Firefox runs
  `scripts`. Chromium manifests name only `service_worker`, as Edge Add-ons
  refuses `scripts` in Manifest V3.
- `KEY_FIREFOX_ANDROID_UNSUPPORTED_BY_MIN_VERSION`:
  `data_collection_permissions` needs Firefox for Android 142. The extension
  doesn't support Firefox for Android, which has no native messaging.
- `UNSAFE_VAR_ASSIGNMENT` in the chunk with the Svelte runtime. Vite can
  change the chunk name between builds. The runtime sets `innerHTML` to
  templates compiled into the extension, never to page or user data.

### One-time password compatibility

`pnpm test` exercises the public-template cases through the content script and
background with a fake desktop. The browser suite adds page navigation,
dynamic forms, delayed reveals, segmented inputs and shadow roots. It serves
local HTTPS documents from memory, writes a synthetic password and runs the
extension’s page watcher, OTP reporter and field writes. A simulated
background supplies the pending attempt and code. It never signs in to a
live account or connects to a vault.

```sh
pnpm exec playwright install chromium firefox webkit
pnpm test:otp
pnpm test:otp chrome
pnpm test:otp firefox sites/
pnpm test:otp webkit dynamic/
```

The default runs Chromium, Firefox and WebKit. `chrome` uses an installed
Google Chrome. WebKit exercises the engine only. CI runs Chromium. Add
reduced examples with source links to `tests/otp/cases.ts`. Mark expected
destinations with `data-code` and leave all credentials out.

Each engine writes JSON to `../build/otp-tests/`, with separate files for
filtered runs. `requestMs` and `fillMs` measure from the initial scan,
insertion or reveal to the first request and the completed automatic write.
They exclude real desktop latency. `MANUAL` requires an explicit fill to
succeed with no automatic request. `REJECTED` requires no request or write.
Investigate any false positive or unexpected write. `HARNESS_ERROR` means
the test setup failed. The runner fails on any unexpected outcome.

### Checkout compatibility

`pnpm test` runs the single-document checkout cases that work with a simulated
layout. The browser runner adds hosted fields and dynamic pages. It builds
the React, Vue and Angular controls separately with test-only dependencies.
CI runs the development cases in Chromium. Install the pinned Playwright
browsers once to run the full suite locally.

```sh
pnpm exec playwright install chromium firefox webkit
pnpm test:checkouts
pnpm test:checkouts firefox frames/
pnpm test:checkouts all locale/pt
pnpm test:checkouts all merchant/
pnpm test:checkouts all merchant-variant/
pnpm test:checkouts all variation/
pnpm test:checkouts all detection/
pnpm test:checkouts all security-code/
pnpm test:checkouts all identifier/
pnpm test:checkouts all classification/
pnpm test:checkouts all storefront/
pnpm test:checkouts all expiry-select/
pnpm test:checkouts all translated/
pnpm test:checkouts all widget/
pnpm test:checkouts all changing/
pnpm test:checkouts all duckduckgo/
pnpm test:checkouts all layout/
pnpm test:checkouts all sites/
pnpm test:checkouts:validation
```

The optional arguments select an engine and a case ID substring. The runner
serves the fixtures directly from memory at HTTPS `.test` URLs. It uses
synthetic card data and the extension’s field detection, frame planning
and fill code. It does not load a provider SDK, install the extension,
connect to a vault or test the desktop approval dialog.

Each engine writes a JSON report under `../build/checkout-tests/`. A filtered
run writes a separate `-subset.json`. `PASS` includes negative cases that
correctly offered no fill. `POLICY_BLOCKED` covers deliberate refusals.
The runner prints known misses separately and fails on any change, including
an improvement. Investigate `HARNESS_ERROR` as a test setup failure.

Keep the 455 validation cases separate from the 1,226 development cases.
The `layout/` group covers 12 synthetic checkouts and related forms,
including nested frames, duplicate fields and a banking login.
The development set also includes 47 layouts from 46 DuckDuckGo test forms
and four site fixtures. The latter include the Bilka and Salling gift card
regressions. Both forms previously triggered fill proposals. Only complete
supported segments can use number inputs shorter than 12 digits. The two
Malta layouts preserve the short lists and the full calendar. The full
version shifts the year options and test card together.

The first 108 validation cases retain their original groups for comparison.
The earliest 20 form the `original` group.
`validationArchive.ts` reduces Chromium’s historical autofill examples to
30 checkout forms, 11 translations of one layout and 10 unrelated forms.
`validationProviders.ts` models nine integrations from provider guides.
The iframe markup and autocomplete hints are synthetic. Source links and
archive IDs live next to the examples.

The next 28 cases cover 13 archived payment forms (`stores`), four
nonpayment forms (`storeNegatives`) and 11 storefronts (`templates`), one per
platform, with links to pinned source revisions. These are local reductions
of historical forms and server-rendered or client-rendered templates.
They use synthetic defaults, shortened option lists and dates adjusted to
the test card. A preselected date or prefilled name must stay unchanged and
does not count as a filled field. The results describe these layouts only.
They do not measure current live sites or the frequency of each layout.
The first run flagged a proposed cardholder fill into a billing address in
archive 151. That case now provides regression coverage within the group.
Its expected fields are unchanged.

The other 347 validation cases have separate scores by source and purpose.

- `additionalStores` and `additionalNegatives` cover eight more Chromium
  payment forms and three unrelated forms.
- `commerce` and `gateways` cover 30 open-source checkout templates.
  `embedded` models ten integrations from their mounting code. `inactive`
  covers six saved, read-only or ambiguous card layouts.
- The Firefox archive contributes 110 payment panels across `firefoxCrawl`,
  `firefoxTesting` and `firefoxTraining`, plus 14 `firefoxFrames` layouts
  and 22 `firefoxNegatives`. Two more cases are in `inactive`. The filenames
  refer to the upstream dataset splits. Embedded documents use synthetic
  inputs when the archive contains only the merchant's page.
- `fathomEn`, `fathomDe` and `fathomFr` reconstruct 144 groups from 614
  annotated controls in Mozilla's cleaned dataset. It has no form IDs.
  These groups use neighboring observations and synthetic select choices.
  Their IDs contain zero-based source row numbers. Prefer complete archived
  forms when matching observations are available.

Different sources can cover the same merchant or payment platform. Each
case represents one layout. Source comments pin the archives
and templates. Keep only the relevant control attributes and labels.

Run `pnpm test:checkouts:validation` after freezing detection rules. It accepts
an optional engine, runs the entire validation set and writes aggregate results
to `<engine>-validation.json`. Use `byGroup` to distinguish complete fills from
`CORRECT_REJECTION` and to keep the translated layout separate. The top-level
`totals` still includes correct rejections in `PASS`. Field counts measure
individual controls. A combined expiration date counts once, a split name
counts twice and an undetected form contributes all its expected controls
to `missed`. Unrelated fields stay out of the denominator. When a fill leaves
controls empty, `fields.partialByRole` counts them by role across partial
fills only. This breakdown excludes undetected forms and formatting errors.

Inspect `fields.diagnostics` in the development report or in each validation
group. `refusals` counts missed plans on intended fills. `errors` records one
reason for each missing or incorrect control, distinguishing given and family
names. A field can fail classification, be skipped during group selection,
or fail during formatting or writing. `nonemptySelect` includes unrecognized
prompts. `planRefused` means a recognized control had no approved fill plan.
The counters contain no page text, field identifiers or values.

Misses, partial fills and formatting errors count against coverage.
Wrong destinations, unintended writes, policy violations, submissions and
runner errors fail the command. Avoid tuning rules to individual validation
cases. The regular test suite checks their metadata only.

The 32 generated cases in `variations.ts` change identifiers, order, wrappers,
spacing and labels. Run the same set before and after a classifier change.
The development set also pairs synthetic checkout layouts with different
date formats, languages, control states and frame arrangements. For example,
`translated/` tests payment and nonpayment cards in the same language,
and `hosted-detail/` moves the same field between origins. Each combination
has a stable ID and expected values independent of the classifier.

For a local explanation, inspect `classifyPayments(controls)` in a unit test.
It returns ranked roles, scores and evidence sources, without field contents.
Scores are relative weights. A weak result or close tie leaves the role
unknown. Only standard autocomplete tokens count as explicit fields for the
cross-origin policy.

Add minimal examples to the development set in `tests/checkout/`. In
`providers.ts`, source comments distinguish reduced demo layouts from
integration models. The merchant cases in `merchants.ts` model historical
checkout forms from Mozilla's test archive and a public Bootstrap example.
These local tests measure the reduced layouts. They do not establish how
the current merchant sites behave.
Use one unique URL per frame and list every input and select in document
order, including hidden controls. Specify the desired field role, a role
and formatted value pair, or `null` for a control that must stay untouched.
Keep real customer data, captured page scripts and remote resources out of
fixtures. When a fix changes a known result, remove its exception in
`tests/checkout/check.ts` and rerun the corpus.
