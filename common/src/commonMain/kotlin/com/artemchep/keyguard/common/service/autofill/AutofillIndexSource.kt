package com.artemchep.keyguard.common.service.autofill

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSecret.Uri.MatchType
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.usecase.CipherSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

internal interface AutofillIndexSource {
    val snapshots: Flow<List<CipherSnapshot>>

    /** Null means these snapshots no longer describe the current vault. */
    suspend fun visibleCiphers(snapshots: List<CipherSnapshot>): List<DSecret>?
}

/** Only observe an unlocked vault while suggestions are enabled. Stop the old writer before reconciling. */
internal suspend fun AutofillIndexRepository.sync(
    sessions: Flow<MasterSession>,
    modes: Flow<MatchType>,
    suffixVersion: String,
    source: suspend (MasterSession.Key) -> AutofillIndexSource?,
    project: suspend (List<DSecret>, MatchType) -> List<AutofillIndexItem>,
    onFailure: (String, Throwable) -> Unit,
) {
    combine(enabled, modes) { active, mode -> active to mode }
        .distinctUntilChanged()
        .collectLatest { (active, mode) ->
            val stamp = autofillIndexStamp(suffixVersion, mode)
            suspend fun reconcileIndex() {
                runCatchingNonFatal { reconcile(stamp).bind() }
                    .onFailure { onFailure("Could not clean up autofill suggestions", it) }
            }

            if (!active) {
                reconcileIndex()
                return@collectLatest
            }
            sessions.distinctUntilChanged().collectLatest { session ->
                reconcileIndex()
                if (session is MasterSession.Key) {
                    runCatchingNonFatal {
                        val current = source(session) ?: return@runCatchingNonFatal
                        syncSession(session, current, stamp, onFailure) { project(it, mode) }
                    }.onFailure { onFailure("Could not read autofill items", it) }
                }
            }
        }
}

private suspend fun AutofillIndexRepository.syncSession(
    session: MasterSession.Key,
    source: AutofillIndexSource,
    stamp: String,
    onFailure: (String, Throwable) -> Unit,
    project: suspend (List<DSecret>) -> List<AutofillIndexItem>,
) {
    var previous: List<AutofillIndexItem>? = null
    combine(source.snapshots, generations()) { ciphers, generation ->
        ciphers to generation
    }.collectLatest { (ciphers, generation) ->
        runCatchingNonFatal {
            val visible = source.visibleCiphers(ciphers) ?: return@collectLatest
            val items = project(visible)
            // A cancelled write might have committed. Only reuse a snapshot whose
            // publication completed during this same session.
            val last = previous
            previous = null
            val published = publish(items, stamp, generation, last) {
                session.session.active.value
            }.bind()
            if (published) previous = items
        }.onFailure { onFailure("Could not update autofill suggestions", it) }
    }
}
