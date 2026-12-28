package com.artemchep.keyguard.feature.auth.nativeaccount.collections

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeFakeScreen
import com.artemchep.keyguard.feature.auth.nativeaccount.answerPassword
import com.artemchep.keyguard.feature.auth.nativeaccount.assertQuiet
import com.artemchep.keyguard.feature.auth.nativeaccount.click
import com.artemchep.keyguard.feature.auth.nativeaccount.collections
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeActions
import com.artemchep.keyguard.feature.auth.nativeaccount.peopleQuery
import com.artemchep.keyguard.feature.auth.nativeaccount.shortId
import com.artemchep.keyguard.feature.auth.nativeaccount.smallShare
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.home.vault.VaultRoute
import com.artemchep.keyguard.feature.home.vault.VaultRouteFactoryDefault
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.pairing.PASSWORD_A
import com.artemchep.keyguard.provider.nativeaccount.pairing.showingDevice
import com.artemchep.keyguard.provider.nativeaccount.people.NativePeopleNow
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.provider.nativeaccount.people.NativeThisDevice
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemove
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The collections of a native account: their card on its screen, the full list, and one collection. */
@Suppress("TooManyFunctions") // The cases, and the screen's helpers.
class NativeCollectionsStateProducerTest {
    private val owner = nativePerson("0a", "Alex", isHost = true, isOwn = true)
    private val jordan = nativePerson(
        id = "0b",
        name = "Jordan",
        grants = listOf(FAMILY to GrantLevel.Edit, TRAVEL to GrantLevel.View),
    )
    private val robin = nativePerson("0c", "Robin", grants = listOf(FAMILY to GrantLevel.View))

    private val rows = listOf(
        nativeCollection(FAMILY, "Family"),
        nativeCollection(TRAVEL, "Travel"),
        nativeCollection(WORK, "Work"),
    )
    private val items = mapOf(FAMILY.toString() to 8, TRAVEL.toString() to 3, WORK.toString() to 1)

    private fun now(
        vararg people: NativePerson,
        rows: List<DCollection> = this.rows,
        active: Boolean = true,
        tooOld: Boolean = false,
    ) = NativeCollectionsNow(
        active = active,
        owner = people.single { it.isOwn }.isHost,
        tooOld = tooOld,
        people = people.toList(),
        collections = nativeReadCollections(people.toList(), rows, items),
    )

    private val asOwner = now(owner, jordan, robin)
    private val asGuest = now(owner.copy(isOwn = false), jordan.copy(isOwn = true), robin)

    private fun <T> onScreen(block: suspend NativeFakeScreen.() -> T): T = runBlocking {
        val screen = NativeFakeScreen()
        try {
            screen.block().also { assertEquals(emptyList(), screen.errors.toList()) }
        } finally {
            screen.scope.cancel()
        }
    }

    // ---------------------------------------------------------------- the card

    private suspend fun NativeFakeScreen.card(
        now: NativeCollectionsNow?,
        host: SyncDevice = idle,
    ) = create().nativeCollectionsCard(ACCOUNT, now, host.host(), ConfirmationRouteFactoryDefault)

    /** Its commands are not used: a card only keeps them for its button. */
    private val idle by lazy { showingDevice("H", type = AccountType.Shareable) }

    private fun NativeCollectionRowState.shown() = listOf(name, text, readersText, readers.joinToString { it.initials })

    @Test
    fun `the owner's card names each collection, its items and who can read it`() = onScreen {
        val card = assertIs<NativeCollectionsCardState.Content>(card(asOwner))
        assertEquals("native_collections_count_plural:3", card.title)
        assertEquals(
            listOf(
                listOf("Family", "tag_items_count_plural:8", "native_people_count_plural:3", "Al, Jo, Ro"),
                listOf("Travel", "tag_items_count_plural:3", "native_people_count_plural:2", "Al, Jo"),
                listOf("Work", "tag_items_count_plural:1", "native_collection_only_you", ""),
            ),
            card.rows.map { it.shown() },
        )
        assertNotNull(card.onCreate)
        assertNull(card.onShowAll)
        card.rows.first().onClick()
        assertEquals(listOf<Any>(NativeCollectionRoute(ACCOUNT, FAMILY.toString())), routes.toList())
    }

    @Test
    fun `a guest's card says what they may do, and makes no collection`() = onScreen {
        val card = assertIs<NativeCollectionsCardState.Content>(card(asGuest))
        assertEquals("native_collections_count_plural:2", card.title)
        assertEquals(
            listOf(
                "generic_detail_pair:tag_items_count_plural:8,native_grant_level_edit",
                "generic_detail_pair:tag_items_count_plural:3,native_grant_level_view",
            ),
            card.rows.map { it.text },
        )
        assertEquals("Jo, Al, Ro", card.rows.first().readers.joinToString { it.initials })
        assertNull(card.onCreate)
    }

    @Test
    fun `more than four collections open in a list of their own`() = onScreen {
        fun many(count: Int) = now(
            owner,
            rows = (1..count).map { nativeCollection(idOf("c$it"), "Collection $it") },
        )
        val four = assertIs<NativeCollectionsCardState.Content>(card(many(4)))
        assertEquals(4, four.rows.size)
        assertNull(four.onShowAll)
        val five = assertIs<NativeCollectionsCardState.Content>(card(many(5)))
        assertEquals("native_collections_count_plural:5", five.title)
        assertEquals((1..4).map { "Collection $it" }, five.rows.map { it.name })
        five.onShowAll!!()
        assertEquals(listOf<Any>(NativeCollectionsRoute(ACCOUNT)), routes.toList())
    }

    @Test
    fun `without a collection the owner is offered one, and the others are told`() = onScreen {
        assertIs<NativeCollectionsCardState.Create>(card(now(owner, jordan, rows = emptyList())))
        val old = card(now(owner, jordan, rows = emptyList(), tooOld = true))
        assertEquals(NativeCollectionsCardState.Empty("native_collections_none"), old)
        val guest = card(now(owner.copy(isOwn = false), jordan.copy(isOwn = true), rows = emptyList()))
        assertEquals(NativeCollectionsCardState.Empty("native_collections_none_shared"), guest)
    }

    @Test
    fun `an app that is too old shows the collections and makes none`() = onScreen {
        val card = assertIs<NativeCollectionsCardState.Content>(card(now(owner, jordan, tooOld = true)))
        assertEquals(3, card.rows.size)
        assertNull(card.onCreate)
    }

    @Test
    fun `there is no card while the people load, on a removed device, or on a private account`() = onScreen {
        assertNull(card(null))
        assertNull(card(now(owner, jordan, rows = emptyList(), active = false)))
        assertNull(card(NativeCollectionsNow.None))
    }

    @Test
    fun `a collection that has not arrived has no count`() = onScreen {
        val row = nativeCollection(idOf("c1"), shortId(idOf("c1")))
        val card = assertIs<NativeCollectionsCardState.Content>(card(now(owner, rows = listOf(row))))
        assertEquals("c1000000", card.rows.single().name)
        assertEquals("native_collection_not_on_device", card.rows.single().text)
    }

    @Test
    fun `the card's button makes a collection`() = onScreen {
        val host = showingDevice("H", type = AccountType.Shareable)
        suspend fun content() = nativeCollectionsNowFlow(
            accountId = host.accountId,
            tokenFlow = flowOf(host.token),
            people = host.peopleQuery().peopleNow(host.accountId),
            collections = host.collections(),
            ciphers = flowOf(emptyList()),
        ).first()
        val create = create().nativeCollectionsCard(
            accountId = host.accountId,
            now = content(),
            host = host.host(),
            confirmationRouteFactory = ConfirmationRouteFactoryDefault,
        )
        answers += { args ->
            assertEquals("native_collection_new_title", args.title)
            ConfirmationResult.Confirm(mapOf("name" to "Family"))
        }
        answers += { it.answerPassword(PASSWORD_A) }
        click(assertIs<NativeCollectionsCardState.Create>(create).onCreate)
        assertQuiet()
        assertEquals(listOf("Family"), content()?.collections?.map { it.name })
    }

    // ---------------------------------------------------------------- the full list

    private suspend fun NativeFakeScreen.list(now: NativeCollectionsNow) = create()
        .nativeCollectionsStateProducer(ACCOUNT, flowOf(null, now), idle.host(), ConfirmationRouteFactoryDefault)
        .toList()
        .map { (it as Loadable.Ok).value }

    @Test
    fun `the owner's list is by who can read, and a guest's by what they may do`() = onScreen {
        val own = list(asOwner).single()
        assertEquals(
            listOf(
                "native_collections_shared_section_title" to listOf("Family", "Travel"),
                "native_collection_only_you" to listOf("Work"),
            ),
            own.groups.map { group -> group.title to group.rows.map { it.name } },
        )
        // The heading already says that nobody else can read these.
        assertNull(own.groups.last().rows.single().readersText)
        assertNotNull(own.onCreate)

        val guest = list(asGuest).single()
        assertEquals(
            listOf(
                "native_grant_level_edit" to listOf("Family"),
                "native_grant_level_view" to listOf("Travel"),
            ),
            guest.groups.map { group -> group.title to group.rows.map { it.name } },
        )
        assertEquals("tag_items_count_plural:8", guest.groups.first().rows.single().text)
        assertNull(guest.onCreate)
        assertEquals(0, closed.get())
    }

    @Test
    fun `an empty list says so, and a removed device leaves it`() = onScreen {
        val empty = list(now(owner, rows = emptyList())).single()
        assertEquals("native_collections_none", empty.emptyText)
        assertEquals(emptyList(), empty.groups)
        assertEquals(emptyList(), list(NativeCollectionsNow.None))
        assertEquals(1, closed.get())
    }

    // ---------------------------------------------------------------- one collection

    /** What the screen of [id] shows for each of [states]; a read of the people after the last finds [people]. */
    private fun NativeFakeScreen.collection(
        id: Id,
        vararg states: NativeCollectionsNow?,
        people: NativePeopleNow = states.last().peopleNow(),
        changes: NativeCollectionChanges = idle.collectionChanges(idle.nativeActions(peopleNow = flowOf(people))),
    ): List<NativeCollectionState> {
        val scheduler = TestCoroutineScheduler()
        val shown = mutableListOf<NativeCollectionState>()
        val job = CoroutineScope(StandardTestDispatcher(scheduler) + CoroutineExceptionHandler { _, e -> errors += e })
            .launch {
                create()
                    .nativeCollectionStateProducer(id.toString(), flowOf(*states), changes, VaultRouteFactoryDefault)
                    .collect { shown += (it as Loadable.Ok).value }
            }
        scheduler.runCurrent()
        job.cancel()
        return shown
    }

    private fun NativeCollectionsNow?.peopleNow() = NativePeopleNow(
        people = this?.people.orEmpty(),
        thisDevice = this?.let { NativeThisDevice(id = idOf("d0"), stopped = !active, belowMinimum = tooOld) },
    )

    private fun NativeCollectionState.Person.shown() = listOf(name, badge, level)

    @Test
    fun `the owner sees everyone who can read the collection, and opens its items`() = onScreen {
        val family = collection(FAMILY, null, asOwner).single()
        assertEquals("Family", family.name)
        assertEquals("native_people_access_plural:3", family.title)
        assertEquals(
            listOf(
                listOf("Alex", "native_people_you", "native_person_owner"),
                listOf("Jordan", null, "native_grant_level_edit"),
                listOf("Robin", null, "native_grant_level_view"),
            ),
            family.people.map { it.shown() },
        )
        assertEquals("tag_items_count_plural:8", family.itemsText)
        family.onItems!!()
        val route = assertIs<VaultRoute>(routes.single())
        assertEquals("Family", route.args.appBar?.title)
        assertTrue(FAMILY.toString() in route.args.filter.toString())
    }

    private fun List<ContextItem>.ids() = filterIsInstance<FlatItemAction>().map { it.id }

    /** The people whose level the page changes, its button, and its menu. */
    private fun NativeCollectionState.offers() = listOf(
        people.filter { it.levels.isNotEmpty() }.map { it.name },
        listOfNotNull(onGiveAccess?.id),
        actions.ids(),
    )

    @Test
    fun `the owner changes who has access, a guest who can edit renames, and the others read`() = onScreen {
        val none = listOf(emptyList<String>(), emptyList(), emptyList())
        val family = collection(FAMILY, asOwner).single()
        // Everyone has access: there is nobody to give it to.
        assertEquals(listOf(listOf("Jordan", "Robin"), listOf("invite"), listOf("rename", "delete")), family.offers())
        assertEquals(listOf("grant"), collection(TRAVEL, asOwner).single().offers()[1])
        val levels = family.people.filter { it.levels.isNotEmpty() }.map { it.levels }
        assertEquals(List(2) { listOf("edit", "view", "revoke") }, levels.map { it.ids() })
        val selected = levels.map { menu ->
            menu.filterIsInstance<FlatItemAction>().filter { it.selected }.map { it.id }
        }
        assertEquals(listOf(listOf("edit"), listOf("view")), selected)

        val renames = listOf(emptyList(), emptyList(), listOf("rename"))
        assertEquals(renames, collection(FAMILY, asGuest).single().offers())
        assertEquals(none, collection(TRAVEL, asGuest).single().offers())
        val asRobin = now(owner.copy(isOwn = false), jordan, robin.copy(isOwn = true))
        assertEquals(none, collection(FAMILY, asRobin).single().offers())
    }

    @Test
    fun `an app that is too old, or a removed device, changes nothing of a collection`() = onScreen {
        val none = listOf(emptyList<String>(), emptyList(), emptyList())
        assertEquals(none, collection(FAMILY, asOwner.copy(active = false)).single().offers())
        assertEquals(none, collection(FAMILY, asOwner.copy(tooOld = true)).single().offers())
        assertEquals(none, collection(FAMILY, asGuest.copy(tooOld = true)).single().offers())
    }

    @Test
    fun `the level somebody has already changes nothing`() = onScreen {
        val family = collection(FAMILY, asOwner).single()
        val (jordan, robin) = family.people.filter { it.levels.isNotEmpty() }
        jordan.levels.item("edit")()
        robin.levels.item("view")()
        assertEquals(0, actions.size)
    }

    private fun List<ContextItem>.item(id: String): () -> Unit =
        filterIsInstance<FlatItemAction>().single { it.id == id }.onClick!!

    @Test
    fun `a collection whose name has not arrived is not renamed`() = onScreen {
        val row = nativeCollection(idOf("c1"), shortId(idOf("c1")))
        val state = collection(idOf("c1"), now(owner, rows = listOf(row))).single()
        assertEquals(listOf("delete"), state.actions.ids())
    }

    @Test
    fun `a guest sees the same people, themselves first`() = onScreen {
        val family = collection(FAMILY, asGuest).single()
        assertEquals(
            listOf(
                listOf("Jordan", "native_people_you", "native_grant_level_edit"),
                listOf("Alex", null, "native_person_owner"),
                listOf("Robin", null, "native_grant_level_view"),
            ),
            family.people.map { it.shown() },
        )
    }

    @Test
    fun `a person with two grants is there once, and a removed one is not`() = onScreen {
        val twice = jordan.copy(
            grants = nativePerson("0b", "Jordan", listOf(FAMILY to GrantLevel.View, FAMILY to GrantLevel.Edit)).grants,
        )
        val family = collection(FAMILY, now(owner, twice, robin.copy(active = false))).single()
        assertEquals(listOf("Alex", "Jordan"), family.people.map { it.name })
        assertEquals("native_grant_level_edit", family.people.last().level)
    }

    @Test
    fun `a collection of the owner alone says so`() = onScreen {
        val work = collection(WORK, asOwner).single()
        assertEquals("native_collection_only_you_title", work.title)
        assertEquals(false, work.shared)
    }

    @Test
    fun `the items of a collection that has not arrived do not open`() = onScreen {
        val row = nativeCollection(idOf("c1"), shortId(idOf("c1")))
        val state = collection(idOf("c1"), now(owner, rows = listOf(row))).single()
        assertEquals("native_collection_not_on_device", state.itemsText)
        assertNull(state.onItems)
    }

    private fun NativeFakeScreen.told() = messages.map { (it as ToastMessage).title }

    @Test
    fun `the screen closes once, with a message, where access ends or the collection is deleted`() {
        onScreen {
            val ended = now(owner.copy(isOwn = false), nativePerson("0b", "Jordan", isOwn = true))
            assertEquals(1, collection(FAMILY, asGuest, ended, ended).size)
            assertEquals(listOf("native_collection_access_ended"), told())
            assertEquals(1, closed.get())
        }
        onScreen {
            val deleted = now(owner, jordan, robin, rows = rows.drop(1))
            assertEquals(1, collection(FAMILY, asOwner, deleted).size)
            assertEquals(listOf("native_collection_deleted"), told())
            assertEquals(1, closed.get())
        }
        onScreen {
            // The account itself is gone: there is nobody to tell about one collection.
            assertEquals(1, collection(FAMILY, asGuest, NativeCollectionsNow.None).size)
            assertEquals(emptyList(), told())
            assertEquals(1, closed.get())
        }
    }

    @Test
    fun `where the rows change before the people, the message is of the people after both`() {
        val withoutFamily = asGuest.copy(collections = asGuest.collections.filter { it.id != FAMILY })
        val ended = now(owner.copy(isOwn = false), nativePerson("0b", "Jordan", isOwn = true), robin)
        onScreen {
            // These rows still come with the access that ended.
            assertEquals(1, collection(FAMILY, asGuest, withoutFamily, people = ended.peopleNow()).size)
            assertEquals(listOf("native_collection_access_ended"), told())
            assertEquals(1, closed.get())
        }
        onScreen {
            assertEquals(1, collection(FAMILY, asGuest, withoutFamily).size)
            assertEquals(listOf("native_collection_deleted"), told())
        }
    }

    @Test
    fun `a guest whose access the host revokes leaves the collection`() = onScreen {
        val small = smallShare()
        val before = checkNotNull(
            nativeCollectionsNowFlow(
                accountId = small.ann.accountId,
                tokenFlow = flowOf(small.ann.token),
                people = small.ann.peopleQuery().peopleNow(small.ann.accountId),
                collections = small.ann.collections(),
                ciphers = flowOf(emptyList()),
            ).first(),
        )
        assertEquals(listOf(small.family), before.collections.map { it.id })
        small.host.hostRemove(RemovalTarget.Revoke(small.grant))
        handOver(small.host, small.ann)
        // The rows are read first, and the people of a moment ago come with them.
        val rowsFirst = before.copy(collections = emptyList())
        assertIs<NativeCollectionLevel>(nativeCollectionLevel(small.family, rowsFirst.people.single { it.isOwn }))
        val open = create()
            .nativeCollectionStateProducer(
                collectionId = small.family.toString(),
                collections = flowOf(before, rowsFirst),
                changes = small.ann.collectionChanges(),
                vaultRouteFactory = VaultRouteFactoryDefault,
            )
            .onEach { assertIs<Loadable.Ok<NativeCollectionState>>(it) }
            .launchIn(scope)
        withTimeout(30.seconds) { while (closed.get() == 0) delay(10.milliseconds) }
        open.cancel()
        assertEquals(listOf("native_collection_access_ended"), told())
    }

    @Test
    fun `a collection deleted from its screen closes it without a word, whoever is first to know`() {
        val withoutFamily = asOwner.copy(collections = asOwner.collections.filter { it.id != FAMILY })
        // The rows change while the command runs, or after it.
        listOf(true, false).forEach { during ->
            onScreen {
                val changes = idle.collectionChanges(idle.nativeActions(peopleNow = flowOf(asOwner.peopleNow())))
                changes.deleting {
                    if (during) assertEquals(1, collection(FAMILY, asOwner, withoutFamily, changes = changes).size)
                    NativeHostAnswer.Signed(listOf(idOf("5a")))
                }.bind()
                if (!during) assertEquals(1, collection(FAMILY, asOwner, withoutFamily, changes = changes).size)
                assertEquals(emptyList(), told())
                assertEquals(1, closed.get())
            }
        }
        // A deletion that was not signed is not this screen's: the collection was deleted elsewhere.
        listOf<IO<NativeHostAnswer>>({ NativeHostAnswer.PlanChanged }, { error("No password.") }).forEach { delete ->
            onScreen {
                val changes = idle.collectionChanges(idle.nativeActions(peopleNow = flowOf(asOwner.peopleNow())))
                changes.deleting(delete).attempt().bind()
                assertEquals(1, collection(FAMILY, asOwner, withoutFamily, changes = changes).size)
                assertEquals(listOf("native_collection_deleted"), told())
            }
        }
    }
}
