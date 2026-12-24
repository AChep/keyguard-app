package com.artemchep.keyguard.feature.imports.otp

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.model.canEdit
import com.artemchep.keyguard.common.service.googleauthenticator.model.OtpMigrationBatch
import com.artemchep.keyguard.common.service.googleauthenticator.model.OtpMigrationEntry
import com.artemchep.keyguard.common.service.imports.mapping.canonicalSecretOrNull

/**
 * The accounts read from the scanned QR codes, in scan order and without
 * duplicates: two accounts with the same secret are the same account.
 */
internal data class OtpMigrationCollection(
    val entries: List<OtpMigrationEntry> = emptyList(),
    /**
     * The scanned codes of every multi-code export, by its batch id.
     */
    val batches: Map<Int, Batch> = emptyMap(),
) {
    data class Batch(
        val size: Int,
        val indices: Set<Int>,
    )

    data class AddResult(
        val collection: OtpMigrationCollection,
        val addedCount: Int,
    )

    fun add(batch: OtpMigrationBatch): AddResult {
        val known = entries.mapTo(HashSet()) { it.secret }
        val added = batch.entries
            .filter { known.add(it.secret) }
        // An index outside of the batch would count as a scanned
        // code and could hide one that is missing.
        val tracked = batch.batchSize > 1 &&
                batch.batchIndex in 0 until batch.batchSize
        val batches = if (tracked) {
            val old = batches[batch.batchId]
            val new = Batch(
                size = batch.batchSize,
                indices = old?.indices.orEmpty() + batch.batchIndex,
            )
            batches + (batch.batchId to new)
        } else {
            batches
        }
        val collection = OtpMigrationCollection(
            entries = entries + added,
            batches = batches,
        )
        return AddResult(
            collection = collection,
            addedCount = added.size,
        )
    }

    /**
     * Drops the accounts with the given secrets, for example
     * because they have been imported.
     */
    fun remove(secrets: Set<String>): OtpMigrationCollection = copy(
        entries = entries.filterNot { it.secret in secrets },
    )

    /**
     * The multi-code exports with codes that are not scanned yet.
     */
    val incompleteBatches: List<Batch>
        get() = batches.values
            .filter { it.indices.size < it.size }
}

/**
 * What an account is imported into, as the user chose it.
 */
internal sealed interface OtpMigrationTarget {
    data object New : OtpMigrationTarget

    data class Existing(
        val cipherId: String,
    ) : OtpMigrationTarget
}

/**
 * The choices the user made, by the secret of the account. An account
 * without a choice keeps the defaults of [OtpMigrationVault].
 */
internal data class OtpMigrationChoices(
    val targets: Map<String, OtpMigrationTarget> = emptyMap(),
    val included: Map<String, Boolean> = emptyMap(),
) {
    /**
     * Sets the target of an account and includes it: choosing
     * where an account goes means importing it.
     */
    fun setTarget(
        secret: String,
        target: OtpMigrationTarget,
    ) = copy(
        targets = targets + (secret to target),
        included = included + (secret to true),
    )

    fun setIncluded(
        secret: String,
        included: Boolean,
    ) = copy(
        included = this.included + (secret to included),
    )

    fun remove(secrets: Set<String>) = copy(
        targets = targets - secrets,
        included = included - secrets,
    )
}

/**
 * What an account is imported into, with the
 * vault item it goes into resolved.
 */
internal sealed interface OtpMigrationResolvedTarget {
    data object New : OtpMigrationResolvedTarget

    data class Existing(
        val cipher: DSecret,
    ) : OtpMigrationResolvedTarget {
        /**
         * `true` if the item has another one-time
         * password that the import replaces.
         */
        fun replaces(entry: OtpMigrationEntry): Boolean {
            cipher.login?.totpRaw
                ?: return false
            // An item with a one-time password Keyguard can't
            // read has its value replaced as well.
            val token = cipher.login.totp?.token
            return token == null || token.codesKey() != entry.token.codesKey()
        }
    }
}

/**
 * What the codes of a token depend on: the token
 * without its spelling, label and issuer.
 */
private fun TotpToken.codesKey(): TotpToken = when (this) {
    is TotpToken.TotpAuth -> copy(
        keyBase32 = canonicalSecretOrNull() ?: keyBase32,
        raw = "",
        username = null,
        issuer = null,
    )

    is TotpToken.HotpAuth -> copy(
        keyBase32 = canonicalSecretOrNull() ?: keyBase32,
        raw = "",
    )

    is TotpToken.SteamAuth -> copy(
        keyBase32 = canonicalSecretOrNull() ?: keyBase32,
        raw = "",
    )

    is TotpToken.MobileAuth -> copy(
        raw = "",
        username = null,
        issuer = null,
    )
}

/**
 * The items an account can be added to: live logins the user can edit.
 */
internal fun List<DSecret>.otpMigrationTargets(): List<DSecret> = filter {
    it.deletedDate == null && it.type == DSecret.Type.Login && it.canEdit()
}

/**
 * The vault, as the import sees it: the logins it can add a one-time
 * password to, and which secrets the vault already holds.
 */
internal data class OtpMigrationVault(
    val editableLoginsById: Map<String, DSecret> = emptyMap(),
    /**
     * An item that already holds the secret, by
     * the secret.
     */
    val ciphersBySecret: Map<String, DSecret> = emptyMap(),
) {
    companion object {
        fun of(ciphers: List<DSecret>): OtpMigrationVault {
            val alive = ciphers
                .filter { it.deletedDate == null }
            val editableLoginsById = ciphers
                .otpMigrationTargets()
                .associateBy { it.id }
            val ciphersBySecret = mutableMapOf<String, DSecret>()
            alive.forEach { cipher ->
                val secret = cipher.login?.totp?.token?.canonicalSecretOrNull()
                    ?: return@forEach
                ciphersBySecret.getOrPut(secret) { cipher }
            }
            return OtpMigrationVault(
                editableLoginsById = editableLoginsById,
                ciphersBySecret = ciphersBySecret,
            )
        }
    }

    /**
     * Resolves the [target] the user chose for an account. Without a
     * choice, or when the chosen item is gone, it becomes a new item.
     */
    fun resolve(
        target: OtpMigrationTarget?,
    ): OtpMigrationResolvedTarget = (target as? OtpMigrationTarget.Existing)
        ?.let { editableLoginsById[it.cipherId] }
        ?.let(OtpMigrationResolvedTarget::Existing)
        ?: OtpMigrationResolvedTarget.New

    /**
     * Whether the [entry] is imported. Without a choice, an account
     * is imported unless the vault already holds its secret.
     */
    fun isIncluded(
        entry: OtpMigrationEntry,
        choices: OtpMigrationChoices,
    ): Boolean = choices.included[entry.secret]
        ?: (entry.secret !in ciphersBySecret)
}

/**
 * The writes an import makes.
 */
internal data class OtpMigrationCommit(
    val create: List<OtpMigrationEntry>,
    /**
     * The account to add to an existing item, by the id of the item.
     */
    val update: Map<String, Update>,
    /**
     * How many of the [update]s replace a different one-time password.
     */
    val replaceCount: Int,
) {
    val count: Int get() = create.size + update.size

    data class Update(
        val entry: OtpMigrationEntry,
        /**
         * The one-time password the item holds now. The import
         * writes only if the item still holds it.
         */
        val expectedTotp: String?,
    )

    companion object {
        fun of(
            entries: List<OtpMigrationEntry>,
            choices: OtpMigrationChoices,
            vault: OtpMigrationVault,
        ): OtpMigrationCommit {
            val create = mutableListOf<OtpMigrationEntry>()
            val update = linkedMapOf<String, Update>()
            var replaceCount = 0
            entries.forEach { entry ->
                if (!vault.isIncluded(entry, choices)) {
                    return@forEach
                }
                when (val target = vault.resolve(choices.targets[entry.secret])) {
                    OtpMigrationResolvedTarget.New -> create += entry
                    is OtpMigrationResolvedTarget.Existing -> {
                        // An item holds one one-time password: the first
                        // account aimed at it wins, the rest stay behind.
                        val cipherId = target.cipher.id
                        if (cipherId in update) {
                            return@forEach
                        }
                        update[cipherId] = Update(
                            entry = entry,
                            expectedTotp = target.cipher.login?.totpRaw,
                        )
                        if (target.replaces(entry)) {
                            replaceCount += 1
                        }
                    }
                }
            }
            return OtpMigrationCommit(
                create = create,
                update = update,
                replaceCount = replaceCount,
            )
        }
    }
}

internal fun OtpMigrationCommit.toSummary() = OtpMigrationImportState.Summary(
    createCount = create.size,
    updateCount = update.size,
    replaceCount = replaceCount,
)

internal fun OtpMigrationCollection.Batch.toProgress() = OtpMigrationImportState.BatchProgress(
    scanned = indices.size,
    total = size,
)
