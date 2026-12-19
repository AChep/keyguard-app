package com.artemchep.keyguard.feature.home.vault.screen

import com.artemchep.keyguard.common.service.backup.FixedDateFormatter
import com.artemchep.keyguard.feature.home.vault.VaultRoute
import com.artemchep.keyguard.feature.home.vault.model.VaultItem2
import com.artemchep.keyguard.feature.home.vault.search.createItem
import com.artemchep.keyguard.feature.home.vault.search.engine.DefaultSearchTokenizer
import com.artemchep.keyguard.feature.home.vault.search.query.compiler.DefaultVaultSearchQueryCompiler
import com.artemchep.keyguard.feature.home.vault.search.query.parser.DefaultVaultSearchParser
import com.artemchep.keyguard.feature.home.vault.search.sort.AlphabeticalSort
import com.artemchep.keyguard.feature.home.vault.search.sort.LastModifiedSort
import com.artemchep.keyguard.test.createSecret
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest

class VaultPinyinSectionsTest {
    private val originalLocale = Locale.getDefault()
    private val order = ComparatorHolder(AlphabeticalSort, favourites = true)
    private val titles = listOf("123", "Apple", "Bank", "阿里", "哔哩哔哩", "北京", "重庆", "微信")
    private val items = titles.flatMap { title ->
        List(3) { createItem(createSecret(id = "$title$it")) }
    }

    @BeforeTest
    fun setLocale() {
        Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
    }

    @AfterTest
    fun resetLocale() {
        Locale.setDefault(originalLocale)
    }

    @Test
    fun `mixed scripts share one header per initial and keep the order inside each section`() = runTest {
        val groups = listOf(
            "#" to listOf("123"),
            "A" to listOf("Apple", "阿里"),
            "B" to listOf("Bank", "哔哩哔哩", "北京"),
            "C" to listOf("重庆"),
            "W" to listOf("微信"),
        )
        val favourite = createItem(createSecret("置顶", favorite = true))
        val suggestion = createItem(createSecret("建议"))
        for (reversed in listOf(false, true)) {
            val rows = decorateVaultItems(
                list = listOf(favourite) + if (reversed) items.reversed() else items,
                preferredList = listOf(suggestion),
                orderConfig = order.copy(reversed = reversed),
                queryConfig = null,
                dateFormatter = FixedDateFormatter,
            )
            val expected = buildList {
                add(suggestion.id)
                add(VAULT_PREFERRED_ID_PREFIX + "end")
                add(favourite.id)
                for ((key, names) in if (reversed) groups.reversed() else groups) {
                    add("decorator.title.$key")
                    val ids = names.flatMap { name -> List(3) { "$name$it" } }
                    addAll(if (reversed) ids.reversed() else ids)
                }
            }
            assertEquals(expected, rows.map { it.id })
        }
    }

    @Test
    fun `short lists and scored searches keep their input order without sections`() = runTest {
        val short = items.take(23)
        assertEquals(short, decorateVaultItems(short, null, order, null, FixedDateFormatter))
        val query = DefaultVaultSearchQueryCompiler(DefaultSearchTokenizer()).compile(
            DefaultVaultSearchParser().parse("bank"),
            VaultRoute.Args.SearchBy.ALL,
        )
        assertEquals(items, decorateVaultItems(items, null, order, query, FixedDateFormatter))
    }

    @Test
    fun `other sort modes and locales keep existing headers`() = runTest {
        val byDate = order.copy(comparator = LastModifiedSort)
        val dated = decorateVaultItems(items, null, byDate, null, FixedDateFormatter)
        assertEquals(items, dated.drop(1))
        for (locale in listOf(Locale.TRADITIONAL_CHINESE, Locale.ENGLISH, Locale.JAPANESE)) {
            Locale.setDefault(locale)
            val rows = decorateVaultItems(items, null, order, null, FixedDateFormatter)
            assertEquals(
                listOf("#", "A", "B", "阿", "哔", "北", "重", "微").map { "decorator.title.$it" },
                rows.filterIsInstance<VaultItem2.Section>().map { it.id },
            )
        }
    }
}
