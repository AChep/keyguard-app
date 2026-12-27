package com.artemchep.keyguard.feature.auth.nativeaccount.collections

import com.artemchep.keyguard.common.exception.NativeSaveRefusedException
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountPairRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeFakeScreen
import com.artemchep.keyguard.feature.auth.nativeaccount.SmallShare
import com.artemchep.keyguard.feature.auth.nativeaccount.accountChanges
import com.artemchep.keyguard.feature.auth.nativeaccount.answerPassword
import com.artemchep.keyguard.feature.auth.nativeaccount.assertQuiet
import com.artemchep.keyguard.feature.auth.nativeaccount.click
import com.artemchep.keyguard.feature.auth.nativeaccount.closeDuringDialog
import com.artemchep.keyguard.feature.auth.nativeaccount.collections
import com.artemchep.keyguard.feature.auth.nativeaccount.people
import com.artemchep.keyguard.feature.auth.nativeaccount.people.nativeAccountPeopleStateProducer
import com.artemchep.keyguard.feature.auth.nativeaccount.peopleQuery
import com.artemchep.keyguard.feature.auth.nativeaccount.shortId
import com.artemchep.keyguard.feature.auth.nativeaccount.smallShare
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.home.vault.VaultRouteFactoryDefault
import com.artemchep.keyguard.feature.nativeaccount.codec.OBJECT_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.bitwarden.usecase.internal.AccountSyncScheduler
import com.artemchep.keyguard.provider.nativeaccount.host.NativeAccessChange
import com.artemchep.keyguard.provider.nativeaccount.host.NativeAccessPreviewAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.pairing.PASSWORD_A
import com.artemchep.keyguard.provider.nativeaccount.pairing.statementIds
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.share.collectionRow
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.share.hostDelete
import com.artemchep.keyguard.provider.nativeaccount.share.hostGrant
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemove
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What a person changes on the screen of a collection: who has access and at which level, its name,
 * and that it is deleted. Each goes through the screen's own buttons and dialogs into a real account.
 */
@Suppress("LargeClass", "TooManyFunctions") // The cases, and the screen's helpers.
class NativeCollectionChangesTest {
    /**
     * The screen of [collection] on [device], where a sync does what [sync] does. Its changes
     * read [collections], the app's list, which can be late.
     */
    private class Page(
        val device: SyncDevice,
        val collection: Id,
        syncLimit: Duration,
        collections: Flow<List<DCollection>>,
        sync: suspend () -> Unit,
    ) {
        val screen = NativeFakeScreen()
        val syncs = AtomicInteger()

        private val states = screen.create()
            .nativeCollectionStateProducer(
                collectionId = collection.toString(),
                collections = nativeCollectionsNowFlow(
                    accountId = device.accountId,
                    tokenFlow = flowOf(device.token),
                    people = device.peopleQuery().peopleNow(device.accountId),
                    collections = device.collections(),
                    ciphers = flowOf(emptyList()),
                ),
                changes = device.collectionChanges(collections = collections, syncLimit = syncLimit) {
                    syncs.incrementAndGet()
                    sync()
                },
                vaultRouteFactory = VaultRouteFactoryDefault,
            )
            .stateIn(screen.scope, SharingStarted.Eagerly, Loadable.Loading)

        /** What the screen shows, once that is what [until] says. */
        suspend fun state(until: (NativeCollectionState) -> Boolean = { !it.busy }): NativeCollectionState =
            withTimeout(30.seconds) { states.mapNotNull { it.getOrNull() }.first(until) }

        suspend fun awaitLevel(
            name: String,
            level: String?,
        ) = state { state -> !state.busy && state.level(name) == level }

        suspend fun choose(
            name: String,
            level: String,
        ) = screen.click(state().person(name).levels.item(level))

        /** Confirms the next dialog, after [check]. */
        fun confirm(
            data: Map<String, Any?> = emptyMap(),
            check: (ConfirmationRoute.Args) -> Unit = {},
        ) {
            screen.answers += { args ->
                check(args)
                ConfirmationResult.Confirm(data)
            }
        }

        fun approve() {
            screen.answers += { it.answerPassword(PASSWORD_A) }
        }

        /** Closes the next [dialogs]: the review shows again where the approval is closed. */
        fun deny(dialogs: Int) = repeat(dialogs) {
            screen.answers += { ConfirmationResult.Deny }
        }

        suspend fun awaitClosed() = withTimeout(30.seconds) {
            while (screen.closed.get() == 0) delay(10.milliseconds)
        }

        fun told() = screen.messages.map { (it as ToastMessage).title }
    }

    private fun <T> SyncDevice.onPage(
        collection: Id,
        syncLimit: Duration = 30.seconds,
        sync: suspend () -> Unit = {},
        collections: Flow<List<DCollection>> = collections(),
        block: suspend Page.() -> T,
    ): T = runBlocking {
        val page = Page(this@onPage, collection, syncLimit, collections, sync)
        try {
            page.block().also {
                assertEquals(emptyList(), page.screen.errors.toList())
                assertTrue(page.screen.answers.isEmpty(), "A dialog was not shown.")
            }
        } finally {
            page.screen.scope.cancel()
        }
    }

    private fun SyncDevice.liveGrants(
        person: Id,
        collection: Id,
    ) = people().single { it.id == person }.grants
        .filter { it.live && it.collection == collection }
        .map { it.level }

    // ---------------------------------------------------------------- give access

    @Test
    fun `one approval gives access to everyone who is given a level, of those who have none`() {
        val small = smallShare()
        val ben = inviteGuest(small.host, "Ben")
        val cid = inviteGuest(small.host, "Cid")
        val dee = inviteGuest(small.host, "Dee")
        small.host.onPage(small.family) {
            val give = checkNotNull(state().onGiveAccess)
            assertEquals("grant", give.id)
            screen.answers += { args ->
                assertEquals("native_grant_named_title:Family", args.title)
                val rows = args.items.filterIsInstance<ConfirmationRoute.Args.Item.EnumItem>()
                assertEquals(args.items.size, rows.size)
                // Ann has access already: their level changes in their row.
                assertEquals(listOf<String?>("Ben", "Cid", "Dee"), rows.map { it.title })
                rows.forEach { row ->
                    assertNotNull(row.leading)
                    assertEquals("native_person_no_access", row.items.single { it.key == row.value }.title)
                    assertEquals(row.value, row.menu?.emptyKey)
                }
                val none = rows.associate { it.key to it.value }
                val validate = checkNotNull(args.validate)
                assertEquals(setOf("selection"), validate(none).keys)
                val some = none + mapOf(
                    ben.person.toString() to GrantLevel.View.name,
                    cid.person.toString() to GrantLevel.Edit.name,
                )
                assertEquals(emptyMap(), validate(some))
                ConfirmationResult.Confirm(some)
            }
            approve()
            screen.click(give.onClick!!)
            screen.assertQuiet()
            val state = state { state -> !state.busy && state.people.size == 4 }
            assertEquals("native_grant_level_view", state.level("Ben"))
            assertEquals("native_grant_level_edit", state.level("Cid"))
            assertEquals(emptyList(), device.liveGrants(dee.person, collection))
        }
    }

    @Test
    fun `what was chosen is there still where the account changed since`() {
        val small = smallShare()
        val ben = inviteGuest(small.host, "Ben").person
        val cid = inviteGuest(small.host, "Cid").person
        small.host.onPage(small.family) {
            confirm(mapOf(ben.toString() to GrantLevel.View.name, cid.toString() to GrantLevel.Edit.name))
            var before: Set<Id>? = null
            screen.answers += { args ->
                device.saved(NativeChange.CollectionName(collection.toString(), "Relatives"))
                before = device.statementIds()
                args.answerPassword(PASSWORD_A)
            }
            screen.answers += { args ->
                assertEquals(before, device.statementIds())
                assertEquals("native_share_selection_changed", args.message)
                assertEquals("native_grant_named_title:Relatives", args.title)
                val chosen = mapOf(ben.toString() to GrantLevel.View.name, cid.toString() to GrantLevel.Edit.name)
                assertEquals(chosen, args.items.associate { it.key to it.value })
                ConfirmationResult.Confirm(chosen)
            }
            approve()
            screen.click(state().onGiveAccess!!.onClick!!)
            screen.assertQuiet()
            assertEquals(listOf(GrantLevel.View), device.liveGrants(ben, collection))
            assertEquals(listOf(GrantLevel.Edit), device.liveGrants(cid, collection))
        }
    }

    @Test
    fun `where everyone has access, the button invites a person`() {
        val small = smallShare()
        small.host.onPage(small.family) {
            val invite = checkNotNull(state().onGiveAccess)
            assertEquals("invite", invite.id)
            confirm(mapOf("name" to "Ben")) { assertEquals("native_pair_invite_title", it.title) }
            screen.click(invite.onClick!!)
            screen.assertQuiet()
            val route = NativeAccountPairRoute(device.accountId, invitee = "Ben")
            assertEquals(listOf<Any>(route), screen.routes.toList())
        }
    }

    // ---------------------------------------------------------------- the level

    @Test
    fun `a raise is signed without a sync, after a review of both levels`() {
        val small = smallShare()
        val ben = inviteGuest(small.host, "Ben")
        small.host.hostGrant(small.family, ben.person, GrantLevel.View)
        small.host.onPage(small.family, sync = { error("A raise takes nothing away.") }) {
            confirm { args ->
                assertEquals("native_access_change_action", args.title)
                val levels = "native_access_change_levels:native_grant_level_view,native_grant_level_edit"
                assertEquals("native_access_change_title:Family,Ben\n\n$levels", args.message)
                assertEquals("continue_", args.confirmLabel)
            }
            screen.answers += { args ->
                assertEquals("native_access_change_action", args.title)
                assertEquals("native_access_change_title:Family,Ben", args.message)
                args.answerPassword(PASSWORD_A)
            }
            choose("Ben", "edit")
            screen.assertQuiet()
            assertEquals(0, syncs.get())
            awaitLevel("Ben", "native_grant_level_edit")
        }
    }

    @Test
    fun `lowering waits for a sync, which its row shows, then reviews what it finds`() {
        val small = smallShare()
        val ben = inviteGuest(small.host, "Ben")
        val gate = CompletableDeferred<Unit>()
        small.host.onPage(small.family, sync = { gate.await() }) {
            state().person("Ann").levels.item("view")()
            val waiting = state { it.busy && it.level("Ann") == "syncstatus_status_syncing" }
            assertEquals(emptyList(), waiting.person("Ann").levels)
            // What the sync brings is in the review: Ben reads the collection too.
            device.hostGrant(collection, ben.person, GrantLevel.View)
            confirm { args ->
                assertEquals("native_access_change_action", args.title)
                val message = args.message.orEmpty()
                val paragraphs = message.split("\n\n")
                assertEquals(
                    listOf(
                        "native_access_change_title:Family,Ann",
                        "native_access_change_levels:native_grant_level_edit,native_grant_level_view",
                    ),
                    paragraphs.take(2),
                )
                val readers = paragraphs.single { "native_removal_readers_after" in it }
                assertTrue(readers.startsWith("native_removal_readers_after_titled:"), readers)
                assertTrue("Ann" in readers && "Ben" in readers, readers)
                // Ann reads on, so keeps no copy.
                assertFalse("native_removal_may_keep" in message, message)
            }
            approve()
            gate.complete(Unit)
            screen.click {}
            screen.assertQuiet()
            assertEquals(1, syncs.get())
            awaitLevel("Ann", "native_grant_level_view")
            assertEquals(listOf(GrantLevel.View), device.liveGrants(small.ann.person, collection))
        }
    }

    @Test
    fun `a sync that takes too long, or fails, ends in the review all the same`() {
        val limit = 50.milliseconds
        listOf<Pair<Duration, suspend () -> Unit>>(
            limit to { awaitCancellation() },
            30.seconds to { error("No connection.") },
        ).forEach { (syncLimit, sync) ->
            val small = smallShare()
            small.host.onPage(small.family, syncLimit, sync) {
                confirm { assertEquals("native_revoke_named_title:Family,Ann", it.message?.substringBefore("\n\n")) }
                approve()
                choose("Ann", "revoke")
                screen.assertQuiet()
                assertEquals(1, syncs.get())
                awaitLevel("Ann", null)
            }
        }
    }

    @Test
    fun `one revoke ends the access of a guest who holds a grant to view and one to edit`() {
        val small = smallShare()
        small.host.hostGrant(small.family, small.ann.person, GrantLevel.View)
        assertEquals(2, small.host.liveGrants(small.ann.person, small.family).size)
        small.host.onPage(small.family) {
            confirm { args ->
                assertEquals("native_revoke_title", args.title)
                val message = args.message.orEmpty()
                assertEquals("native_revoke_named_title:Family,Ann", message.substringBefore("\n\n"))
                assertTrue("native_removal_may_keep_titled" in message, message)
                assertTrue("native_removal_readers_after_titled:" in message, message)
                assertFalse("native_access_change_levels" in message, message)
                // The first paragraph already names the collection.
                assertFalse("Family" in message.substringAfter("\n\n"), message)
            }
            approve()
            choose("Ann", "revoke")
            screen.assertQuiet()
            assertEquals(emptyList(), device.liveGrants(small.ann.person, collection))
            // Nobody but the owner reads it, and Ann can be given access again.
            val state = awaitLevel("Ann", null)
            assertFalse(state.shared)
            assertEquals("grant", state.onGiveAccess?.id)
        }
    }

    @Test
    fun `from the people, a guest with a grant to view and one to edit loses both on the page`() {
        val small = smallShare()
        val host = small.host
        host.hostGrant(small.family, small.ann.person, GrantLevel.View)
        val people = NativeFakeScreen()
        suspend fun annOnPeople() = withTimeout(30.seconds) {
            people.create()
                .nativeAccountPeopleStateProducer(host.accountChanges(), flowOf(host.token))
                .mapNotNull { it.getOrNull() }
                .first()
                .people.single { it.id == small.ann.person.toString() }
        }
        val line = "collection.${small.family}"
        try {
            runBlocking { annOnPeople() }.dropdown.item(line)()
            val route = people.routes.single() as NativeCollectionRoute
            host.onPage(Id.parseHex(route.collectionId)) {
                confirm { assertEquals("native_revoke_named_title:Family,Ann", it.message?.substringBefore("\n\n")) }
                approve()
                choose("Ann", "revoke")
                screen.assertQuiet()
                awaitLevel("Ann", null)
            }
            val ann = runBlocking { annOnPeople() }
            assertEquals("native_person_no_access", ann.text)
            assertFalse(line in ann.dropdown.ids())
            assertEquals(emptyList(), host.liveGrants(small.ann.person, small.family))
            people.assertQuiet()
        } finally {
            people.scope.cancel()
        }
    }

    @Test
    fun `people of one name are told apart in the review`() {
        val small = smallShare()
        inviteGuest(small.host, "Ann")
        small.host.onPage(small.family) {
            screen.answers += { args ->
                val name = "generic_detail_pair:Ann,${shortId(small.ann.person)}"
                assertEquals("native_revoke_named_title:Family,$name", args.message?.substringBefore("\n\n"))
                ConfirmationResult.Deny
            }
            screen.click(state().people.last().levels.item("revoke"))
            screen.assertQuiet()
        }
    }

    @Test
    fun `a change that is not approved leaves everything as it was, and the menus on`() {
        val small = smallShare()
        small.host.onPage(small.family) {
            val before = device.statementIds()
            // Closed at the review, then at the password.
            deny(1)
            choose("Ann", "view")
            confirm()
            deny(2)
            choose("Ann", "revoke")
            deny(1)
            screen.click(state().actions.item("delete"))
            screen.assertQuiet()
            assertEquals(before, device.statementIds())
            val state = awaitLevel("Ann", "native_grant_level_edit")
            assertEquals(listOf("edit", "view", "revoke"), state.person("Ann").levels.ids())
        }
    }

    @Test
    fun `a plan that changed is reviewed again, and nothing is signed the first time`() {
        val small = smallShare()
        val ben = inviteGuest(small.host, "Ben")
        small.host.onPage(small.family) {
            var before: Set<Id>? = null
            confirm { assertFalse("native_change_review_required_text" in it.message.orEmpty()) }
            screen.answers += { args ->
                // Another device gives Ben access while this one asks for the password.
                device.hostGrant(collection, ben.person, GrantLevel.View)
                before = device.statementIds()
                args.answerPassword(PASSWORD_A)
            }
            confirm { args ->
                assertEquals(before, device.statementIds())
                val message = args.message.orEmpty()
                assertTrue(message.substringAfter("\n\n").startsWith("native_change_review_required_text\n\n"), message)
                assertTrue("Ben" in message, message)
            }
            approve()
            choose("Ann", "revoke")
            screen.assertQuiet()
            assertEquals(1, syncs.get())
            awaitLevel("Ann", null)
        }
    }

    @Test
    fun `one change at a time, however often the menu is tapped`() {
        val small = smallShare()
        val gate = CompletableDeferred<Unit>()
        small.host.onPage(small.family, sync = { gate.await() }) {
            val shown = state()
            val revoke = shown.person("Ann").levels.item("revoke")
            revoke()
            revoke()
            state { it.busy }
            // What was on the screen before does nothing now either.
            shown.actions.item("rename")()
            shown.actions.item("delete")()
            shown.onGiveAccess!!.onClick!!()
            // One dialog, for the one change.
            confirm { assertEquals("native_revoke_named_title:Family,Ann", it.message?.substringBefore("\n\n")) }
            approve()
            gate.complete(Unit)
            screen.click {}
            screen.assertQuiet()
            assertEquals(1, syncs.get())
            awaitLevel("Ann", null)
        }
    }

    @Test
    fun `a person or a collection that goes away during the sync ends the change`() {
        val small = smallShare()
        small.host.onPage(
            collection = small.family,
            sync = { small.host.hostRemove(RemovalTarget.PersonRemove(small.ann.person)) },
        ) {
            choose("Ann", "view")
            awaitLevel("Ann", null)
            assertEquals(0, screen.closed.get())
        }
        val other = smallShare()
        other.host.onPage(other.family, sync = { other.host.hostDelete(other.family) }) {
            choose("Ann", "revoke")
            awaitClosed()
            assertTrue("native_collection_deleted" in told(), told().toString())
        }
    }

    @Test
    fun `a screen closed during the sync asks nothing more`() {
        val small = smallShare()
        val gate = CompletableDeferred<Unit>()
        small.host.onPage(small.family, sync = { gate.await() }) {
            val before = device.statementIds()
            state().person("Ann").levels.item("revoke")()
            state { it.busy }
            screen.screenScope.cancel()
            gate.complete(Unit)
            screen.click {}
            screen.assertQuiet()
            assertEquals(before, device.statementIds())
        }
    }

    @Test
    fun `a page that another screen covers by the end of the sync asks nothing`() {
        val small = smallShare()
        listOf<(NativeCollectionState) -> () -> Unit>(
            { it.person("Ann").levels.item("revoke") },
            { it.actions.item("delete") },
        ).forEach { change ->
            val gate = CompletableDeferred<Unit>()
            small.host.onPage(small.family, sync = { gate.await() }) {
                val before = device.statementIds()
                change(state())()
                state { it.busy }
                screen.started.value = false
                gate.complete(Unit)
                screen.click {}
                assertFalse(state().busy)
                screen.assertQuiet()
                assertEquals(before, device.statementIds())
            }
        }
    }

    @Test
    fun `the limit ends the wait for a sync, and not the sync that others wait for too`() {
        val small = smallShare()
        val gate = CompletableDeferred<Unit>()
        val started = AtomicInteger()
        val ended = AtomicInteger()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val scheduler = AccountSyncScheduler(scope) {
            {
                started.incrementAndGet()
                gate.await()
                ended.incrementAndGet()
            }
        }
        val sync = scheduler.enqueue(small.host.token)
        try {
            small.host.onPage(small.family, syncLimit = 200.milliseconds, sync = { sync.bind() }) {
                // One sync runs, and the page waits for the next with somebody else.
                val running = scope.async { sync.bind() }
                while (started.get() == 0) delay(10.milliseconds)
                state().person("Ann").levels.item("revoke")()
                state { it.busy }
                val shared = scope.async { sync.bind() }
                screen.answers += { args ->
                    assertEquals("native_revoke_named_title:Family,Ann", args.message?.substringBefore("\n\n"))
                    assertFalse(running.isCompleted || shared.isCompleted)
                    ConfirmationResult.Deny
                }
                screen.click {}
                screen.assertQuiet()
                gate.complete(Unit)
                withTimeout(30.seconds) { awaitAll(running, shared) }
                assertEquals(2, ended.get())
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a page that closes during an approval asks nothing more, and signs nothing`() {
        val small = smallShare()
        val ben = inviteGuest(small.host, "Ben")
        val before = small.host.statementIds()
        listOf<suspend Page.() -> Unit>(
            {
                confirm()
                screen.closeDuringDialog()
                choose("Ann", "revoke")
            },
            {
                confirm()
                screen.closeDuringDialog { it.answerPassword("wrong") }
                choose("Ann", "view")
            },
            {
                confirm()
                screen.closeDuringDialog()
                screen.click(state().actions.item("delete"))
            },
            {
                confirm(mapOf(ben.person.toString() to GrantLevel.View.name))
                screen.closeDuringDialog()
                screen.click(state().onGiveAccess!!.onClick!!)
            },
            {
                screen.closeDuringDialog {
                    device.saved(NativeChange.CollectionName(collection.toString(), "Relatives"))
                    ConfirmationResult.Confirm(mapOf("name" to "Home"))
                }
                screen.click(state().actions.item("rename"))
            },
        ).forEach { change ->
            small.host.onPage(small.family) {
                change()
                assertFalse(state().busy)
                screen.assertQuiet()
            }
        }
        assertEquals(before, small.host.statementIds())
    }

    @Test
    fun `a page that closes while the plan changes shows no other review`() {
        val small = smallShare()
        val ben = inviteGuest(small.host, "Ben")
        small.host.onPage(small.family) {
            var before: Set<Id>? = null
            confirm()
            screen.closeDuringDialog { args ->
                device.hostGrant(collection, ben.person, GrantLevel.View)
                before = device.statementIds()
                args.answerPassword(PASSWORD_A)
            }
            choose("Ann", "revoke")
            assertFalse(state().busy)
            screen.assertQuiet()
            assertEquals(before, device.statementIds())
        }
    }

    // ---------------------------------------------------------------- what a review calls them

    @Test
    fun `a review calls the collection and the person the same all over`() {
        val small = smallShare()
        val late = flowOf(runBlocking { small.host.collections().first() })
        small.host.saved(NativeChange.CollectionName(small.family.toString(), "Relatives"))
        small.host.onPage(small.family, collections = late) {
            screen.answers += { args ->
                assertEquals("native_revoke_named_title:Relatives,Ann", args.message?.substringBefore("\n\n"))
                ConfirmationResult.Deny
            }
            choose("Ann", "revoke")
            screen.assertQuiet()

            val changes = device.collectionChanges(collections = late)
            val change = NativeAccessChange(collection, small.ann.person, GrantLevel.View)
            val answer = changes.actions.host.previewAccess(device.accountId, change).bind()
            val preview = assertIs<NativeAccessPreviewAnswer.Ready>(answer).preview
            assertEquals("Relatives", preview.collectionName)
            val names = changes.names().with(small.ann.person, "Anna")
            assertEquals(setOf("Me", "Anna"), names.people.map { it.name }.toSet())
        }
    }

    @Test
    fun `review and approval keep long names distinct and out of the access dialog header`() {
        val small = smallShare()
        // As long as a person's name can be, and longer than a title shows.
        val twin = "A".repeat(200)
        val first = inviteGuest(small.host, "${twin}1")
        inviteGuest(small.host, "${twin}2")
        val family = "F".repeat(5_000)
        small.host.saved(NativeChange.CollectionName(small.family.toString(), family))
        fun title(
            name: String,
            id: Id,
        ) = "generic_detail_pair:${name.take(60)}…,${shortId(id)}"
        small.host.onPage(small.family) {
            screen.answers += { args ->
                assertEquals("native_grant_named_title:${title(family, collection)}", args.title)
                ConfirmationResult.Confirm(mapOf(first.person.toString() to GrantLevel.Edit.name))
            }
            approve()
            screen.click(state().onGiveAccess!!.onClick!!)
            state { it.people.size == 3 }
            listOf(
                "view" to "native_access_change_title",
                "revoke" to "native_revoke_named_title",
            ).forEach { (level, res) ->
                val names = "$res:${title(family, collection)},${title(twin, first.person)}"
                val action = if (level == "view") "native_access_change_action" else "native_revoke_title"
                confirm { args ->
                    assertEquals(action, args.title)
                    assertEquals(names, args.message?.substringBefore("\n\n"))
                }
                screen.answers += { args ->
                    assertEquals(action, args.title)
                    assertEquals(names, args.message)
                    ConfirmationResult.Deny
                }
                deny(1) // Back at the review.
                choose("${twin}1", level)
            }
            screen.answers += { args ->
                assertEquals("native_collection_delete_title:${title(family, collection)}", args.title)
                ConfirmationResult.Deny
            }
            screen.click(state().actions.item("delete"))
            screen.assertQuiet()
        }
    }

    // ---------------------------------------------------------------- the name

    @Test
    fun `the owner, and a guest who can edit, rename the collection without an approval`() {
        val small = smallShare()
        small.host.onPage(small.family) {
            confirm(mapOf("name" to " Relatives ")) { args ->
                assertEquals("rename", args.title)
                val field = args.items.single() as ConfirmationRoute.Args.Item.StringItem
                assertEquals("Family", field.value)
                assertFalse(field.canBeEmpty)
            }
            screen.click(state().actions.item("rename"))
            screen.assertQuiet()
            assertEquals("Relatives", state { it.name != "Family" }.name)
        }
        handOver(small.host, small.ann)
        small.ann.onPage(small.family) {
            confirm(mapOf("name" to "Home")) { args ->
                assertEquals("Relatives", args.items.single().value)
            }
            screen.click(state().actions.item("rename"))
            screen.assertQuiet()
            assertEquals("Home", state { it.name != "Relatives" }.name)
        }
        handOver(small.ann, small.host)
        assertEquals("Home", small.host.collectionRow(small.family.toString())?.name)
    }

    @Test
    fun `the same name, or none, saves nothing`() {
        val small = smallShare()
        small.host.onPage(small.family) {
            val before = device.revision(collection)
            listOf("Family", " Family ", "  ").forEach { name ->
                confirm(mapOf("name" to name))
                screen.click(state().actions.item("rename"))
            }
            screen.assertQuiet()
            assertEquals(before, device.revision(collection))
        }
    }

    @Test
    fun `a collection renamed since the screen showed it is not renamed over, and asks again`() {
        val small = smallShare()
        // The app's list replays what it held before the other name.
        val replayed = runBlocking { small.host.collections().first() }
        val late = small.host.collections().onStart { emit(replayed) }
        small.host.onPage(small.family, collections = late) {
            confirm(mapOf("name" to "Home")) { args ->
                assertNull(args.message)
                device.saved(NativeChange.CollectionName(collection.toString(), "Relatives"))
            }
            confirm(mapOf("name" to "Cousins")) { args ->
                assertEquals("rename", args.title)
                assertEquals("native_change_review_required_text", args.message)
                assertEquals("Relatives", args.items.single().value)
                assertEquals("Relatives", device.collectionRow(collection.toString())?.name)
            }
            screen.click(state().actions.item("rename"))
            screen.assertQuiet()
            assertEquals("Cousins", state { it.name == "Cousins" }.name)
        }
    }

    @Test
    fun `a collection deleted while its name is typed closes the screen, and asks nothing more`() {
        val small = smallShare()
        small.host.onPage(small.family) {
            confirm(mapOf("name" to "Home")) { device.hostDelete(collection) }
            screen.click(state().actions.item("rename"))
            awaitClosed()
            assertEquals(listOf("native_collection_deleted"), told())
        }
    }

    @Test
    fun `two names given at the same time show as one, and each device renames it further`() {
        // The first further name settles it for both, so each device goes first in a share of its own.
        val sides = listOf<(SmallShare) -> SyncDevice>({ it.host }, { it.ann })
        sides.forEach { side ->
            val small = smallShare()
            val both = listOf(small.host, small.ann)
            both.zip(listOf("Relatives", "Cousins")).forEach { (device, name) ->
                device.onPage(small.family) { rename(from = "Family", to = name) }
            }
            fun exchangeNames(): String? {
                handOver(small.host, small.ann)
                handOver(small.ann, small.host)
                return both.map { it.collectionRow(small.family.toString())?.name }.toSet().single()
            }
            val shown = checkNotNull(exchangeNames())
            assertTrue(shown in setOf("Relatives", "Cousins"), shown)

            val first = side(small)
            first.onPage(small.family) { rename(from = shown, to = "Home") }
            assertEquals("Home", exchangeNames())
            both.single { it != first }.onPage(small.family) { rename(from = "Home", to = "Household") }
            assertEquals("Household", exchangeNames())
        }
    }

    /** Renames the collection, which shows as [from], and sees that it shows as [to]. */
    private suspend fun Page.rename(
        from: String,
        to: String,
    ) {
        confirm(mapOf("name" to to)) { assertEquals(from, it.items.single().value) }
        screen.click(state().actions.item("rename"))
        screen.assertQuiet()
        assertEquals(to, state { it.name != from }.name)
    }

    @Test
    fun `a name that is too long is refused, and the collection keeps its own`() {
        val small = smallShare()
        small.host.onPage(small.family) {
            confirm(mapOf("name" to "A".repeat(OBJECT_LIMIT)))
            screen.click(state().actions.item("rename"))
            assertIs<NativeSaveRefusedException>(screen.messages.single())
            assertEquals("Family", state().name)
        }
    }

    private fun SyncDevice.revision(collection: Id): Long = locked { database ->
        database.collectionQueries.getByCollectionId(collection.toString()).executeAsOne().revision
    }

    // ---------------------------------------------------------------- the deletion

    @Test
    fun `a deletion says what goes and who may keep a copy, and closes the screen without a word`() {
        val small = smallShare()
        small.addItems()
        small.host.onPage(small.family) {
            confirm { args ->
                assertEquals("native_collection_delete_title:Family", args.title)
                assertEquals(
                    listOf(
                        "native_collection_delete_items_trashed_plural:3,1",
                        "native_collection_delete_may_keep:Ann",
                        "native_collection_delete_irreversible_text",
                    ),
                    args.message.orEmpty().split("\n\n"),
                )
            }
            approve()
            screen.click(state().actions.item("delete"))
            awaitClosed()
            assertEquals(1, syncs.get())
            assertEquals(1, screen.closed.get())
            screen.assertQuiet()
            assertNull(device.collectionRow(collection.toString()))
        }
    }

    @Test
    fun `the deletion of an empty collection of the owner alone says only that it is final`() {
        val small = smallShare()
        small.host.hostRemove(RemovalTarget.Revoke(small.grant))
        val gate = CompletableDeferred<Unit>()
        small.host.onPage(small.family, sync = { gate.await() }) {
            confirm { assertEquals("native_collection_delete_irreversible_text", it.message) }
            deny(2)
            state().actions.item("delete")()
            // Nobody's level changes: it is the items' row that waits.
            val waiting = state { it.busy && it.itemsText.endsWith("syncstatus_status_syncing") }
            assertEquals("native_person_owner", waiting.people.single().level)
            gate.complete(Unit)
            screen.click {}
            screen.assertQuiet()
            assertFalse(state().itemsText.endsWith("syncstatus_status_syncing"))
        }
    }

    @Test
    fun `one sentence counts what goes, and says which of it is in the trash`() {
        val note = noteRow("Note")
        listOf(
            listOf(note) to "native_collection_delete_items_plural:1,0",
            listOf(note.copy(deletedDate = note.revisionDate)) to "native_collection_delete_trashed_plural:1,1",
        ).forEach { (rows, sentence) ->
            val small = smallShare()
            rows.forEach { small.host.saved(NativeChange.NewItem(it, small.family.toString())) }
            small.host.onPage(small.family) {
                screen.answers += { args ->
                    assertEquals(sentence, args.message.orEmpty().substringBefore("\n\n"))
                    ConfirmationResult.Deny
                }
                screen.click(state().actions.item("delete"))
                screen.assertQuiet()
            }
        }
    }

    @Test
    fun `an item added since the review shows it again`() {
        val small = smallShare()
        small.addItems()
        small.host.onPage(small.family) {
            confirm { assertTrue("native_collection_delete_items_trashed_plural:3,1" in it.message.orEmpty()) }
            screen.answers += { args ->
                device.saved(NativeChange.NewItem(noteRow("Late"), collection.toString()))
                args.answerPassword(PASSWORD_A)
            }
            confirm { args ->
                val message = args.message.orEmpty()
                assertTrue(message.startsWith("native_change_review_required_text\n\n"), message)
                assertTrue("native_collection_delete_items_trashed_plural:4,1" in message, message)
                assertNotNull(device.collectionRow(collection.toString()))
            }
            approve()
            screen.click(state().actions.item("delete"))
            awaitClosed()
            screen.assertQuiet()
        }
    }

    /** Two items in Family, and one in the trash. */
    private fun SmallShare.addItems() {
        val trashed = noteRow("Trashed").copy(deletedDate = host.now)
        listOf(noteRow("First"), noteRow("Second"), trashed).forEach { row ->
            host.saved(NativeChange.NewItem(row, family.toString()))
        }
    }
}

private fun NativeCollectionState.person(name: String) = people.single { it.name == name }

/** The level [name]'s row shows; null where they have no row. */
private fun NativeCollectionState.level(name: String): String? = people.singleOrNull { it.name == name }?.level

private fun List<ContextItem>.ids() = filterIsInstance<FlatItemAction>().map { it.id }

private fun List<ContextItem>.item(id: String): () -> Unit =
    filterIsInstance<FlatItemAction>().single { it.id == id }.onClick!!
