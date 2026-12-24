package com.artemchep.keyguard.android.autofill

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.AutofillTarget
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.LinkInfoAndroid
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.service.autofill.AutofillIndexItem
import com.artemchep.keyguard.common.service.autofill.AutofillIndexRepository
import com.artemchep.keyguard.common.service.autofill.AutofillIndexSource
import com.artemchep.keyguard.common.service.autofill.autofillIndexStamp
import com.artemchep.keyguard.common.service.autofill.sync
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.logging.postFailure
import com.artemchep.keyguard.common.service.tld.TldService
import com.artemchep.keyguard.common.usecase.CipherSnapshot
import com.artemchep.keyguard.common.usecase.CipherSnapshotKey
import com.artemchep.keyguard.common.usecase.GetAutofillDefaultMatchDetection
import com.artemchep.keyguard.common.usecase.GetCipherSnapshots
import com.artemchep.keyguard.common.usecase.GetVaultSession
import com.artemchep.keyguard.common.usecase.blocksFill
import com.artemchep.keyguard.copy.LinkInfoExtractorAndroid
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.di.resolve
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AutofillIndex(
    private val repository: AutofillIndexRepository,
    private val getVaultSession: GetVaultSession,
    private val getDefaultMode: GetAutofillDefaultMatchDetection,
    private val androidExtractor: LinkInfoExtractorAndroid,
    private val blockCheck: AutofillUrlBlockCheck,
    private val log: LogRepository,
    private val tldService: TldService,
) {
    private val matcher = AutofillIndexMatcher(tldService)

    internal fun observeChanges(db: Database): IO<Unit> = repository.observeChanges(db) {
        log.postFailure(TAG, "Could not invalidate autofill suggestions", it)
    }

    fun launch(scope: CoroutineScope) = scope.launch(Dispatchers.Default) {
        repository.sync(
            sessions = getVaultSession(),
            modes = getDefaultMode(),
            suffixVersion = tldService.version,
            source = MasterSession.Key::indexSource,
            project = matcher::items,
            onFailure = { message, error -> log.postFailure(TAG, message, error) },
        )
    }

    internal suspend fun suggestions(target: AutofillTarget): List<AutofillIndexItem> =
        runCatchingNonFatal {
            if (!repository.enabled.first()) return emptyList()
            val query = query(target) ?: return emptyList()
            val stamp = autofillIndexStamp(tldService.version, getDefaultMode().first())
            val items = repository.matching(query.targets, stamp).bind()
            query.suggestions(items, target.hints)
        }.getOrElse {
            log.postFailure(TAG, "Could not read autofill suggestions", it)
            emptyList()
        }

    /**
     * A cached label is never authority to fill. Check the direct link again
     * (a fuzzy match is insufficient), then apply the unlocked vault's rules.
     */
    internal suspend fun resolve(
        session: MasterSession.Key,
        selection: AutofillIndexSelection,
    ): DSecret? {
        if (!repository.enabled.first()) return null
        return autofillVaultOpenFlow(session).firstOrNull()?.let { vault ->
            val target = selection.structure.toAutofillTarget()
            val source = session.indexSource() ?: return@let null
            val current = source.visibleCiphers(source.snapshots.first()) ?: return@let null
            selection.findIn(current)?.takeIf { cipher ->
                blockCheck.matching(target, vault.urlBlocks).none { it.blocksFill } &&
                        stillMatches(selection, target, cipher) &&
                        // Check only this login so other items cannot push it out of the top ten.
                        vault.suggestions(target, listOf(cipher)).isNotEmpty() &&
                        session.session.active.value && repository.enabled.first()
            }
        }
    }

    private suspend fun stillMatches(
        selection: AutofillIndexSelection,
        target: AutofillTarget,
        cipher: DSecret,
    ): Boolean {
        val query = query(target) ?: return false
        val items = matcher.items(listOf(cipher), getDefaultMode().first())
        val current = query.suggestions(items, target.hints).singleOrNull()
        return current?.select(selection.structure) == selection
    }

    private suspend fun query(target: AutofillTarget) = matcher.query(target) { app ->
        val info = androidExtractor.extractInfo(app).bind()
        (info as? LinkInfoAndroid.Installed)?.signingCertificates
    }

    private companion object {
        const val TAG = "AutofillIndex"
    }
}

private suspend fun MasterSession.Key.indexSource(): IndexSource? = session.resolve {
    get<VaultDatabaseManager>() to get<GetCipherSnapshots>()
}?.let { (manager, snapshots) -> IndexSource(manager.get().bind(), snapshots) }

private class IndexSource(
    private val db: Database,
    getSnapshots: GetCipherSnapshots,
) : AutofillIndexSource {
    override val snapshots = getSnapshots()

    /** Never pair replayed ciphers with a newer generation of the vault. */
    override suspend fun visibleCiphers(snapshots: List<CipherSnapshot>) = withContext(Dispatchers.IO) {
        db.transactionWithResult {
            val keys = db.cipherQueries.getCipherSnapshotKeys(::CipherSnapshotKey).executeAsList()
            val visibleAccounts = db.profileQueries.get().executeAsList()
                .filterNot { it.data_.hidden }
                .mapTo(mutableSetOf()) { it.accountId }
            visibleIndexCiphers(snapshots, keys, visibleAccounts)
        }
    }
}

internal fun visibleIndexCiphers(
    snapshots: List<CipherSnapshot>,
    currentKeys: List<CipherSnapshotKey>,
    visibleAccounts: Set<String>,
): List<DSecret>? {
    if (snapshots.size != currentKeys.size) return null
    val keys = currentKeys.toHashSet()
    return snapshots.takeIf { it.all { snapshot -> snapshot.key in keys } }
        ?.mapNotNull { it.cipher.takeIf { cipher -> cipher.accountId in visibleAccounts } }
}
