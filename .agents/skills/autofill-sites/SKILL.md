---
name: autofill-sites
description: Test Keyguard's Android autofill on live login pages in real browsers (Chrome, Firefox, Brave, Edge, Samsung Internet) on an emulator, and investigate the failing cases. Use when asked to run the autofill sites check, compare autofill between builds, look for autofill regressions or improvements on real websites, or add a site to the list.
---

# Autofill sites

Read `integration/autofillSites/README.md` first: emulator setup, rules, verdicts, commands. Every
command below is `python3 scripts/run_autofill_sites.py --device <serial> <command>`.

## Rules

- Never submit a form on a live site: do not tap "Log in", "Sign in", "Next" or "Continue" of a
  login form. Only the first page of username-first sites is tested.
- Type only the harness's fake logins into login fields, nothing else. Never sign in with a real
  account.
- Stop at a captcha, a bot wall or an age or terms gate: the case is `BLOCKED`. Do not solve it.
- A cookie banner that covers the form may be dismissed; prefer "Reject all".
- Use the harness emulator (`Keyguard_Autofill_Sites_API_36`). Check `adb devices` and never touch an
  emulator another session uses.

## Loop

1. Boot the harness emulator read-only from its snapshot if it is not running (README, "Set up the
   emulator"). For several browsers at once, boot one instance per browser.
2. Build and install the app, then run `prepare` on each instance. It also unlocks the vault after
   an install.
3. `run`, or `run --browsers <ids> --sites <ids>` for a subset. It prints one verdict per case and
   keeps the evidence in `build/autofill-sites/runs/<start>-<device>/<browser>/<site>/`.
   `report <run folder>` lists the cases that did not pass. `run --keyboard` tests Keyguard's
   fill keyboard instead of the autofill suggestion (README, "Keyboard mode").
4. Go through every case that is not `PASS`:
   - `NO_FORM`: the runner found no login form. Bring the page to one yourself (below). When a
     tap on a labelled element opened it, save that as the site's `steps` in `sites.toml`
     (`tap-text` tries one) and rerun the case with `run --sites <id>`. When the form sits in a
     cross-origin frame, the case stays `NO_FORM`: say so.
   - `NO_REQUEST`, `NO_DATASET`, `NO_MATCH`, `NO_SUGGESTION_UI`: read `case.json` (its `probe`
     lines say what Keyguard decided), the screenshots, and `autofill-state`. Decide whether the
     cause is Keyguard, the browser (see the README's known limits) or the site.
   - `WRONG_FIELD`, `WRONG_ENTRY`, `PARTIAL`, `NOT_FILLED`: compare `fields_before` and
     `fields_after` in `case.json`.
   - `NO_KEYBOARD`, `SITE_UNKNOWN` (keyboard mode): look at `panel.png` and the `probe` lines.
     The keyboard takes a page's website from the browser's fill request, so a missing request
     leaves the site unknown.
   - `FALSE_POSITIVE`: a negative case (not a login field) got a suggestion. Read its `probe`
     lines: which fields Keyguard took for login fields.
   - `BLOCKED`: check the screenshot and `page_text` in `case.json`; a wrong guess is `NO_FORM`.
   - `HARNESS_ERROR`: fix the setup or the harness, then rerun the case. Never report it as a
     Keyguard result.
5. To compare two builds, run the same subset with each build in the same session: live sites
   change, so a result from another day is not a baseline.
6. Report a table of browser × site verdicts. For every case that is not `PASS`: what happened, who
   is at fault (Keyguard, browser, site, harness) and the evidence paths.

## Driving the screen

- `observe` saves a screenshot and prints numbered elements. Look at the screenshot: Claude reads
  the PNG, Codex opens it with its image viewer. Numbers are only valid until the screen changes:
  `observe` again after every action.
- Keyboard suggestions are not in the element list; find them in the screenshot and `tap <x>,<y>`.
- Some Chromium browsers (Brave) keep the page out of the element list. Use `fields <browser>` and
  `tap-field <browser> <n>`; they work in every browser.
- `scroll down` before `tap-field` when a field is off screen.
