---
name: glossary-add
description: Add terms to Keyguard's translator glossary across all supported locales. Use when asked to add a glossary entry or extend terminology coverage. Ordinary string edits only need the glossary guidance in AGENTS.md.
---

# Add glossary terms

Read `localization/README.md` for the inclusion criteria, translation policies, CSV
format and evidence rules. Work from the repository root.

## Identify the concept

Check the base resource and its use in the UI or store listing. Search
`localization/glossary.csv` by label, aliases, example keys and related meanings.
For an existing meaning, reuse its ID and update examples or aliases as needed.
If the request is already covered or concerns a one-off label, explain why and
skip the new entry.

For each new meaning, prepare the English row before delegating. Include a stable
ID, policy, definition, real example keys and the distinctions translators need
to preserve. If no base example exists, report the gap instead of inventing one.

## Research locales in parallel

Read `localization/locales.csv` to get the current locale IDs. Divide them into
disjoint groups by language family or branch. Keep regional variants together
(e.g. `pt-BR` and `pt-PT`). Combine small groups or run batches to fit available
agent slots. Check that every locale appears exactly once, including English.

Assign independent, read-only subagents to research the groups in parallel.
Give each agent its locale IDs, all new English rows, relevant UI context and
the following brief. If delegation is unavailable, do the same research locally.

> Read `localization/README.md`. Check existing translations and related glossary
> entries for each assigned locale. Verify platform or specialist terms against
> authoritative localized sources. Evaluate each locale individually, including
> regional wording and script. Follow the concept's translation policy.
>
> Return one proposal per (concept ID, locale) with the preferred term, relevant
> variants, misleading forms, and usage notes. Include supporting source IDs
> or verified URLs where available. Explain uncertain choices and conflicting
> evidence. Never fill gaps with guessed citations or English placeholders.
> Do not edit files, contact Crowdin or delegate further.

## Reconcile and validate

The main agent owns all edits. Check proposals against every expected concept
and locale pair. Resolve duplicates, research missing or disputed terms, and
compare related concepts for misleading overlaps. Flag unresolved choices.

Add each new ID in sorted order to `localization/glossary.csv` and every
`localization/locales/<locale>.csv` in the same change. Reuse existing source
IDs for that locale or record verified new sources in `localization/sources.csv`.
Leave references empty when no suitable source exists. Keep translated XML
and Crowdin sync outside this workflow.

Run `python3 scripts/check_glossary.py` and review the diff for unrelated changes.
Report the IDs added or reused, locale coverage, validation result and any
terminology decisions that need human review.
