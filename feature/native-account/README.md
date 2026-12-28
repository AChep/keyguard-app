# Native account protocol

This Kotlin Multiplatform module implements the native account rules.
It keeps no account state between calls. The
[app provider](../../common/src/commonMain/kotlin/com/artemchep/keyguard/provider/nativeaccount)
supplies the device's holdings, time, entropy, storage transactions and network I/O.

## Finding a rule

| Package | Responsibility |
| --- | --- |
| `model` | Typed objects and IDs, `Holdings` and the result of checking a signature. |
| `account` | Statements, membership, grants, keys and minimum version. |
| `chain` | Entry admission, predecessors, cut-offs and header verdicts. |
| `item` | Field winners, concurrent values and what an edit replaces. |
| `keep` | Kept copies, erasure and fetching a value again. |
| `pass` | Indexed reads and the changes a caller must apply to its rows. |
| `body` | Item JSON, paths, list identities, ordering and diffs. |
| `write` | Plan changes, split and sign entries, and sign account statements. |
| `codec` | Wire format, cryptographic operations and framing. |
| `give` | Peer views, requests, bundles, rooms and mailbox delivery. |
| `session` | State machine for a connection after the handshake. |
| `pair` | Pairing codes, handshake inputs, adding a device, invitations and recovery. |

## Calling the module

`DeviceAnswers.of(holdings)` computes a device's view in memory. A signature
is a fact in that view. Decoding bytes alone does not establish who signed
them. Verify with `codec.Signatures` and the appropriate key before using
the resulting `Signer`. The app implements `codec.NativeAccountCrypto`
over the native library.

For a stored account, implement `pass.Questions` over one consistent
transaction. `rebuild` defines the result. An incremental `pass` must give
the same answers for the affected rows. Preserve `HeaderFacts` and apply
the outcome in that transaction.

`write.planChange` reads through those questions and takes the chain tip the
caller last wrote. It returns a plan or a refusal. `EntryWriter.finish` checks
the key, encodes the supplied values and returns signed entries in storage
order. Save the entries and the new tip together. A remote offer goes through
the intake rules in `give`.

## Tests

From the repository root, run

```sh
./gradlew :feature:native-account:desktopTest
./gradlew :feature:native-account:detekt :feature:native-account:detektCustomRules :feature:native-account:checkComposeFree
```

- `ModelReplayTest` compares device decisions with the [reference traces](reference/model/traces/).
  The histories supply delivery order and writer intent. The tests check decisions
  made in Kotlin, including intake, erasure and the resulting device view.
- `PassReplayTest` and `PassLocalityTest` check the indexed implementation and
  the scope of its reads.
- `FormatVectorsTest` and `PqVectorsTest` consume the [wire vectors](reference/format/vectors.json).
  `FormatNamesAppendOnlyTest` checks the published vocabulary.

Gradle reads the checked-in fixtures directly. To check the trace index against
the model sources, run `python3 -I -B replay.py --check-corpus` from
[`reference/model/`](reference/model/). After changing the model or exporter,
run `python3 -I -B export.py` there, review the event changes, then run
`python3 -I -B replay.py --strict` and the desktop tests.

To update the wire vectors, run `python3 -I -B vectors.py` from
[`reference/format/`](reference/format/) with OpenSSL 3.5 or later.
Set `OPENSSL` to select the executable. Review the byte changes before committing.

For app database and transport integration, use the tests in `:common`.
