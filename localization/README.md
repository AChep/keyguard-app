# Keyguard translator glossary

The [English catalog](glossary.csv) and [locale files](locales/) are the source of truth for Keyguard terminology. Use them when translating full messages in [Crowdin](https://crowdin.com/project/keyguard). The XML sync runs separately and does not publish this glossary.

Choose a locale from the [locale index](locales.csv). File names use the glossary locale, such as [uk](locales/uk.csv), [pt-BR](locales/pt-BR.csv) or [zh-TW](locales/zh-TW.csv). The Android code identifies the resource directory. For example, [he](locales/he.csv) maps to `values-iw-rIL` and [en](locales/en.csv) maps to `values-en-rUS`.

Every locale uses the same concept IDs. Look up a term by its English label, an alias or an example resource key. Read the definition before choosing a translation. For example, `item.login` names a saved item and `system.os_login` refers to starting an operating system session.

## What belongs in the glossary

Keep a term when translators need a consistent choice or a distinction that will still matter after a screen redesign or an OS update. For example, a *passkey* is a credential and a *security key* is a device. *Archive* and *Trash* have different consequences.

Leave out menu paths, settings pages, permission prompts, one-off controls and lists of supported products. When instructions quote another app or operating system, check its current wording in the target locale. Preserve product names and release channels as written unless the vendor uses a localized name.

## Translation policies

| Policy | How to translate |
| --- | --- |
| `localize` | Choose a preferred local term. Inflect it and adjust word order for the sentence. |
| `preserve` | Keep the token's spelling and case unless the entry explicitly allows a local name. Translate the surrounding words. |
| `platform` | Use established platform terminology for a lasting concept such as autofill. Record relevant differences in the usage note. |
| `context` | Use the definition and example keys to identify the intended sense. Avoid global replacements. |

Match the resource key to a glossary example and check what the control does. An English label alone can suggest several meanings. For example, `duplicate` creates a copy, while `state.duplicate` describes an existing match during import. Leave the concept unassigned if none fits. Treat a preference mismatch as a prompt to check the screen before recommending a change.

## Decisions that affect many screens

- **Regional fields.** Use familiar local terms for personal ID numbers, address regions and domestic banking fields. For `identity.ssn`, use *BSN* in the Netherlands and *CPR-nummer* in Denmark. Choose a neutral label if the locale spans several countries without a common term. Preserve the meaning of any explicitly named national identifier. Match field labels in linked fields and copy actions.
- **Passwords.** The app password unlocks Keyguard on this device. A master password belongs to a Bitwarden account. A database password opens a KeePass database. Archives and backups can have passwords of their own.
- **Passkeys and codes.** Keep passkey, password and security key distinct. An authenticator key is the setup secret. A one-time password is a code generated from it.
- **Items and actions.** Use *item* for a vault entry even when a resource key says `cipher`. Check *Login* in *Create a login* and *Other logins*. The term must describe a saved record. A noun can also describe the event of signing in. Check the sign-in button and username field separately.
- **Removal.** Locking keeps local data. Signing out removes the account's local data. Archived items remain available. Trashed items can be restored until purged. Make permanent deletion explicit.
- **Watchtower.** Keep *Watchtower* by default. Retain clear, established local names and use them consistently across screens and store listings.
- **Send.** Keep each locale's current Keyguard wording for the tab, singular noun and plural noun. Translate the verb *send* according to the sentence.
- **Pwned Passwords.** Retain the English title. In other languages, translate the meaning of *pwned* as exposed in a known data breach. Use the same wording for the password status. Keep the service name *Have I Been Pwned* intact.
- **Keyguard Premium.** Always preserve *Keyguard*. Use *Premium* by default and localize the tier where an established equivalent exists, such as *Keyguard 高级版* in Simplified Chinese.

## Maintaining the catalog

Start with the English catalog. Reuse each ID across platforms, regions and wording changes. When adding a concept, add the same ID to every locale in the same change. Keep CSV files in UTF-8 with one record per line.

- Keep rows sorted by ID. Use lowercase dotted IDs, such as `access.app_password`. The domain groups related entries for review.
- Give each concept a part of speech, policy, definition and at least one example. List English aliases separated by `|` and example keys separated by spaces.
- Cite base resources from [app strings and plurals](../common/src/commonMain/composeResources/values), [shared listings](../listing/common/base) or [Google Play](../listing/google/base). Examples illustrate usage. A plural key covers all its forms.
- When a label changes, update the example for the existing concept. Add a new entry only when the meaning needs its own translation guidance.
- Keep placeholders, markup, literal tokens and plural forms intact. Check ambiguous labels in context, including any system UI or settings paths that the text quotes.

### Locale records

| Column | Meaning |
| --- | --- |
| `id` | The English concept ID, in catalog order. |
| `preferred` | The default term for Keyguard. Repeat protected tokens exactly. |
| `variants` | Contextual forms, inflections and wording used by other platforms. |
| `avoid_in_context` | Forms that would mislead in this sense. They may be correct in other contexts. |
| `usage` | Guidance for ambiguous labels, wording decisions or platform differences. |
| `references` | Space-separated IDs from the [source index](sources.csv) for this locale. |

Separate forms in `variants` and `avoid_in_context` with `|`. For example, Dutch [Passkey](locales/nl.csv) follows [Apple](https://support.apple.com/nl-nl/104955). Use [Google’s toegangssleutel](https://support.google.com/accounts/answer/13548313?hl=nl) when quoting its prompts. A reference can support the meaning or a variant. Assign a new unique reference ID when adding a source and keep existing IDs stable.

Use public documentation, help pages or local authorities for evidence. Exclude Bitwarden links, source repositories and raw files, including translation resources. Leave `references` empty when no suitable source is available.

The preferences are AI-assisted editorial decisions. Some rely on local usage or the Keyguard screen alone. They carry no Crowdin approval. Review the full sentence before using a term. Avoid automated search and replace.

### Validation

Run `python3 scripts/check_glossary.py` from the repository root. It checks English examples against resources, matches locale files to resource directories and checks all concept IDs, source references, protected terms and conflicting variants. It also checks distinctions such as lock versus sign out and archive versus trash. A Login item and a sign-in action can share a label in some languages.

Run `python3 scripts/audit_glossary.py proposals.json` to check translation proposals offline. Supply a JSON array with `locale`, `key` and `english` per row. Include `current`, `proposal`, `concept` and `form` when available. The output follows the input order. Only a unique resource example supplies a default concept. English word matches appear separately in `label_only` and never trigger a correction. Check shared keys and unassigned rows in the UI.

Run `python3 -m unittest scripts.test_check_glossary scripts.test_audit_glossary` to test both checks. Neither command contacts Crowdin or fetches external links.

## Crowdin glossary sync

Run `python3 scripts/sync_glossary.py --output pilot.json` from the repository root to preview 13 concepts against Keyguard's default glossary. The script reads `CROWDIN_PERSONAL_TOKEN` from the environment. Add `--all` to preview the full catalog. Choose a new output path for each run.

For an offline preview, add `--snapshot snapshot.json`. The snapshot contains the Crowdin `project` and `glossary` objects and complete `concepts` and `terms` arrays, with the API's `data` wrappers removed. Keep the project and glossary IDs, assignment, sharing, language mappings and entry count. Fetch every page of terms. The `glossary.terms` count covers concepts, so a pilot with 13 entries has 385 individual language records. Test both the checker and the simulated sync offline with `python3 -m unittest scripts.test_check_glossary scripts.test_sync_glossary`.

Review the JSON additions, matched concept IDs and conflicts. The concept note stores the stable Keyguard ID so distinct meanings of *Account* and *Send* stay separate. Preserve that note in Crowdin. English appears once per concept. Different US labels, aliases, variants and contextual exclusions go into term notes. Usage guidance goes into the term description. Protected names use only the English entry, except for Watchtower. Evidence links stay local.

Only `--apply-reviewed PATH` writes to Crowdin. Use it with the same scope as the reviewed JSON plan. It reads Crowdin again and stops if the plan changed or contains conflicts. It creates concepts and adds missing terms, then checks the result. It leaves existing terms, translations and QA settings alone.

After an interruption, generate a new preview. If the script created an English term before it could save the concept ID marker, check the reported Crowdin ID and restore the marker on the correct concept before retrying. Resolve ambiguous matches and differences manually. A clean repeat run should show zero additions and zero conflicts.
