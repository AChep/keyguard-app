package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.feature.editor.BoundRow
import com.artemchep.keyguard.feature.editor.RowFactory
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.home.vault.link.CipherLinkTarget
import com.artemchep.keyguard.feature.home.vault.link.cipherLinkTargetsByRemoteId
import com.artemchep.keyguard.feature.home.vault.model.VaultItemPresentation
import com.artemchep.keyguard.feature.home.vault.screen.toVaultItemPresentation
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.shareIn

internal data class CipherLinkPresentationContext(
    val targetsByRemoteId: Map<String, CipherLinkTarget>,
    val appIcons: Boolean,
    val websiteIcons: Boolean,
) {
    fun presentation(remoteCipherId: String): VaultItemPresentation? = targetsByRemoteId[remoteCipherId]
        ?.cipher
        ?.toVaultItemPresentation(
            appIcons = appIcons,
            websiteIcons = websiteIcons,
        )
}

internal fun createCipherLinkPresentationContextFlow(
    ciphersFlow: Flow<List<DSecret>>,
    accountIdFlow: Flow<String?>,
    appIconsFlow: Flow<Boolean>,
    websiteIconsFlow: Flow<Boolean>,
    excludedCipherId: String?,
    sharingScope: CoroutineScope,
): Flow<CipherLinkPresentationContext> = combine(
    ciphersFlow,
    accountIdFlow,
    appIconsFlow,
    websiteIconsFlow,
) { ciphers, accountId, appIcons, websiteIcons ->
    CipherLinkPresentationContext(
        targetsByRemoteId = cipherLinkTargetsByRemoteId(
            ciphers = ciphers,
            accountId = accountId,
            excludedCipherId = excludedCipherId,
        ),
        appIcons = appIcons,
        websiteIcons = websiteIcons,
    )
}
    .shareIn(
        scope = sharingScope,
        started = SharingStarted.WhileSubscribed(SHARING_STOP_TIMEOUT_MS),
        replay = 1,
    )

internal class CipherLinkRowFactory(private val presentationContextFlow: Flow<CipherLinkPresentationContext>) :
    RowFactory<EditorItem.Link, DSecret.Link> {
    override val type: String = "link"

    override fun RememberStateFlowScope.release(key: String) {
        clearPersistedFlow("$key.data")
    }

    override suspend fun RememberStateFlowScope.bind(
        key: String,
        initial: DSecret.Link?,
    ): BoundRow<EditorItem.Link, DSecret.Link> {
        val remoteCipherIdSink = mutablePersistedFlow<String?>(
            key = "$key.data",
        ) {
            initial?.remoteCipherId
        }

        fun String?.toState(context: CipherLinkPresentationContext?) = EditorItem.Link.State(
            link = this?.let(DSecret::Link),
            presentation = this?.let { remoteCipherId ->
                context?.presentation(remoteCipherId)
            },
        )

        val stateFlow = combine(
            remoteCipherIdSink,
            presentationContextFlow,
        ) { remoteCipherId, context ->
            remoteCipherId.toState(context)
        }
            .persistingStateIn(
                scope = screenScope,
                started = SharingStarted.WhileSubscribed(),
                // The link itself is known upfront, only its title has to wait
                // for the ciphers to load. Seeding the state with the link
                // keeps a save that lands before the first emission from
                // silently dropping it.
                initialValue = remoteCipherIdSink.value.toState(context = null),
            )
        val item = EditorItem.Link(
            id = key,
            state = stateFlow,
        )
        return BoundRow(item) {
            remoteCipherIdSink.value?.let(DSecret::Link)
        }
    }
}
