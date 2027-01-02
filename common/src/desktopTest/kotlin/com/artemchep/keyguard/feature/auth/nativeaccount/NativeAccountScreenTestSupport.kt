@file:Suppress("TooManyFunctions") // What the screens' tests share: the account, its readers, and the screen.

package com.artemchep.keyguard.feature.auth.nativeaccount

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.clipboard.ClipboardService
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.SyncById
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.auth.keyguard.keyguardTestProxy
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.ElevatedAccessResult
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.ElevatedAccessRoute
import com.artemchep.keyguard.feature.detail.DetailBinding
import com.artemchep.keyguard.feature.home.vault.screen.VaultDetailAccess
import com.artemchep.keyguard.feature.home.vault.screen.VaultDetailSelection
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherReferences
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.RouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptCopyDiscard
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeWaitingKit
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeWrapPurpose
import com.artemchep.keyguard.provider.nativeaccount.keys.NoNativeHardwareKey
import com.artemchep.keyguard.provider.nativeaccount.pairing.showingDevice
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.people.NativeDevicePresence
import com.artemchep.keyguard.provider.nativeaccount.people.NativePeerPresence
import com.artemchep.keyguard.provider.nativeaccount.people.NativePeopleNow
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.provider.nativeaccount.people.NativeStorageUsage
import com.artemchep.keyguard.provider.nativeaccount.people.NativeVaultFingerprints
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.share.hostGrant
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringResource
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.Continuation
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

// TEST ONLY: what the tests of a native account's screens share: the account as those screens
// read it, the small shared account most of them start from, and a screen that answers dialogs.

/** TEST ONLY: wraps a person's seed under an app password, as the app does. */
internal val nativeTestWrapping = NativeKeyWrapping(NoNativeHardwareKey())

internal fun SyncDevice.peopleQuery() = NativeAccountPeople(manager, testNativeCrypto)

internal fun SyncDevice.kit() = NativeWaitingKit(manager, testNativeCrypto, nativeTestWrapping, clock)

internal fun SyncDevice.people(): List<NativePerson> = runBlocking { peopleQuery().people(accountId).first() }

internal fun SyncDevice.collections(): Flow<List<DCollection>> = database.collectionQueries
    .getByAccountId(accountId)
    .asFlow()
    .mapToList(Dispatchers.IO)
    .map { rows -> rows.map { it.data_.toDomain(it.revision) } }

/** TEST ONLY: what the screens of [this] device's native account run their actions with. */
internal fun SyncDevice.nativeActions(
    presence: Flow<Map<Id, NativePeerPresence>> = NativeDevicePresence(manager, sessions).presence(accountId),
    peopleNow: Flow<NativePeopleNow> = peopleQuery().peopleNow(accountId),
): NativeAccountActions = NativeAccountActions(
    accountId = accountId,
    people = peopleQuery(),
    host = host(),
    kit = kit(),
    discard = NativeKeptCopyDiscard(manager, testNativeCrypto, clock, blobs),
    formatDate = { it.toString() },
    confirmationRouteFactory = ConfirmationRouteFactoryDefault,
    presence = presence,
    peopleNow = peopleNow,
    fingerprints = fingerprints(),
    storage = NativeStorageUsage(manager),
    formatDay = { "day $it" },
)

/** TEST ONLY: a sync of [this] device's native account, which does what [sync] does. */
internal fun SyncDevice.syncById(sync: suspend () -> Unit) = object : SyncById {
    override fun invoke(accountId: AccountId): IO<Boolean> = {
        assertEquals(this@syncById.accountId, accountId.id)
        sync()
        true
    }
}

/**
 * TEST ONLY: what a screen changes [this] device's native account with, by the [collections] as
 * the app lists them; a sync does what [sync] does.
 */
internal fun SyncDevice.accountChanges(
    actions: NativeAccountActions = nativeActions(),
    collections: Flow<List<DCollection>> = collections(),
    sync: suspend () -> Unit = {},
) = NativeAccountChanges(
    actions = actions,
    collections = collections,
    syncById = syncById(sync),
    syncLimit = 30.seconds,
)

internal fun SyncDevice.fingerprints() = NativeVaultFingerprints(manager, testNativeCrypto)

/** TEST ONLY: a shareable host whose seed opens with [PASSWORD_A], with "Family", and Ann, who can edit it. */
internal class SmallShare(
    val host: SyncDevice,
    val ann: SyncDevice,
    val family: Id,
    val grant: Id,
)

internal fun smallShare(): SmallShare {
    val host = showingDevice("H", type = AccountType.Shareable)
    val family = host.hostCreate("Family")
    val ann = inviteGuest(host, "Ann")
    val grant = host.hostGrant(family, ann.person, GrantLevel.Edit)
    handOver(host, ann)
    return SmallShare(host, ann, family, grant)
}

/** TEST ONLY: wraps [this] device's person's seed under [password], as the app does when it joins. */
internal fun SyncDevice.wrapSeed(password: String) {
    val keys = personKeys()
    try {
        val wrapped = nativeTestWrapping.wrap(
            account = Id.parseHex(token.account),
            person = Id.parseHex(token.person),
            purpose = NativeWrapPurpose.SigningSeed,
            password = password,
            secret = keys.signingSeed,
        )
        locked { database ->
            val stored = database.accountQueries.getByAccountId(accountId).executeAsOne().data_
                as NativeAccountToken
            database.accountQueries.insert(accountId = accountId, data = stored.copy(signingSeed = wrapped))
        }
    } finally {
        keys.signingSeed.fill(0)
        keys.sealingSecret.fill(0)
    }
}

/** The token of [this] device's account as the database holds it now; the one it was made with once it is gone. */
internal fun SyncDevice.storedToken(): NativeAccountToken = locked { database ->
    database.accountQueries.getByAccountId(accountId).executeAsOneOrNull()?.data_ as? NativeAccountToken
} ?: token

/** The items of the native account as the account's screen shows them now, with its [token] as it is now. */
internal suspend fun NativeFakeScreen.items(
    device: SyncDevice,
    token: NativeAccountToken = device.storedToken(),
    awaitStorage: Boolean = false,
): NativeAccountItems = create()
    .nativeAccountItemsFlow(
        actions = device.nativeActions(),
        tokenFlow = flowOf(token),
    )
    .first { !awaitStorage || it.storage.isNotEmpty() }

/** Runs a click, and waits for what it does. */
internal suspend fun NativeFakeScreen.click(onClick: () -> Unit) {
    onClick()
    withTimeout(60.seconds) { actions.toList().joinAll() }
}

/**
 * Closes this screen while its next dialog is shown, as navigation does: the dialog gives its
 * [answer] first, then the screen goes, in one go on the main thread.
 */
internal fun NativeFakeScreen.closeDuringDialog(
    answer: (ConfirmationRoute.Args) -> ConfirmationResult = { ConfirmationResult.Deny },
) {
    answers += { args ->
        val result = answer(args)
        val closing = CountDownLatch(1)
        scope.launch(Dispatchers.Main) {
            closing.countDown()
            // Longer than the change takes to go on.
            CountDownLatch(1).await(100, TimeUnit.MILLISECONDS)
            screenScope.cancel()
        }
        closing.await()
        result
    }
}

/** No message, no error, and every answer was asked for. */
internal fun NativeFakeScreen.assertQuiet() {
    assertEquals(emptyList(), messages.toList())
    assertEquals(emptyList(), errors.toList())
    assertTrue(answers.isEmpty() && kitAnswers.isEmpty(), "A dialog was not shown.")
}

/**
 * TEST ONLY: a screen that answers each confirmation with the next of [answers] and each
 * shown kit's code with the next of [kitAnswers], records its messages, what it [copied] and
 * the other routes it opens, counts in [closed] how many times it closed itself, and saves its
 * fields in [persisted]. A resource translates to its key, and its arguments after a colon.
 */
internal class NativeFakeScreen {
    val errors = ConcurrentLinkedQueue<Throwable>()
    val copied = ConcurrentLinkedQueue<String>()
    val concealed = ConcurrentLinkedQueue<Boolean>()
    val messages = ConcurrentLinkedQueue<Any>()
    val answers = ConcurrentLinkedQueue<(ConfirmationRoute.Args) -> ConfirmationResult>()
    val kitAnswers = ConcurrentLinkedQueue<(CharArray) -> NativeKitCodeResult>()
    val routes = ConcurrentLinkedQueue<Any>()
    val closed = AtomicInteger()

    /** This screen is the one shown, not one below another. */
    val started = MutableStateFlow(true)
    val persisted = mutableMapOf<String, MutableStateFlow<Any?>>()
    val actions = ConcurrentLinkedQueue<Job>()
    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> errors += e },
    )

    /** What ends where the screen closes; an action goes on without it. */
    val screenScope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job))

    /** Records the text and sensitivity flag without posting a message. */
    private val clipboard = keyguardTestProxy<ClipboardService> { method, args ->
        when (method) {
            "setPrimaryClip" -> {
                copied.add(args[0] as String)
                concealed.add(args[1] as Boolean)
            }

            "hasCopyNotification" -> true

            else -> Unit
        }
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod") // One branch for each call of the screen.
    fun create(): RememberStateFlowScope = keyguardTestProxy { method, args ->
        when (method) {
            "getCoroutineContext" -> scope.coroutineContext

            "getAppScope" -> scope

            "getScreenScope" -> screenScope

            "getScreenId" -> "account"

            "getContext" -> LeContext()

            "isScreenClosed" -> true

            "isStartedFlow" -> started

            "translate" -> {
                val key = when (val res = args[0]) {
                    is StringResource -> res.key
                    is PluralStringResource -> res.key
                    else -> error("Unexpected resource: $res")
                }
                val formatted = args.drop(1)
                    .filterNot { it is Continuation<*> }
                    .flatMap { if (it is Array<*>) it.toList() else emptyList() }
                when {
                    key == "generic_list_separator" -> ", "
                    formatted.isEmpty() -> key
                    else -> "$key:${formatted.joinToString(",")}"
                }
            }

            "message" -> {
                messages += args[0]!!
                Unit
            }

            "copier" -> CopyText(
                clipboardService = clipboard,
                translator = keyguardTestProxy<TranslatorScope> { _, _ -> error("Nothing is translated.") },
                onMessage = { messages += it },
            )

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
                val intents = (args[0] as? NavigationIntent.Composite)?.list ?: listOf(args[0])
                if (intents.any { it is NavigationIntent.PopById }) closed.incrementAndGet()
                val route = intents.firstNotNullOfOrNull { (it as? NavigationIntent.NavigateToRoute)?.route }
                val inner = (route as? RouteResultReceiver<*>)?.innerRoute
                when (inner) {
                    is ConfirmationRoute -> {
                        @Suppress("UNCHECKED_CAST")
                        val receiver = route as RouteResultReceiver<ConfirmationResult>
                        val answer = checkNotNull(answers.poll()) { "A dialog nobody answers: ${inner.args.title}" }
                        receiver.resultTransmitter(answer(inner.args))
                    }

                    is NativeKitCodeRoute -> {
                        @Suppress("UNCHECKED_CAST")
                        val receiver = route as RouteResultReceiver<NativeKitCodeResult>
                        val answer = checkNotNull(kitAnswers.poll()) { "A code nobody answers." }
                        receiver.resultTransmitter(answer(inner.paper))
                    }

                    else -> if (route != null) routes += route
                }
                Unit
            }

            else -> error("Unexpected screen call: $method")
        }
    }
}

/** Runs [block] with a new screen, which must report no error, and closes it. */
internal suspend fun withScreen(block: suspend (NativeFakeScreen) -> Unit) {
    val screen = NativeFakeScreen()
    try {
        block(screen)
        assertEquals(emptyList(), screen.errors.toList())
    } finally {
        screen.scope.cancel()
    }
}

internal fun RememberStateFlowScope.nativeVaultDetail(
    account: DAccount,
    cipher: DSecret,
    collection: DCollection,
) = VaultDetailAccess(
    DetailBinding(this),
    VaultDetailSelection(account, cipher, listOf(collection), CipherReferences(), write = true, conceal = false),
)

/** Answers the verification that the screen has asked for. */
internal fun NativeFakeScreen.answer(result: ElevatedAccessResult) {
    val receiver = assertIs<RouteResultReceiver<*>>(routes.poll())
    assertIs<ElevatedAccessRoute>(receiver.innerRoute)
    @Suppress("UNCHECKED_CAST")
    (receiver as RouteResultReceiver<ElevatedAccessResult>).resultTransmitter(result)
}

/** Picks "Scan a code" or "Show a code" in the popup that asks which device shows it. */
internal fun List<ContextItem>.pickMethod(scan: Boolean) {
    val id = if (scan) "scan" else "show"
    val action = filterIsInstance<FlatItemAction>().single { it.id == id }
    checkNotNull(action.onClick).invoke()
}

/** Only the verification dialog can receive the password. */
internal fun ConfirmationRoute.Args.answerPassword(password: String): ConfirmationResult {
    val field = items.single() as ConfirmationRoute.Args.Item.StringItem
    assertEquals(NATIVE_HOST_PASSWORD_KEY, field.key)
    assertTrue(field.ephemeral)
    assertEquals("", field.value)
    assertEquals(null, confirmLabel)
    return ConfirmationResult.Confirm(mapOf(field.key to password))
}
