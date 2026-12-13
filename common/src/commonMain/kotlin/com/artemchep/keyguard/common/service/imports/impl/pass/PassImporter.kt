package com.artemchep.keyguard.common.service.imports.impl.pass

import com.artemchep.keyguard.common.io.bindBlocking
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpDecryptBytesRequest
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPrivateKey
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpService
import com.artemchep.keyguard.common.service.imports.ImportError
import com.artemchep.keyguard.common.service.imports.ImportFormat
import com.artemchep.keyguard.common.service.imports.ImportFormatId
import com.artemchep.keyguard.common.service.imports.ImportInput
import com.artemchep.keyguard.common.service.imports.ImportPlan
import com.artemchep.keyguard.common.service.imports.ImportResult
import com.artemchep.keyguard.common.service.imports.ImportSkipReason
import com.artemchep.keyguard.common.service.imports.impl.ImportKeys
import com.artemchep.keyguard.common.service.imports.impl.ImportPlanBuilder
import com.artemchep.keyguard.common.service.imports.impl.Importer
import com.artemchep.keyguard.common.service.imports.impl.isZipArchive
import com.artemchep.keyguard.common.service.imports.impl.item
import com.artemchep.keyguard.common.service.imports.impl.login
import com.artemchep.keyguard.common.service.imports.mapping.ImportedItemMeta
import com.artemchep.keyguard.common.service.imports.mapping.importedUriOrNull
import com.artemchep.keyguard.common.service.tld.TldService
import com.artemchep.keyguard.nativecrypto.NativeCryptoErrorCode
import com.artemchep.keyguard.nativecrypto.NativeCryptoException
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyCrypto
import kotlin.time.Instant

/**
 * A pass or gopass password store, zipped by the user: one OpenPGP-encrypted
 * file per entry, in folders. See [readPassStore] for the archive and
 * [parsePassEntry] for an entry.
 *
 * The entries are decrypted with the vault's private keys, each tried in
 * turn, so a file that hides its recipients still opens. An entry none of
 * them decrypts is counted, never guessed at.
 *
 * Passkeys go onto the login of their entry; one Keyguard cannot sign
 * with is counted.
 */
internal class PassImporter(
    private val gpgOpenPgpService: GpgOpenPgpService,
    private val tldService: TldService,
    private val passkeyCrypto: PasskeyCrypto,
) : Importer {
    override val format = ImportFormat(
        id = ImportFormatId.Pass,
        title = "pass",
        aliases = listOf("gopass"),
        extensions = listOf("zip"),
        decryptsWithGpgKeys = true,
    )

    override suspend fun parse(
        input: ImportInput,
        password: Password?,
        now: Instant,
    ): ImportResult = parse(input, password, ImportKeys(), now)

    override suspend fun parse(
        input: ImportInput,
        password: Password?,
        keys: ImportKeys,
        now: Instant,
    ): ImportResult {
        val gpgPrivateKeys = keys.gpgPrivateKeys
        val store = input
            .takeIf { it.isZipArchive() }
            ?.readPassStore()
            ?.takeIf { it.entries.isNotEmpty() }
            ?: return ImportResult.Failure(ImportError.Parse)
        return planOrNull(store, gpgPrivateKeys, now)
            ?.let { plan -> ImportResult.Success(plan) }
            ?: ImportResult.Failure(
                ImportError.GpgKeyRequired(
                    recipients = store.recipients,
                ),
            )
    }

    /**
     * The plan of the [store], or `null` if it has OpenPGP entries and
     * none of the [privateKeys] decrypts any of them. Keys that open nothing
     * are most likely the wrong keys, rather than a store of nothing but
     * foreign entries.
     */
    private fun planOrNull(
        store: PassStore,
        privateKeys: List<GpgOpenPgpPrivateKey>,
        now: Instant,
    ): ImportPlan? {
        val gpgEntryCount = store.entries.count { it is PassStore.Entry.Gpg }
        if (gpgEntryCount > 0 && privateKeys.isEmpty()) {
            return null
        }
        val plan = ImportPlanBuilder(format)
        val isDomain = domainLookup()
        val decrypt = decryptor(privateKeys)
        var decryptedCount = 0
        store.entries.forEach { entry ->
            // Skips name the entry by its path: the folders say which
            // store and which account it was.
            val name = entry.path.joinToString(separator = "/")
            val decrypted = when (entry) {
                is PassStore.Entry.Gpg -> decrypt(entry.bytes)
                is PassStore.Entry.Age -> null
            }
            when (decrypted) {
                null -> plan.skip(ImportSkipReason.Undecryptable, name)
                // Too large to be a password entry: a file kept in the
                // store, as a gopass binary entry is.
                Decrypted.TooLarge -> {
                    decryptedCount += 1
                    plan.skip(ImportSkipReason.Attachment, name)
                }

                is Decrypted.Plaintext -> {
                    decryptedCount += 1
                    plan.record(name) {
                        plan.entry(
                            name = name,
                            path = entry.path,
                            bytes = decrypted.bytes,
                            isDomain = isDomain,
                            now = now,
                        )
                    }
                }
            }
        }
        return plan.build()
            .takeIf { decryptedCount > 0 || gpgEntryCount == 0 }
    }

    /**
     * Decrypts an OpenPGP message with each of the [privateKeys] alone, the
     * last one that decrypted a message first: a store is mostly encrypted
     * for the same key, and a decryption parses every key it is given.
     * `null` if none of them decrypts it.
     */
    private fun decryptor(
        privateKeys: List<GpgOpenPgpPrivateKey>,
    ): (ByteArray) -> Decrypted? {
        val keys = privateKeys.toMutableList()
        return { bytes ->
            var tooLarge = false
            keys.firstNotNullOfOrNull { key ->
                when (val decrypted = decryptOrNull(bytes, key)) {
                    is Decrypted.Plaintext -> key to decrypted
                    // A limit of the key itself, such as its number of
                    // subkeys, leaves the other keys to try.
                    Decrypted.TooLarge -> {
                        tooLarge = true
                        null
                    }

                    null -> null
                }
            }?.let { (key, decrypted) ->
                keys.remove(key)
                keys.add(0, key)
                decrypted
            } ?: Decrypted.TooLarge.takeIf { tooLarge }
        }
    }

    /**
     * The plaintext of an OpenPGP message, or `null` if the key does not
     * decrypt it or it is not one.
     */
    private fun decryptOrNull(
        bytes: ByteArray,
        privateKey: GpgOpenPgpPrivateKey,
    ): Decrypted? = runCatchingNonFatal {
        val plaintext = gpgOpenPgpService.decryptBytes(
            GpgOpenPgpDecryptBytesRequest(
                content = bytes,
                privateKeys = listOf(privateKey),
            ),
        )
        Decrypted.Plaintext(plaintext)
    }.getOrElse { e ->
        Decrypted.TooLarge
            .takeIf { e is NativeCryptoException && e.code == NativeCryptoErrorCode.RESOURCE_LIMIT }
    }

    /** A message one of the keys decrypted. */
    private sealed interface Decrypted {
        class Plaintext(
            val bytes: ByteArray,
        ) : Decrypted

        /** Over a limit of the decryption, such as the plaintext it holds in memory. */
        data object TooLarge : Decrypted
    }

    /**
     * Whether a host is a registrable domain, by the public suffix list;
     * each host is looked up once per import. A failed lookup reads as
     * "no", which only loses what the path would have filled in.
     */
    private fun domainLookup(): (String) -> Boolean {
        val cache = mutableMapOf<String, Boolean>()
        return { host ->
            cache.getOrPut(host) {
                runCatchingNonFatal {
                    tldService.getDomainNameOrNull(host).bindBlocking() != null
                }.getOrDefault(false)
            }
        }
    }

    /**
     * Plans the decrypted entry at [path], which skips call [name]. A
     * passkey in CBOR is a passkey file; any other bytes that are not UTF-8
     * text are a file kept in the store.
     */
    private fun ImportPlanBuilder.entry(
        name: String,
        path: List<String>,
        bytes: ByteArray,
        isDomain: (String) -> Boolean,
        now: Instant,
    ) {
        val read = parsePassPasskeyFileOrNull(path, bytes)
            ?: decodePassEntryTextOrNull(bytes)?.let { text -> parsePassEntry(path, text) }
        if (read == null) {
            skip(ImportSkipReason.Attachment, name)
            return
        }
        // Count failed copies once per identity, independently of the first usable copy.
        val rejected = mutableSetOf<Pair<String, String>>()
        val passkeys = read.passkeys.mapNotNull { passkey ->
            val credential = passkey.toFido2CredentialsOrNull(now, passkeyCrypto)
            if (credential == null) {
                rejected += passkey.identity
                null
            } else {
                passkey to credential
            }
        }.distinctBy { it.first.identity }
        val parsed = read
            .withImportedPasskeys(passkeys.map { it.first }, rejected = rejected.size)
            .withFallbackValues(isDomain)
        skip(ImportSkipReason.Otp, name, parsed.invalidOtpCount)
        skip(ImportSkipReason.Passkey, name, parsed.invalidPasskeyCount)
        val type = when (parsed.kind) {
            ParsedPassEntry.Kind.Login -> DSecret.Type.Login
            ParsedPassEntry.Kind.SecureNote -> DSecret.Type.SecureNote
            // Its passkeys are counted above; nothing else is left.
            ParsedPassEntry.Kind.UnusablePasskeys -> return
        }
        // Only now, so that a skipped entry plans no folder.
        val meta = ImportedItemMeta(
            now = now,
            title = parsed.title,
            note = parsed.notes,
            uris = parsed.uris.mapNotNull(::importedUriOrNull),
            folderKey = folder(parsed.folders),
        )
        if (type == DSecret.Type.Login) {
            login(
                meta = meta,
                username = parsed.username,
                password = parsed.password,
                totp = parsed.totp,
                fido2Credentials = passkeys.map { it.second },
            )
        } else {
            item(meta, type)
        }
    }
}
