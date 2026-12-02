package com.artemchep.keyguard.feature.attachments

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentStatus
import com.artemchep.keyguard.feature.attachments.model.AttachmentOfflineActions
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewRouteFactoryDefault
import com.artemchep.keyguard.test.TestTranslator
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AttachmentOfflineActionTest {
    @Test
    fun `not pinned attachment offers make available offline`() {
        val actions = actions(OfflineAttachmentStatus.None)

        assertEquals(
            listOf(MAKE_AVAILABLE_OFFLINE),
            actions.offlineIds(),
        )
    }

    @Test
    fun `pinned attachment offers remove offline copy`() {
        val statuses = listOf(
            OfflineAttachmentStatus.Saving(),
            OfflineAttachmentStatus.Saving(downloaded = 1L, total = 2L),
            OfflineAttachmentStatus.Available,
        )
        statuses.forEach { status ->
            assertEquals(
                listOf(REMOVE_OFFLINE_COPY),
                actions(status).offlineIds(),
                "$status",
            )
        }
    }

    @Test
    fun `failed copy offers retry`() {
        assertEquals(
            listOf(REMOVE_OFFLINE_COPY, RETRY_OFFLINE),
            actions(OfflineAttachmentStatus.Failed).offlineIds(),
        )
    }

    @Test
    fun `attachment without an offline copy has no offline actions`() {
        // Send files and pending uploads pass nothing.
        val actions = foo(
            translatorScope = TestTranslator,
            vaultViewRouteFactory = VaultViewRouteFactoryDefault,
            fileName = "file.txt",
            status = FooStatus.None,
            launchViewCipherData = null,
            downloadIo = {},
            removeIo = {},
            navigate = {},
        )

        assertEquals(emptyList(), actions.offlineIds())
        // No empty offline section, so no stray divider.
        assertEquals(emptyList(), actions.filterIsInstance<ContextItem.Section>())
    }

    @Test
    fun `offline actions keep the download actions unchanged`() {
        val withoutOffline = foo(
            translatorScope = TestTranslator,
            vaultViewRouteFactory = VaultViewRouteFactoryDefault,
            fileName = "file.txt",
            status = FooStatus.None,
            launchViewCipherData = null,
            downloadIo = {},
            removeIo = {},
            navigate = {},
        ).filterIsInstance<FlatItemAction>()
        val withOffline = actions(OfflineAttachmentStatus.None)

        assertEquals(
            withoutOffline.map { it.id },
            withOffline.map { it.id } - MAKE_AVAILABLE_OFFLINE,
        )
        // The row buttons pick the first download or view action;
        // the offline actions must never take that place.
        withOffline
            .filter { it.id in OFFLINE_IDS }
            .forEach { assertNull(it.type, it.id) }
    }

    @Test
    fun `offline actions run their own io`() {
        val pinned = CompletableDeferred<Unit>()
        val unpinned = CompletableDeferred<Unit>()
        val retried = CompletableDeferred<Unit>()
        fun click(status: OfflineAttachmentStatus, id: String) = actions(
            status = status,
            pin = { pinned.complete(Unit) },
            unpin = { unpinned.complete(Unit) },
            retry = { retried.complete(Unit) },
        )
            .first { it.id == id }
            .onClick!!
            .invoke()

        click(OfflineAttachmentStatus.None, MAKE_AVAILABLE_OFFLINE)
        click(OfflineAttachmentStatus.Available, REMOVE_OFFLINE_COPY)
        click(OfflineAttachmentStatus.Failed, RETRY_OFFLINE)
        runBlocking {
            withTimeout(5_000L) {
                pinned.await()
                unpinned.await()
                retried.await()
            }
        }
    }

    private fun actions(
        status: OfflineAttachmentStatus,
        pin: IO<Unit> = {},
        unpin: IO<Unit> = {},
        retry: IO<Unit> = {},
    ) = foo(
        translatorScope = TestTranslator,
        vaultViewRouteFactory = VaultViewRouteFactoryDefault,
        fileName = "file.txt",
        status = FooStatus.None,
        launchViewCipherData = null,
        downloadIo = {},
        removeIo = {},
        offline = AttachmentOfflineActions(
            status = status,
            pin = pin,
            unpin = unpin,
            retry = retry,
        ),
        navigate = {},
    ).filterIsInstance<FlatItemAction>()

    @JvmName("offlineIdsOfContextItems")
    private fun List<ContextItem>.offlineIds() = filterIsInstance<FlatItemAction>().offlineIds()

    private fun List<FlatItemAction>.offlineIds() = mapNotNull { it.id }
        .filter { it in OFFLINE_IDS }

    private companion object {
        const val MAKE_AVAILABLE_OFFLINE = "attachment.makeAvailableOffline"
        const val REMOVE_OFFLINE_COPY = "attachment.removeOfflineCopy"
        const val RETRY_OFFLINE = "attachment.retryOffline"

        val OFFLINE_IDS = setOf(
            MAKE_AVAILABLE_OFFLINE,
            REMOVE_OFFLINE_COPY,
            RETRY_OFFLINE,
        )
    }
}
