package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.util.SkipTally

typealias ImportSkips = SkipTally<ImportSkipReason>

/**
 * Builds an import tally; zero and negative pairs are dropped.
 */
fun importSkips(vararg entries: Pair<ImportSkipReason, Int>): ImportSkips =
    SkipTally.of(ImportSkipReason::class, entries)

/**
 * Everything the source contained that did not become vault data.
 *
 * The contract: every source account, item, credential and collection that does
 * not survive the crossing is counted under exactly one reason, and nothing is
 * ever silently substituted — what cannot be carried across faithfully is
 * dropped and counted rather than downgraded into something that happens to fit.
 * Field-level losses *inside a surviving item* (a second certificate
 * fingerprint, a custom-field type with no equivalent) are deliberately not
 * counted; the round-trip suite covers those instead. A loss that is neither
 * counted here nor registered in the importer's silent-drop test (e.g.
 * `CxfImportSilentDropTest`) is a bug.
 *
 * **Declaration order is user-visible**: it is the order the review screen
 * renders the warning rows in. Do not reorder to tidy.
 */
enum class ImportSkipReason {
    /**
     * A passkey that could not be reconstructed: an empty or undecodable
     * credential id or private key, a key algorithm Keyguard cannot sign with,
     * an undecodable user handle, or a blank relying-party id. Its item still
     * imports if anything else in it did.
     *
     * An *empty* user handle is deliberately not one of these: CXF makes the
     * member required with no way to spell "absent", so an empty value is read
     * as absence and the passkey is kept.
     */
    Passkey,

    /**
     * A one-time password that could not be turned into a valid
     * configuration: a secret that is not base32, a URI Keyguard cannot
     * generate codes from, or, from a CXF TOTP credential, an algorithm that
     * is neither a §3.3.16.1 `OTPHashAlgorithm` member nor the `steam`
     * extension, a period outside `1..Int.MAX_VALUE`, or a digit count outside
     * `1..9`. Such a configuration is skipped, never downgraded.
     */
    Otp,

    /**
     * An SSH private key that could not be converted into the form Keyguard
     * stores — missing, unreadable with the supplied passphrase, malformed, oversized,
     * unsupported algorithm, or a failing native backend.
     */
    SshKey,

    /**
     * A Keyguard environment the vault would not write as it is: a document of
     * an unknown version, a variable of an unknown kind, a definition that is
     * invalid or over the limits, or references inside keys this version does
     * not read, which it could neither clear nor keep.
     */
    Environment,

    /**
     * A credential of a kind this implementation does not model (api-key,
     * wifi, …) or whose JSON failed to decode.
     */
    UnknownCredential,

    /**
     * An extra credential of a single-instance kind — a second basic-auth in
     * one item — that the combination rules ignore.
     */
    DuplicateCredential,

    /**
     * An attachment of a file export. A plain export lists its attachments
     * but does not contain their files; an archive may lack one it lists.
     */
    Attachment,

    /** A KeePass image that is missing or cannot be converted to a portable preview. */
    ItemIcon,

    /**
     * A previous password of a file export's item. A new item starts
     * without a password history.
     */
    PasswordHistory,

    /**
     * A variable of an imported environment that referenced another item. The
     * reference holds a provider id of the source account, which names no item
     * here — or the original rather than its imported copy — so the variable
     * becomes unset, as when an environment is copied to another account.
     */
    EnvironmentReference,

    /**
     * An encrypted entry of a file export that none of the vault's keys
     * decrypts: it is encrypted for other keys only, is not an OpenPGP
     * message, or uses an encryption Keyguard does not read, such as age.
     * Counted per entry, with its path as the title; what it holds is unknown.
     */
    Undecryptable,

    /**
     * A source item that yielded no vault item at all, for a reason the
     * credential reasons above do not already explain — an item that vanished
     * because its only credential was already counted is never counted twice.
     * The exporter applies the same rule, so a round trip does not change the
     * shape of the warning.
     */
    Item,

    /**
     * A source folder that could not be read: an entry of a file export's
     * folder list that does not decode, or a CXF collection — the account's
     * `collections` member was not an array, an entry was not an object, or a
     * node's JSON failed to decode. Counted per unreadable entry, except for an
     * unreadable `collections` member itself, which is one count for unknowably
     * many. An unreadable CXF node is replaced by its children, so only that
     * node's own title and item links are lost and the items it linked still
     * import, folder-less — an organization loss, never a credential loss.
     */
    Collection,

    /**
     * A source account of a CXF document that could not be read: the entry was
     * not a JSON object, or its `items` member was absent, null, or not an
     * array (CXF v1.0 §2.1.2 makes `[]` the only conforming spelling of an
     * empty account). This is the one reason that cannot say how much was
     * lost — an unreadable account takes an unknown number of items with it —
     * hence its own row rather than [Item].
     */
    Account,

    /**
     * An export file inside an archive whose schema could not be recognized.
     * Counted per file, with its archive path as the title; its item count is unknown.
     */
    File,

    /**
     * A CSV record with broken quoting or a width that differs from its header.
     * Counted per parsed record, not per source item: an unquoted newline can
     * split one item into several fragments. Never attributed to a title,
     * because a fragment may contain secret data in the title column.
     */
    MalformedRecord,
}
