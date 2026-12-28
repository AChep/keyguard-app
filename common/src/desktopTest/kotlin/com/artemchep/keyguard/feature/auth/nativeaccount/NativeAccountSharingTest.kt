package com.artemchep.keyguard.feature.auth.nativeaccount

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.feature.auth.keyguard.keyguardTestProxy
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.confirmation.ConfirmationState
import com.artemchep.keyguard.feature.confirmation.confirmationStateProducer
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.nativeaccount.codec.OBJECT_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.RouteResultReceiver
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeSharingSubject
import com.artemchep.keyguard.provider.nativeaccount.pairing.PASSWORD_A
import com.artemchep.keyguard.provider.nativeaccount.pairing.showingDevice
import com.artemchep.keyguard.provider.nativeaccount.pairing.statementIds
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringResource
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.Continuation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * The way in to a shareable native account's commands on the account's screen: which rows are
 * there, and that what its dialogs give reaches the host's commands.
 */
@Suppress("TooManyFunctions") // The cases, and the screen's helpers.
class NativeAccountSharingTest {
    private fun SyncDevice.people(): List<NativePerson> = runBlocking {
        NativeAccountPeople(manager, testNativeCrypto).people(accountId).first()
    }

    private fun SyncDevice.shown() = nativeSharingPeople(token, people())

    @Test
    fun `a private account shows nothing`() {
        assertEquals(emptyList(), firstDevice().shown())
    }

    @Test
    fun `the host's active device shows the active people, its own first`() {
        val host = shareableHost()
        val ann = inviteGuest(host, "Ann")
        assertEquals(listOf(host.token.person, ann.token.person), host.shown().map { it.id.toString() })
        // A person that is not active is not in the row.
        val removed = nativeSharingPeople(
            host.token,
            host.people().map { if (it.isHost) it else it.copy(active = false) },
        )
        assertEquals(listOf(host.token.person), removed.map { it.id.toString() })
    }

    @Test
    fun `a guest's device shows nothing`() {
        val host = shareableHost()
        val ann = inviteGuest(host, "Ann")
        assertEquals(emptyList(), ann.shown())
    }

    @Test
    fun `a device of the host that was removed shows nothing`() {
        val host = shareableHost()
        val second = pairDevice(host, "H2")
        assertEquals(listOf(host.token.person), second.shown().map { it.id.toString() })
        assertIs<NativeHostAnswer.Signed>(runBlocking { second.removeDevice(second.device) })
        assertEquals(emptyList(), second.shown())
    }

    @Test
    fun `a collection made through the actions reaches the command, and the people row counts the people`() =
        runBlocking {
            val host = showingDevice("H", type = AccountType.Shareable)
            inviteGuest(host, "Ann")
            val screen = FakeScreen()
            try {
                val people = screen.items(host).single() as VaultViewItem.Action
                assertEquals("native_people", people.id)
                assertEquals("native_people_count_plural:2", people.title)

                screen.answers += { args ->
                    assertEquals("continue_", args.confirmLabel)
                    assertTrue(args.items.none { it.key == NATIVE_HOST_PASSWORD_KEY })
                    ConfirmationResult.Confirm(mapOf("name" to "Family"))
                }
                screen.answers += { it.answerPassword(PASSWORD_A) }
                screen.createCollection(host)
                val family = host.collections().first().single()
                assertEquals("Family", family.name)
                assertEquals(emptyList(), screen.messages.toList())
                assertEquals(emptyList(), screen.errors.toList())
            } finally {
                screen.scope.cancel()
            }
        }

    @Test
    fun `one approval creates a collection with the selected people and levels`() = runBlocking {
        val host = showingDevice("H", type = AccountType.Shareable)
        val first = inviteGuest(host, "Ann")
        val second = inviteGuest(host, "Ben")
        val screen = FakeScreen()
        try {
            screen.answers += { args ->
                assertTrue(args.items.none { it.key == NATIVE_HOST_PASSWORD_KEY })
                // A row for each person, who starts without access.
                val rows = args.items.filterIsInstance<ConfirmationRoute.Args.Item.EnumItem>()
                assertEquals(listOf<String?>("Ann", "Ben"), rows.map { it.title })
                rows.forEach { row ->
                    assertEquals("native_person_no_access", row.items.single { it.key == row.value }.title)
                    assertEquals(row.value, row.menu?.emptyKey)
                    assertNotNull(row.leading)
                }
                ConfirmationResult.Confirm(
                    mapOf(
                        "name" to "Family",
                        first.person.toString() to GrantLevel.View.name,
                        second.person.toString() to GrantLevel.Edit.name,
                    ),
                )
            }
            screen.answers += { it.answerPassword(PASSWORD_A) }
            screen.createCollection(host)
            val people = host.people().associateBy { it.id }
            assertEquals(GrantLevel.View, people.getValue(first.person).grants.single().level)
            assertEquals(GrantLevel.Edit, people.getValue(second.person).grants.single().level)
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `refusing a long collection name keeps the name and grants for correction`() = runBlocking {
        val host = showingDevice("H", type = AccountType.Shareable)
        val guest = inviteGuest(host, "Ann").person.toString()
        // Collection names are item data, so the payload limit applies.
        val name = "A".repeat(OBJECT_LIMIT)
        val screen = FakeScreen()
        try {
            val before = host.statementIds()
            screen.answers += { ConfirmationResult.Confirm(mapOf("name" to name, guest to GrantLevel.View.name)) }
            screen.answers += { it.answerPassword(PASSWORD_A) }
            screen.answers += { draft ->
                assertTrue(!draft.message.isNullOrBlank())
                assertEquals(name, draft.items.single { it.key == "name" }.value)
                assertEquals(GrantLevel.View.name, draft.items.single { it.key == guest }.value)
                ConfirmationResult.Deny
            }
            screen.createCollection(host)
            assertTrue(screen.answers.isEmpty())
            assertEquals(before, host.statementIds())
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `a grant reports when the signing device was removed during approval`() = runBlocking {
        val host = showingDevice("H", type = AccountType.Shareable)
        val family = host.hostCreate("Family")
        val guest = inviteGuest(host, "Ann")
        val screen = NativeFakeScreen()
        try {
            screen.answers += { ConfirmationResult.Confirm(mapOf(family.toString() to GrantLevel.View.name)) }
            screen.answers += {
                assertIs<NativeHostAnswer.Signed>(runBlocking { host.removeDevice(host.device) })
                it.answerPassword(PASSWORD_A)
            }
            screen.create().grantNativeAccess(
                host.accountId,
                guest.person,
                host.host(),
                ConfirmationRouteFactoryDefault,
            )
            val message = assertIs<ToastMessage>(screen.messages.single())
            assertEquals("error_native_host_action_unavailable", message.title)
            assertTrue(host.people().single { it.id == guest.person }.grants.isEmpty())
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `where nobody is left to give access to, or nothing to give, a message says so`() = runBlocking {
        val small = smallShare()
        // Family is the only collection, and Ann is the only guest and can edit it.
        listOf(
            NativeSharingSubject.Collection(small.family) to "native_share_everyone",
            NativeSharingSubject.Guest(small.ann.person) to "native_share_already_can_edit_all",
        ).forEach { (subject, message) ->
            val screen = NativeFakeScreen()
            try {
                screen.create().editNativeAccess(
                    accountId = small.host.accountId,
                    host = small.host.host(),
                    factory = ConfirmationRouteFactoryDefault,
                    subject = subject,
                )
                assertEquals(message, assertIs<ToastMessage>(screen.messages.single()).title)
            } finally {
                screen.scope.cancel()
            }
        }
    }

    @Test
    fun `a title shows a name on one line, and cuts a long one between its characters`() {
        val sixty = "a".repeat(60)
        assertEquals(sixty, cutNativeName(sixty))
        assertEquals("$sixty…", cutNativeName("${sixty}b"))
        // An emoji is one character of two chars: it is there or not, never half of it.
        val emoji = "\uD83D\uDE00"
        assertEquals("${"a".repeat(59)}$emoji…", cutNativeName("${"a".repeat(59)}${emoji}b"))
        assertEquals("$sixty…", cutNativeName("$sixty$emoji"))
        assertEquals("a b  c\u00A0d", cutNativeName("a\nb\r\u2028c\u00A0d"))
        assertEquals("", cutNativeName(""))
    }

    @Test
    fun `a wrong app password marks the retry field and signs nothing`() = runBlocking {
        val host = showingDevice("H", type = AccountType.Shareable)
        val screen = FakeScreen()
        try {
            val before = host.statementIds()
            screen.answers += {
                ConfirmationResult.Confirm(mapOf("name" to "Family"))
            }
            screen.answers += { it.answerPassword("wrong") }
            screen.answers += { retry ->
                assertNull(retry.message)
                val field = assertIs<ConfirmationRoute.Args.Item.StringItem>(retry.items.single())
                assertEquals("error_incorrect_password", field.initialError)
                assertEquals("", field.value)
                ConfirmationResult.Deny
            }
            screen.answers += { draft ->
                assertNull(draft.message)
                assertEquals("Family", draft.items.single().value)
                ConfirmationResult.Deny
            }
            screen.createCollection(host)
            assertEquals(before, host.statementIds())
            assertTrue(host.collections().first().isEmpty())
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `a retry error clears on edit and the app password stays out of saved state`() = runBlocking {
        val host = showingDevice("H", type = AccountType.Shareable)
        val screen = FakeScreen()
        try {
            var shown: ConfirmationRoute.Args? = null
            screen.answers += { ConfirmationResult.Confirm(mapOf("name" to "Family")) }
            screen.answers += { it.answerPassword("wrong") }
            screen.answers += { args ->
                shown = args
                ConfirmationResult.Deny
            }
            screen.answers += { ConfirmationResult.Deny }
            screen.createCollection(host)
            val args = checkNotNull(shown)

            // The dialog itself, on a screen that records what it saves.
            val dialog = FakeScreen()
            var result: ConfirmationResult? = null
            val states = dialog.create().confirmationStateProducer(
                args = args,
                transmitter = object : RouteResultTransmitter<ConfirmationResult> {
                    override fun invoke(unit: ConfirmationResult) {
                        result = unit
                    }
                },
                fileService = keyguardTestProxy<FileService> { method, _ -> error("Unexpected file call: $method") },
            ).stateIn(dialog.scope, SharingStarted.Eagerly, null)
            fun ConfirmationState.field(key: String) =
                items.getOrNull()?.firstOrNull { it.key == key } as? ConfirmationState.Item.StringItem
            val initial = withTimeout(10.seconds) {
                states.filterNotNull().first { it.field(NATIVE_HOST_PASSWORD_KEY) != null }
            }
            assertNull(initial.onConfirm)
            val retry = checkNotNull(initial.field(NATIVE_HOST_PASSWORD_KEY))
            assertEquals("error_incorrect_password", retry.state.error)
            retry.state.onChange!!.invoke("x")
            val edited = withTimeout(10.seconds) { states.filterNotNull().first { it.onConfirm != null } }
            val field = checkNotNull(edited.field(NATIVE_HOST_PASSWORD_KEY))
            assertNull(field.state.error)
            field.state.onChange!!.invoke("")
            val cleared = withTimeout(10.seconds) { states.filterNotNull().first { it.onConfirm == null } }
            val blank = checkNotNull(cleared.field(NATIVE_HOST_PASSWORD_KEY))
            assertEquals("error_must_not_be_blank", blank.state.error)
            blank.state.onChange!!.invoke(SECRET)
            val filled = withTimeout(10.seconds) { states.filterNotNull().first { it.onConfirm != null } }
            filled.onConfirm!!.invoke()
            assertEquals(SECRET, (result as ConfirmationResult.Confirm).data[NATIVE_HOST_PASSWORD_KEY])
            assertNull(dialog.persisted.keys.firstOrNull { it.contains(NATIVE_HOST_PASSWORD_KEY) })
            assertTrue(dialog.persisted.values.none { it.value.toString().contains(SECRET) })
            dialog.scope.cancel()
        } finally {
            screen.scope.cancel()
        }
    }

    private fun SyncDevice.collections(): Flow<List<DCollection>> = database.collectionQueries
        .getByAccountId(accountId)
        .asFlow()
        .mapToList(Dispatchers.IO)
        .map { rows -> rows.map { it.data_.toDomain() } }

    /** The items of the sharing as the screen shows them now. */
    private suspend fun FakeScreen.items(host: SyncDevice): List<VaultViewItem> = create()
        .nativeSharingItemsFlow(
            accountId = host.accountId,
            tokenFlow = flowOf(host.token),
            people = NativeAccountPeople(host.manager, testNativeCrypto).peopleNow(host.accountId),
        )
        .first()

    private suspend fun FakeScreen.createCollection(host: SyncDevice) =
        create().createNativeCollection(host.accountId, host.host(), ConfirmationRouteFactoryDefault)

    /**
     * TEST ONLY: a screen that answers each dialog with the next of [answers], records its
     * messages, and saves its fields in [persisted]. A resource translates to its key, and its
     * arguments after a colon.
     */
    private class FakeScreen {
        val errors = ConcurrentLinkedQueue<Throwable>()
        val messages = ConcurrentLinkedQueue<Any>()
        val answers = ConcurrentLinkedQueue<(ConfirmationRoute.Args) -> ConfirmationResult>()
        val persisted = mutableMapOf<String, MutableStateFlow<Any?>>()
        val actions = ConcurrentLinkedQueue<Job>()
        val scope = CoroutineScope(
            SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> errors += e },
        )

        @Suppress("CyclomaticComplexMethod") // One branch for each call of the screen.
        fun create(): RememberStateFlowScope = keyguardTestProxy { method, args ->
            when (method) {
                "getCoroutineContext" -> scope.coroutineContext

                "getAppScope", "getScreenScope" -> scope

                "getScreenId" -> "account"

                "getContext" -> LeContext()

                "isScreenClosed" -> true

                "translate" -> {
                    val key = when (val res = args[0]) {
                        is StringResource -> res.key
                        is PluralStringResource -> res.key
                        else -> error("Unexpected resource: $res")
                    }
                    val formatted = args.drop(1)
                        .filterNot { it is Continuation<*> }
                        .flatMap { if (it is Array<*>) it.toList() else emptyList() }
                    if (formatted.isEmpty()) key else "$key:${formatted.joinToString(",")}"
                }

                "message" -> {
                    messages += args[0]!!
                    Unit
                }

                "action" -> {
                    @Suppress("UNCHECKED_CAST")
                    val block = args[0] as suspend () -> Unit
                    actions += scope.launch { block() }
                    Unit
                }

                "mutablePersistedFlow" -> persisted.getOrPut(args[0] as String) {
                    @Suppress("UNCHECKED_CAST")
                    val initial = args.last() as () -> Any?
                    MutableStateFlow(initial())
                }

                "navigate" -> {
                    val intent = args[0]
                    if (intent is NavigationIntent.NavigateToRoute) {
                        val route = intent.route
                        if (route is RouteResultReceiver<*> && route.innerRoute is ConfirmationRoute) {
                            @Suppress("UNCHECKED_CAST")
                            val receiver = route as RouteResultReceiver<ConfirmationResult>
                            val answer = checkNotNull(answers.poll()) { "A dialog nobody answers." }
                            receiver.resultTransmitter(answer((route.innerRoute as ConfirmationRoute).args))
                        }
                    }
                    Unit
                }

                else -> error("Unexpected screen call: $method")
            }
        }
    }

    private companion object {
        const val SECRET = "the typed app password"
    }
}
