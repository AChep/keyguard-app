@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package com.artemchep.keyguard.feature.auth.nativeaccount.collections

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.feature.auth.nativeaccount.people.NativePersonAvatar
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.nodeWithTextOrNull
import com.artemchep.keyguard.ui.texts
import com.artemchep.keyguard.ui.withScene
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a screen reader finds on the collections' screens, and how they fit a large font. */
@Suppress("TooManyFunctions") // The cases, and what they show.
class NativeCollectionsSceneTest {
    private val avatars = listOf("Al", "Jo", "Ro").map { NativePersonAvatar(it, it) }.toPersistentList()

    private val family = NativeCollectionRowState(
        id = "family",
        name = "Family",
        text = "8 items",
        readers = avatars,
        readersText = "3 people",
        onClick = {},
    )

    private val work = family.copy(
        id = "work",
        name = "Work",
        text = "1 item",
        readers = persistentListOf(),
        readersText = "Only you",
    )

    private fun person(
        name: String,
        level: String,
        badge: String? = null,
        levels: ImmutableList<ContextItem> = persistentListOf(),
    ) = NativeCollectionState.Person(
        id = name,
        name = name,
        avatar = avatars.first(),
        badge = badge,
        level = level,
        levels = levels,
    )

    /** What the level of a person can change to. */
    private val levels = buildContextItems {
        section {
            this += FlatItemAction(title = TextHolder.Value("Can edit"), selected = true, onClick = {})
            this += FlatItemAction(title = TextHolder.Value("Can view"), onClick = {})
        }
        section {
            this += FlatItemAction(title = TextHolder.Value("Revoke access"), danger = true, onClick = {})
        }
    }

    private fun state(vararg people: NativeCollectionState.Person) = NativeCollectionState(
        name = "Family",
        title = "Who has access",
        itemsText = "8 items",
        onItems = {},
        people = people.toList().toPersistentList(),
    )

    private fun SemanticsNode.described() = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

    private fun ImageComposeScene.buttons() = mergedNodes()
        .filter { SemanticsActions.OnClick in it.config }

    private fun SemanticsNode.child(text: String): SemanticsNode? =
        if (text in texts()) this else children.firstNotNullOfOrNull { it.child(text) }

    @Test
    fun `a collection reads as one item with its name, count and who reads it`() {
        withScene({
            NativeCollectionsCard(
                NativeCollectionsCardState.Content(
                    title = "2 collections",
                    rows = persistentListOf(family, work),
                    onCreate = {},
                    onShowAll = null,
                ),
            )
        }) {
            val (create, first, second) = buttons()
            assertEquals(1, create.described().size)
            assertEquals(listOf("Family", "8 items"), first.texts())
            // The avatars say nothing of their own.
            assertEquals(listOf("3 people"), first.described())
            assertEquals(listOf("Work", "1 item", "Only you"), second.texts())
            assertEquals(3, buttons().size)
            // The button is as easy to hit as the rows.
            assertTrue(create.touchBoundsInRoot.height >= 48f, create.touchBoundsInRoot.toString())
        }
    }

    @Test
    fun `the card adapts to its pane and keeps the odd last row full width`() {
        val card = NativeCollectionsCardState.Content(
            title = "3 collections",
            rows = persistentListOf(family, work, family.copy(id = "travel", name = "Travel")),
            onCreate = null,
            onShowAll = null,
        )
        fun checkLayout(
            width: Int,
            fontScale: Float,
            sideBySide: Boolean,
        ) {
            withScene({
                CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                    Box(Modifier.size(width.dp, 700.dp)) { NativeCollectionsCard(card) }
                }
            }) {
                val (first, second, third) = buttons().map { it.boundsInRoot }
                assertEquals(sideBySide, first.top == second.top)
                assertEquals(first.left, third.left)
                assertEquals(second.right, third.right)
                assertTrue(third.top >= second.bottom)
            }
        }
        checkLayout(400, 1f, false)
        checkLayout(600, 1f, true)
        checkLayout(600, 1.5f, false)
    }

    @Test
    fun `the full height of both collection cells is clickable when one title wraps`() {
        val long = family.copy(name = "Travel documents and reservations for the whole family")
        val card = NativeCollectionsCardState.Content(
            title = "2 collections",
            rows = persistentListOf(long, work),
            onCreate = null,
            onShowAll = null,
        )
        withScene({ Box(Modifier.size(600.dp, 700.dp)) { NativeCollectionsCard(card) } }) {
            val (first, second) = buttons().map { it.boundsInRoot }
            assertEquals(first.top, second.top)
            assertEquals(first.bottom, second.bottom)
        }
    }

    @Test
    fun `a card without a button has only its rows to click`() {
        val card = NativeCollectionsCardState.Content(
            title = "2 collections",
            rows = persistentListOf(family),
            onCreate = null,
            onShowAll = null,
        )
        withScene({ NativeCollectionsCard(card) }) {
            assertEquals(listOf(listOf("Family", "8 items")), buttons().map { it.texts() })
        }
        withScene({ NativeCollectionsCard(NativeCollectionsCardState.Empty("Nothing yet")) }) {
            assertNotNull(nodeWithTextOrNull("Nothing yet"))
            assertEquals(emptyList(), buttons())
        }
    }

    @Test
    fun `the owner alone sees no list of people`() {
        withScene({ NativeCollectionContent(Loadable.Ok(state(person("Alex", "Owner", "You")))) }) {
            assertNotNull(nodeWithTextOrNull("Who has access"))
            assertNull(nodeWithTextOrNull("Alex"))
        }
    }

    @Composable
    private fun Phone(
        fontScale: Float,
        content: @Composable () -> Unit,
    ) {
        CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
            Box(Modifier.size(400.dp, 700.dp)) { content() }
        }
    }

    @Test
    fun `a long access level moves below the name`() {
        val level = "Waiting for the other devices to finish syncing"
        assertLevelFits(person("Jordan", level), fontScale = 1f, below = true)
    }

    @Test
    fun `a large font puts the level under the name, and cuts neither`() {
        val long = "Alexandra Konstantinopolskaya"
        // As a text, and as the button that changes it.
        listOf(persistentListOf(), levels).forEach { menu ->
            listOf(1f to false, 1.6f to true).forEach { (fontScale, below) ->
                assertLevelFits(person(long, "Can edit", levels = menu), fontScale, below)
            }
        }
    }

    private fun assertLevelFits(
        person: NativeCollectionState.Person,
        fontScale: Float,
        below: Boolean,
    ) {
        val long = person.name
        withScene({
            Phone(fontScale) {
                NativeCollectionContent(Loadable.Ok(state(person("Jo", "Owner", "You"), person)))
            }
        }) {
            assertEquals(listOf(long, person.level), nodeWithText(long).texts())
            val root = semanticsOwners.first().unmergedRootSemanticsNode
            val name = assertNotNull(root.child(long)).boundsInRoot
            val level = assertNotNull(root.child(person.level)).boundsInRoot
            assertTrue(name.width > 0f, name.toString())
            assertEquals(below, level.top >= name.bottom, "$fontScale: $name, $level")
            assertTrue(level.right <= 400f, level.toString())
        }
    }

    @Test
    fun `a person reads as one row, whose click opens the levels`() {
        val people = arrayOf(person("Alex", "Owner", "You"), person("Jordan", "Can edit", levels = levels))
        withScene({ NativeCollectionContent(Loadable.Ok(state(*people))) }) {
            val row = nodeWithText("Jordan")
            assertEquals(listOf("Jordan", "Can edit"), row.texts())
            // The avatar and the arrow say nothing of their own.
            assertEquals(emptyList(), row.described())
            val click = row.config[SemanticsActions.OnClick]
            assertEquals("Change access", click.label)
            // One place to click in the row, not the level as well.
            assertEquals(1, buttons().count { it.boundsInRoot.overlaps(row.boundsInRoot) })
            assertNull(nodeWithText("Alex").config.getOrNull(SemanticsActions.OnClick))
            assertNull(nodeWithTextOrNull("Revoke access"))
            click.action!!()
            advanceTimeBy(500L)
            // Of the levels, only the one they have reads as selected.
            val selected = mergedNodes().filter { it.config.getOrNull(SemanticsProperties.Selected) == true }
            assertEquals(listOf(listOf("Can edit")), selected.map { it.texts() })
            assertNotNull(nodeWithTextOrNull("Can view"))
            assertNotNull(nodeWithTextOrNull("Revoke access"))
        }
    }

    @Test
    fun `a change under way turns off everything that starts another`() {
        val give = FlatItemAction(title = TextHolder.Value("Give access"), onClick = {})
        val shown = state(person("Alex", "Owner", "You"), person("Jordan", "Can edit", levels = levels))
            .copy(onGiveAccess = give, actions = levels)
        listOf(false, true).forEach { busy ->
            withScene({ NativeCollectionContent(Loadable.Ok(shown.copy(busy = busy))) }) {
                val row = nodeWithText("Jordan")
                assertEquals(listOf("Jordan", "Can edit"), row.texts())
                assertEquals(busy, SemanticsActions.OnClick !in row.config)
                assertEquals(busy, SemanticsProperties.Disabled in nodeWithText("Give access").config)
                val menu = mergedNodes().single { it.described() == listOf("More actions") }
                assertEquals(busy, SemanticsProperties.Disabled in menu.config)
                assertEquals(busy, SemanticsProperties.Disabled in nodeWithText("8 items").config)
            }
        }
    }
}
