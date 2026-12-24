# Identity detection fixtures

## Chromium heuristics

The [Chromium heuristics archive](https://chromium.googlesource.com/chromium/src/+/1bfb420efe2ebdcc2b21ca59997224973d658022/components/test/data/autofill/heuristics/)
is test data under the [Chromium license](LICENSE). We used the copy pinned
by [Bramble](https://github.com/bramble-sh/bramble/commit/f9ecef6dd8ac05153fc73ac7705bb3467f3c9ea1).
The checkout tests use some of the same sites from a different revision.
Do not treat them as independent validation data.

Run from the extension directory. To regenerate, point the reducer at the
directory containing the pinned input and output directories.

```sh
python3 tests/identity/reduce.py /path/to/heuristics > tests/identity/chromium.jsonl
IDENTITY_DETAIL=1 pnpm exec vitest run --silent=false tests/identity
```

Each line contains a case ID and its rows in control order. Each row contains
the expected type, expected section, label and a reduced control (form,
fieldset, type, name, ID, autocomplete). The test assigns Chromium's extracted
label as an accessible name. Values, scripts, external resources and option
lists are omitted. No HTML from the archive executes.

Of 3,277 rows, 3,179 match controls. Two output files repeat blocks without
corresponding controls (049 and 148). Unmatched rows keep a null control
and do not contribute to scores. All 184 files have aligned rows.

The test measures the detector including its eligibility gates. Each role
has a minimum number of correct classifications and a maximum number of
false positives. A wrong role is both a miss and a false positive. Country
code and country name share one Chromium type. Unsupported split fields
do not count as misses. Claims on payment, credential, OTP, search, price,
loyalty or promo fields fail the test.

Among correctly identified fields, a pair grouped together across different
expected sections counts as a merge. A pair separated within one expected
section counts as a split. Review each new merge and inspect per-role changes
before updating the baseline. Cases 132 and 148 disagree on the third
street control. The label or identifier specifies line 2, which Keyguard
uses. The baseline matches 764 of 1,611 supported fields. It records 40
merges and 355 splits among 3,822 pairs. The per-case merge limits include
controls assigned to the default section inside a single address.

The reduced cases assume rendered fields. Keep layout, live DOM identity,
insecure pages, negative cases and shipping/billing isolation covered
separately in [the focused tests](sections.test.ts).

## Common Crawl forms

The [Firefox-AI archive](https://github.com/Firefox-AI/form-autofill/tree/e80f290ac4136a52ce576692ad017bfa35bc32a3/data/common_crawl)
contains form captures from Common Crawl. Keep both the captures and the
reduced JSONL outside the repository. The [archive license](crawl/LICENSE)
does not establish redistribution rights for every source page.
The archive uses machine annotations. Treat differences as review leads.
Its language tags describe the source pages, and a site may appear more than once.
The payment tests also sample this archive.

From 1,686 captures we selected pages with a postal code and city or street,
or a name, phone and email. Deduplicating ordered control signatures leaves
638 cases with 6,262 controls in English, German, Dutch, Spanish, Italian,
Japanese and Portuguese. The suite skips these forms unless `IDENTITY_CRAWL` points
to a local reduction. Unpack the pinned archive and run these commands
from the extension directory. Only regeneration needs `uv`.

```sh
crawl=$(mktemp)
uv run tests/identity/crawl/reduce.py /path/to/data/common_crawl > "$crawl"
IDENTITY_CRAWL="$crawl" IDENTITY_DETAIL=1 pnpm exec vitest run --silent=false tests/identity/crawl.test.ts
rm "$crawl"
```

Each line holds a source file stem, language and nodes in document order.
Each node records the parent index (−1 for a root), tag, attributes and
optional caption or control annotation. The test builds elements from an
allowlist and keeps the annotations out of the DOM. The reducer omits values,
options, hidden inputs, scripts, styles and most layout wrappers. The test
assumes the retained controls are rendered.

The detector finds a section in 438 captures and matches 1,985 of
3,452 supported annotations. Country codes and names share a score, and a
single-line street input also accepts address-line1. The test checks minimum
matches by language, flags new disagreements with annotations and tracks
claims on controls without annotations separately. It also checks that
billing and shipping fields stay in their respective sections.

With `IDENTITY_DETAIL=1`, both suites report the number of captures with
all, some or none of the supported fields correctly identified. Captures
without supported fields are omitted. Misses include the last reason a
field was refused or a disagreement on its role. These figures measure
detection. Only the browser replays exercise actual writes.

## Generated validation forms

Use the separate `data/generated` directory from the same pinned Firefox-AI
archive. Keep its contents and reduced output outside the repository.

```sh
validation=$(mktemp)
uv run tests/identity/crawl/reduce.py /path/to/data/generated > "$validation"
IDENTITY_VALIDATION="$validation" IDENTITY_DETAIL=1 pnpm exec vitest run --silent=false tests/identity/crawl.test.ts
rm "$validation"
```

The same filters retain 3,004 generated forms with 21,801 supported fields.
Validation caught cardholder names that looked like personal names. The
test now requires zero claims on annotated payment, credential and OTP
fields, at least 7,987 correct matches and at most 68 disagreements. Keep
these cases separate from vocabulary development. The regular test suite
needs no download.

## Public examples

Run `pnpm test:identities` to replay [four reduced examples](examples.ts)
from GOV.UK, the US Web Design System and Bootstrap alongside the synthetic
browser cases. The tests use local documents and fake values. They check
both detected roles and the fields that actually receive values.
The GOV.UK replay leaves the optional county blank and fills the postcode.
