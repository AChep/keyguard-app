package com.artemchep.keyguard.apple.send

import androidx.compose.ui.unit.dp
import arrow.core.Either
import com.artemchep.keyguard.common.model.TotpCode
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.service.clipboard.ClipboardService
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.GetTotpCodeWithOffset
import com.artemchep.keyguard.core.store.bitwarden.BitwardenSend
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.feature.send.view.SendViewState
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.totp.formatCode2
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SendDetailSnapshotsTest {
    @Test
    fun badgesAndActionsFollowCodesUntilTheSendChangesOrCloses() = runTest {
        val codes = CodeSource()
        val invoked = mutableListOf<String>()
        val localState = codes.values.map { result ->
            result.getOrNull()?.let { code ->
                actionsForCode(code, invoked)
            } ?: emptyLocalState
        }.stateIn(backgroundScope, SharingStarted.WhileSubscribed(1000), emptyLocalState)
        val item = VaultViewItem.Totp(
            id = "item.content.login.totp",
            copy = unusedCopy,
            title = "One-time password",
            elevation = 1.dp,
            totp = assertNotNull(TotpToken.parse("KEYGUARDFIXTURE2").getOrNull()),
            localStateFlow = localState,
        )
        val itemSend = state(listOf(item))
        val states = MutableStateFlow(itemSend)
        val frames = mutableListOf<Pair<SendDetailSnapshot, SendDetailActions>>()
        val badges = mutableListOf<SendDetailTotpSnapshot?>()
        val observation = backgroundScope.launch {
            launch { states.sendDetailSnapshots(LeContext()).collect { frames += it } }
            launch { states.sendDetailTotp(codes).collect { badges += it } }
        }
        runCurrent()

        fun assertCode(expected: String) {
            val (snapshot, actions) = frames.last()
            val row = snapshot.items.single()
            val badge = assertNotNull(badges.last()?.states?.get(row.id))
            assertFalse(badge.isLoading)
            assertTrue(badge.isTimeBased)
            assertEquals(expected, badge.codeRaw)
            row.actions.forEach { actions.items.getValue(it.id).invoke() }
            assertEquals(listOf("copy $expected", "share $expected"), invoked.takeLast(2))
        }
        assertCode("123456")

        // Advance past WhileSubscribed's stop timeout before rotating the code.
        val frameCount = frames.size
        val badgeCount = badges.size
        advanceTimeBy(2000)
        runCurrent()
        assertEquals(frameCount, frames.size)
        assertTrue(badges.size > badgeCount)
        codes.values.value = Either.Right(code("654321"))
        runCurrent()
        assertCode("654321")

        // Both badge generation and the WhileSubscribed action producer stay active.
        assertEquals(2, codes.values.subscriptionCount.value)
        codes.values.value = Either.Left(IllegalArgumentException("Invalid OTP"))
        runCurrent()
        assertTrue(assertNotNull(badges.last()).states.values.single().isError)
        assertTrue(frames.last().second.items.isEmpty())

        states.value = state(emptyList())
        runCurrent()
        advanceTimeBy(1001)
        runCurrent()
        assertTrue(frames.last().first.items.isEmpty())
        assertEquals(0, codes.values.subscriptionCount.value)

        codes.values.value = Either.Right(code("987654"))
        states.value = itemSend
        runCurrent()
        assertCode("987654")
        observation.cancel()
        advanceTimeBy(1001)
        runCurrent()
        assertEquals(0, codes.values.subscriptionCount.value)
    }

    @Test
    fun sendsWithoutTotpAndMissingStatesEmitWithoutRequestingCodes() = runTest {
        val noCodes = object : GetTotpCodeWithOffset {
            override fun invoke(token: TotpToken, offset: Int): Flow<Either<Throwable, TotpCode>> =
                error("No OTP row should request a code")
        }
        suspend fun snapshot(state: SendViewState): SendDetailSnapshot {
            flowOf(state).sendDetailTotp(noCodes).first()
            return flowOf(state).sendDetailSnapshots(LeContext()).first().first
        }

        assertTrue(snapshot(SendViewState()).isLoading)
        assertTrue(snapshot(SendViewState(SendViewState.Content.NotFound)).notFound)
        val textSend = snapshot(state(listOf(VaultViewItem.Value(id = "text", title = null, value = "Shared text"))))
        assertFalse(textSend.isLoading)
        assertEquals("Shared text", textSend.items.single().text)
    }

    private class CodeSource : GetTotpCodeWithOffset {
        val values = MutableStateFlow<Either<Throwable, TotpCode>>(Either.Right(code("123456")))

        override fun invoke(token: TotpToken, offset: Int): Flow<Either<Throwable, TotpCode>> = values
    }

    private fun actionsForCode(code: TotpCode, invoked: MutableList<String>) = VaultViewItem.Totp.LocalState(
        codes = code.formatCode2(),
        dropdown = persistentListOf(
            FlatItemAction(
                id = "copy",
                title = TextHolder.Value("Copy code"),
                type = FlatItemAction.Type.COPY,
                onClick = { invoked += "copy ${code.code}" },
            ),
            FlatItemAction(
                id = "share",
                title = TextHolder.Value("Share code"),
                onClick = { invoked += "share ${code.code}" },
            ),
        ),
    )

    private suspend fun state(items: List<VaultViewItem>) = SendViewState(
        SendViewState.Content.Cipher(
            data = BitwardenSend(
                accountId = "account",
                sendId = "send",
                accessId = "access",
                revisionDate = Clock.System.now(),
                service = BitwardenService(),
                name = "Send",
                notes = null,
                accessCount = 0,
                type = BitwardenSend.Type.Item,
            ).toDomain(),
            icon = VaultItemIcon.TextIcon("S"),
            synced = true,
            onCopy = null,
            onShare = null,
            onEdit = null,
            actions = emptyList(),
            items = items,
        ),
    )

    private companion object {
        val emptyLocalState = VaultViewItem.Totp.LocalState(persistentListOf(), persistentListOf())
        val unusedCopy = CopyText(
            clipboardService = object : ClipboardService {
                override fun setPrimaryClip(value: String, concealed: Boolean) = error("Unused")
                override fun clearPrimaryClip() = error("Unused")
                override fun hasCopyNotification() = true
            },
            translator = TranslatorScope.of(LeContext()),
            onMessage = {},
        )

        fun code(value: String): TotpCode {
            val now = Clock.System.now()
            return TotpCode(
                code = value,
                counter = TotpCode.TimeBasedCounter(now, now + 30.seconds, 30.seconds),
            )
        }
    }
}
