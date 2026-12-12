package com.artemchep.keyguard.feature.decorator

import com.artemchep.keyguard.common.service.backup.FixedDateFormatter
import com.artemchep.keyguard.feature.attachments.SelectableItemState
import com.artemchep.keyguard.feature.send.ComparatorHolder
import com.artemchep.keyguard.feature.send.SendItem
import com.artemchep.keyguard.feature.send.createSendListSortDecorator
import com.artemchep.keyguard.feature.send.search.AlphabeticalSendSort
import com.artemchep.keyguard.feature.send.toVaultListItem
import com.artemchep.keyguard.test.createSend
import com.artemchep.keyguard.test.testCopyText
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest

class TitleSectionGroupingTest {
    private val originalLocale = Locale.getDefault()

    @BeforeTest
    fun setLocale() {
        Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
    }

    @AfterTest
    fun resetLocale() {
        Locale.setDefault(originalLocale)
    }

    @Test
    fun `reversed sends merge initials without reversing the contents a second time`() = runTest {
        val localState = MutableStateFlow(
            SendItem.Item.LocalState(
                SendItem.Item.OpenedState(false),
                SelectableItemState(selecting = false, selected = false, onClick = null, onLongClick = null),
            ),
        )
        val titles = listOf("微信", "北京", "Work", "Bank")
        val sends = List(24) { index ->
            createSend(id = "$index", name = titles[index / 6]).toVaultListItem(
                copy = testCopyText(),
                appIcons = false,
                websiteIcons = false,
                dateFormatter = FixedDateFormatter,
                localStateFlow = localState,
                onClick = { SendItem.Item.Action.Go {} },
            )
        }
        val rows = mutableListOf<SendItem>()
        sends.forEachWithDecorUniqueSectionsOnly(
            decorator = createSendListSortDecorator(
                orderConfig = ComparatorHolder(AlphabeticalSendSort, reversed = true),
                itemCount = sends.size,
                dateFormatter = FixedDateFormatter,
            ),
            tag = "SendList",
            provideItemId = SendItem::id,
            onItem = { rows += it },
        )
        assertEquals(listOf("W", "B"), rows.filterIsInstance<SendItem.Section>().map { it.text })
        assertEquals(
            sends.take(6) + sends.subList(12, 18) + sends.subList(6, 12) + sends.takeLast(6),
            rows.filterIsInstance<SendItem.Item>(),
        )
    }

    @Test
    fun `ranked directory results retain score order and first row identity`() = runTest {
        val items = listOf("微信", "Bank", "Work", "北京", "微信支付")
        val rows = mutableListOf<String>()
        items.forEachWithDecor(
            decorator = ItemDecoratorTitle<String, String>(
                selector = { it },
                ranked = true,
                factory = { _, _, first -> "section:$first" },
            ),
            onSection = { rows += it },
            onItem = { rows += it },
        )
        assertEquals(items.flatMap { listOf("section:$it", it) }, rows)
    }
}
