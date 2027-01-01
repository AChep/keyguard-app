package com.artemchep.keyguard.feature.home.vault.screen.content

import com.artemchep.keyguard.common.model.TotpCode
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.attachments.model.AttachmentItem
import com.artemchep.keyguard.feature.detail.DetailAvatars
import com.artemchep.keyguard.feature.detail.detailLookup
import com.artemchep.keyguard.feature.favicon.GravatarUrl
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock

/**
 * At most one login and one set of attachments belong to the selected revision.
 * Building rows again (even from two collectors) must reuse their observations.
 * The owner cancels [scope] when the revision or its permissions change.
 */
internal class CipherLiveRows(val scope: CoroutineScope) {
    private val mutex = Mutex()
    private var code: StateFlow<VaultViewItem.Totp.LocalState>? = null
    private var avatar: StateFlow<GravatarUrl?>? = null
    private var badges: List<StateFlow<VaultViewItem.Value.Badge?>>? = null
    private val attachments = mutableMapOf<String, AttachmentItem>()

    fun isCurrent() = scope.coroutineContext.job.isActive

    fun runIfCurrent(block: () -> Unit) {
        if (isCurrent()) block()
    }

    suspend fun totp(observe: Flow<VaultViewItem.Totp.LocalState>) = mutex.withLock {
        code ?: observe.stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(replayExpirationMillis = 0),
            initialValue = VaultViewItem.Totp.LocalState(),
        ).also { code = it }
    }

    /** A shortcut can start a row that is offscreen, or join the visible countdown. */
    fun copyCode(copy: CopyText) {
        scope.launch {
            val stream = mutex.withLock { code } ?: return@launch
            stream.filter { it.code != null || it.failed }.take(1).collect { state ->
                val current = state.code ?: return@collect
                runForCode(current) { copy.copy(current.code, false, CopyText.Type.OTP) }
            }
        }
    }

    fun runForCode(
        value: TotpCode,
        block: () -> Unit,
    ) {
        val expiration = (value.counter as? TotpCode.TimeBasedCounter)?.expiration
        if (code?.value?.code !== value || (expiration != null && expiration <= Clock.System.now())) return
        runIfCurrent(block)
    }

    suspend fun avatar(
        avatars: DetailAvatars,
        email: String,
    ) = mutex.withLock {
        avatar ?: avatars.observe(scope, email).also { avatar = it }
    }

    suspend fun passwordBadges(
        strength: suspend () -> VaultViewItem.Value.Badge?,
        leak: (suspend () -> VaultViewItem.Value.Badge?)?,
    ) = mutex.withLock {
        badges ?: listOfNotNull(strength, leak).map { scope.detailLookup(it) }.also { badges = it }
    }

    suspend fun attachment(
        id: String,
        create: suspend () -> AttachmentItem,
    ) = mutex.withLock {
        attachments.getOrPut(id) { create() }
    }
}
