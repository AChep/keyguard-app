package com.artemchep.keyguard.feature.googledrive

import com.artemchep.keyguard.common.exception.GoogleDrivePickerException
import com.artemchep.keyguard.common.model.GoogleDriveLocation
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.service.googledrive.GoogleAuthorization
import com.artemchep.keyguard.common.service.googledrive.GoogleAuthorizationCode
import com.artemchep.keyguard.common.service.googledrive.GoogleAuthorizationPrompt
import com.artemchep.keyguard.common.service.googledrive.GoogleBrowserPrompt
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveAuthService
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveClientFactory
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveKeyguardFiles
import com.artemchep.keyguard.common.service.googledrive.GoogleDrivePicker
import com.artemchep.keyguard.common.service.googledrive.GoogleDrivePickerTexts
import com.artemchep.keyguard.common.service.googledrive.GoogleOAuthClientConfig
import com.artemchep.keyguard.common.service.googledrive.GoogleOAuthRedirect
import com.artemchep.keyguard.common.service.googledrive.GoogleOAuthRequest
import com.artemchep.keyguard.common.service.googledrive.GooglePlatformPrompt
import com.artemchep.keyguard.common.service.googledrive.GoogleTokenSource
import com.artemchep.keyguard.common.service.googledrive.InMemoryGoogleDriveClient
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.impl.ListGoogleDriveItemsImpl
import com.artemchep.keyguard.common.usecase.impl.PrepareGoogleDriveLocationImpl
import com.artemchep.keyguard.core.store.bitwarden.OAuthAccount
import com.artemchep.keyguard.core.store.bitwarden.OAuthGrant
import com.artemchep.keyguard.feature.loading.LoadingTask
import com.artemchep.keyguard.feature.loading.ReadableExceptionMessage
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
import com.artemchep.keyguard.feature.navigation.keyboard.KeyPress
import com.artemchep.keyguard.feature.navigation.state.DiskHandle
import com.artemchep.keyguard.feature.navigation.state.PersistedStorage
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.ScreenAppearance
import com.artemchep.keyguard.feature.remotepicker.RemotePickerState
import com.artemchep.keyguard.feature.remotepicker.messageRes
import com.artemchep.keyguard.platform.LeBundle
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.util.googledrive.GoogleDrive
import com.artemchep.keyguard.util.googledrive.GoogleOAuthTokens
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringResource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class GoogleDriveSettingsStateProducerTest {
    private val drive = InMemoryGoogleDriveClient()
    private val account = OAuthAccount(
        providerAccountId = "p1",
        email = "user@example.com",
        grant = OAuthGrant.GooglePlayServices,
    )

    @Test
    fun `a sign-in shows the folders and picks the default one`() = runFixtureTest {
        drive.putFolder(DEFAULT_BACKUPS_FOLDER)
        drive.putFolder("Other")
        val fixture = fixture(GoogleDriveSettingsRoute.Args())

        val signedOut = fixture.state()
        assertNull(signedOut.onSave)
        assertEquals(DEFAULT_BACKUPS_FOLDER, signedOut.folderName?.text)
        assertNotNull(assertIs<GoogleDriveSettingsState.Account.SignedOut>(signedOut.account).onSignIn).invoke()
        settle()
        val prompt = assertIs<GooglePlatformPrompt>(fixture.state().prompt)
        assertTrue(prompt.selectAccount)
        prompt.complete(tokens())
        settle()

        val signedIn = fixture.state()
        assertNull(signedIn.prompt)
        assertEquals("user@example.com", assertIs<GoogleDriveSettingsState.Account.SignedIn>(signedIn.account).email)
        val items = assertIs<GoogleDriveSettingsState.Items.Loaded>(signedIn.items).items
        assertEquals(listOf(DEFAULT_BACKUPS_FOLDER, "Other"), items.map { it.title })
        assertEquals(listOf(true, false), items.map { it.selected })
        assertNotNull(signedIn.onSave)
    }

    @Test
    fun `a closed sign-in stays signed out`() = runFixtureTest {
        val fixture = fixture(GoogleDriveSettingsRoute.Args())

        assertNotNull(assertIs<GoogleDriveSettingsState.Account.SignedOut>(fixture.state().account).onSignIn).invoke()
        settle()
        val waiting = fixture.state()
        // The platform shows UI of its own to close the sign-in.
        assertNull(waiting.onCancelSignIn)
        assertNotNull(waiting.prompt).cancel()
        settle()

        val state = fixture.state()
        assertNull(state.prompt)
        assertNotNull(assertIs<GoogleDriveSettingsState.Account.SignedOut>(state.account).onSignIn)
        assertTrue(fixture.scope.failures.isEmpty())
    }

    @Test
    fun `a browser sign-in is cancelled from the screen`() = runFixtureTest {
        val fixture = fixture(GoogleDriveSettingsRoute.Args(), browser = true)

        assertNull(fixture.state().onCancelSignIn)
        assertNotNull(assertIs<GoogleDriveSettingsState.Account.SignedOut>(fixture.state().account).onSignIn).invoke()
        settle()
        val waiting = fixture.state()
        assertIs<GoogleBrowserPrompt>(waiting.prompt)
        assertNull(assertIs<GoogleDriveSettingsState.Account.SignedOut>(waiting.account).onSignIn)
        assertNotNull(waiting.onCancelSignIn).invoke()
        settle()

        val state = fixture.state()
        assertNull(state.prompt)
        assertNull(state.onCancelSignIn)
        assertNotNull(assertIs<GoogleDriveSettingsState.Account.SignedOut>(state.account).onSignIn)
        assertTrue(fixture.scope.failures.isEmpty())
    }

    @Test
    fun `a browser sign-in can not be cancelled once the browser is done`() = runFixtureTest {
        val exchange = CompletableDeferred<Unit>()
        val fixture = fixture(GoogleDriveSettingsRoute.Args(), browser = true, exchange = exchange)

        assertNotNull(assertIs<GoogleDriveSettingsState.Account.SignedOut>(fixture.state().account).onSignIn).invoke()
        settle()
        val prompt = assertIs<GoogleBrowserPrompt>(fixture.state().prompt)
        prompt.result.complete(GoogleAuthorizationCode(code = "code", verifier = "verifier", redirectUri = "uri"))
        settle()

        // The code is exchanged; the screen stays busy.
        val exchanging = fixture.state()
        assertNull(exchanging.prompt)
        assertNull(exchanging.onCancelSignIn)
        assertTrue(exchanging.isBusy)
        assertNull(assertIs<GoogleDriveSettingsState.Account.SignedOut>(exchanging.account).onSignIn)
        exchange.complete(Unit)
        settle()

        assertIs<GoogleDriveSettingsState.Account.SignedIn>(fixture.state().account)
        assertTrue(fixture.scope.failures.isEmpty())
    }

    @Test
    fun `a tapped folder is saved by its ID`() = runFixtureTest {
        drive.putFolder("Backups")
        val tapped = drive.putFolder("Backups")
        val fixture = fixture(GoogleDriveSettingsRoute.Args(account = account, folderName = "Other"))

        val items = assertIs<GoogleDriveSettingsState.Items.Loaded>(fixture.state().items).items
        items.last().onClick()
        settle()
        val state = fixture.state()
        assertEquals("Backups", state.folderName?.text)
        val selected = assertIs<GoogleDriveSettingsState.Items.Loaded>(state.items).items.map { it.selected }
        assertEquals(listOf(false, true), selected)
        assertNotNull(state.onSave).invoke()
        settle()

        val folder = assertIs<GoogleDriveLocation.Folder>(fixture.results.single().location)
        assertEquals(tapped.id, folder.folderId)
        assertIs<NavigationIntent.PopById>(fixture.scope.navigation.single())
    }

    @Test
    fun `a new database with a taken name shows the error in the field`() = runFixtureTest {
        val folder = drive.putFolder("Keyguard")
        drive.putFile("vault.kdbx", parentId = folder.id)
        val fixture = fixture(
            GoogleDriveSettingsRoute.Args(
                account = account,
                folderName = "Keyguard",
                fileName = "vault.kdbx",
                purpose = GoogleDriveSettingsRoute.Purpose.KeePassDatabase,
                keePassMode = GoogleDriveSettingsRoute.KeePassMode.Create,
            ),
        )

        assertNotNull(fixture.state().onSave).invoke()
        settle()

        val state = fixture.state()
        // The fake scope translates a resource to its key.
        val taken = RemotePickerState.FileNameError.AlreadyExists.messageRes().first.key
        assertEquals(taken, state.fileName?.error)
        assertNull(state.onSave)
        assertTrue(fixture.results.isEmpty())
        // Another name may be saved.
        assertNotNull(assertNotNull(state.fileName).onChange).invoke("other.kdbx")
        settle()
        val renamed = fixture.state()
        assertNull(renamed.fileName?.error)
        assertNotNull(renamed.onSave)
    }

    @Test
    fun `an existing database is opened by tapping it`() = runFixtureTest {
        val folder = drive.putFolder("Keyguard")
        val database = drive.putFile(
            name = "work.kdbx",
            parentId = folder.id,
            appProperties = mapOf(
                GoogleDriveKeyguardFiles.APP_PROPERTY to GoogleDriveKeyguardFiles.APP_PROPERTY_KEEPASS,
            ),
        )
        val fixture = fixture(
            GoogleDriveSettingsRoute.Args(
                account = account,
                purpose = GoogleDriveSettingsRoute.Purpose.KeePassDatabase,
                keePassMode = GoogleDriveSettingsRoute.KeePassMode.Open,
            ),
        )

        val state = fixture.state()
        assertNull(state.folderName)
        assertNull(state.onSave)
        val item = assertIs<GoogleDriveSettingsState.Items.Loaded>(state.items).items.single()
        assertEquals("Keyguard", item.text)
        item.onClick()

        val file = assertIs<GoogleDriveLocation.File>(fixture.results.single().location)
        assertEquals(database.id, file.fileId)
        assertEquals(folder.id, file.parentId)
        assertEquals("Keyguard/work.kdbx", file.pathHint)
    }

    @Test
    fun `a database picked in Google Drive is opened`() = runFixtureTest {
        val fixture = fixture(openDatabaseArgs())

        val onPick = assertNotNull(fixture.state().onPick)
        onPick()
        val waiting = fixture.state()
        assertEquals(FakePicker.URL, waiting.picker?.url)
        assertNull(waiting.onPick)
        assertTrue(waiting.isBusy)
        val picked = GoogleDriveLocation.File(account = account, fileId = "f1", fileName = "old.kdbx")
        picker.picked.complete(picked)
        val done = fixture.state()

        assertNull(done.picker)
        assertEquals(picked, fixture.results.single().location)
        assertEquals("google_drive_picker_title", picker.texts?.title)
    }

    @Test
    fun `a picked file can not be cancelled while it is marked`() = runFixtureTest {
        val marked = CompletableDeferred<Unit>()
        picker.marked = marked
        val fixture = fixture(openDatabaseArgs())

        assertNotNull(fixture.state().onPick).invoke()
        assertNotNull(fixture.state().picker)
        val picked = GoogleDriveLocation.File(account = account, fileId = "f1", fileName = "old.kdbx")
        picker.picked.complete(picked)

        // The page is done; the screen stays busy.
        val marking = fixture.state()
        assertNull(marking.picker)
        assertNull(marking.onPick)
        assertTrue(marking.isBusy)
        assertTrue(fixture.results.isEmpty())
        marked.complete(Unit)
        fixture.state()

        assertEquals(picked, fixture.results.single().location)
    }

    @Test
    fun `a pick that the page never ends is an error`() = runFixtureTest {
        val fixture = fixture(openDatabaseArgs())

        assertNotNull(fixture.state().onPick).invoke()
        assertNotNull(fixture.state().picker)
        advance(11.minutes)

        val state = fixture.state()
        assertNull(state.picker)
        assertNotNull(state.onPick)
        assertEquals(listOf(GoogleDrivePickerException().message), fixture.scope.failures)
        assertTrue(fixture.results.isEmpty())
    }

    @Test
    fun `a cancelled pick stays on the screen`() = runFixtureTest {
        val fixture = fixture(openDatabaseArgs())

        assertNotNull(fixture.state().onPick).invoke()
        assertNotNull(fixture.state().picker).onCancel()
        val state = fixture.state()

        assertNull(state.picker)
        assertNotNull(state.onPick)
        assertTrue(fixture.results.isEmpty())
        assertTrue(fixture.scope.failures.isEmpty())
    }

    @Test
    fun `only an existing database is picked in Google Drive`() = runFixtureTest {
        val folder = fixture(
            GoogleDriveSettingsRoute.Args(
                account = account,
                purpose = GoogleDriveSettingsRoute.Purpose.Folder,
            ),
        )
        val create = fixture(
            GoogleDriveSettingsRoute.Args(
                account = account,
                purpose = GoogleDriveSettingsRoute.Purpose.KeePassDatabase,
                keePassMode = GoogleDriveSettingsRoute.KeePassMode.Create,
            ),
        )

        assertNull(folder.state().onPick)
        assertNull(create.state().onPick)
    }

    private fun openDatabaseArgs() = GoogleDriveSettingsRoute.Args(
        account = account,
        purpose = GoogleDriveSettingsRoute.Purpose.KeePassDatabase,
        keePassMode = GoogleDriveSettingsRoute.KeePassMode.Open,
    )

    /**
     * The fixture runs in a scope of its own: unlike work in the
     * `backgroundScope`, its work runs when the test advances.
     */
    private fun runFixtureTest(
        block: suspend FixtureTestScope.() -> Unit,
    ) = runTest {
        val fixtureScope = CoroutineScope(coroutineContext + Job())
        try {
            FixtureTestScope(this, fixtureScope).block()
        } finally {
            fixtureScope.cancel()
        }
    }

    private inner class FixtureTestScope(
        private val testScope: TestScope,
        private val fixtureScope: CoroutineScope,
    ) {
        val picker = FakePicker()

        fun settle() = testScope.settle()

        /** Runs the work that is due within the [duration], such as a timeout. */
        fun advance(duration: Duration) {
            testScope.advanceTimeBy(duration)
            testScope.runCurrent()
        }

        fun fixture(
            args: GoogleDriveSettingsRoute.Args,
            browser: Boolean = false,
            /** Holds the exchange of a sign-in until it completes. */
            exchange: Deferred<Unit>? = null,
        ): Fixture {
            val scope = TestStateScope(fixtureScope)
            val results = mutableListOf<GoogleDriveSettingsResult>()
            val transmitter = object : RouteResultTransmitter<GoogleDriveSettingsResult> {
                override fun invoke(result: GoogleDriveSettingsResult) {
                    results += result
                }
            }
            val factory = GoogleDriveClientFactory { drive }
            val states = flow {
                val flow = scope.googleDriveSettingsStateProducer(
                    route = GoogleDriveSettingsRoute(args),
                    transmitter = transmitter,
                    authService = FakeAuthService(account, browser, exchange),
                    picker = picker,
                    listItems = ListGoogleDriveItemsImpl(factory),
                    prepareLocation = PrepareGoogleDriveLocationImpl(factory),
                )
                emitAll(flow)
            }.stateIn(fixtureScope, SharingStarted.Eagerly, null)
            return Fixture(testScope, scope, states, results)
        }
    }

    private class Fixture(
        val testScope: TestScope,
        val scope: TestStateScope,
        val states: StateFlow<GoogleDriveSettingsState?>,
        val results: List<GoogleDriveSettingsResult>,
    ) {
        fun state(): GoogleDriveSettingsState {
            testScope.settle()
            return assertNotNull(states.value)
        }
    }

    /** Opens a fake page, and picks what the test completes [picked] with. */
    private class FakePicker : GoogleDrivePicker {
        val picked = CompletableDeferred<GoogleDriveLocation.File?>()

        /** Holds a pick after the page, as marking the file in Drive does. */
        var marked: Deferred<Unit>? = null

        var texts: GoogleDrivePickerTexts? = null

        override val isAvailable: Boolean = true

        override suspend fun pick(
            account: OAuthAccount,
            texts: GoogleDrivePickerTexts,
            onOutcome: () -> Unit,
            launch: suspend (url: String, cancel: () -> Unit) -> Unit,
        ): GoogleDriveLocation.File? {
            this.texts = texts
            val cancelled = CompletableDeferred<Unit>()
            launch(URL) { cancelled.complete(Unit) }
            val file = select {
                picked.onAwait { it }
                cancelled.onAwait { null }
            }
            onOutcome()
            marked?.await()
            return file
        }

        companion object {
            const val URL = "http://127.0.0.1:1/secret"
        }
    }

    private class FakeAuthService(
        private val account: OAuthAccount,
        /** Signs in in the browser, rather than with the platform. */
        private val browser: Boolean,
        private val exchange: Deferred<Unit>?,
    ) : GoogleDriveAuthService {
        private val platform = object : GoogleTokenSource.Platform {
            override suspend fun accessToken(email: String, rejectedToken: String?): GoogleOAuthTokens =
                error("Unused")
        }

        override val isAvailable: Boolean = true

        override fun newPrompt(
            loginHint: String?,
            selectAccount: Boolean,
        ): GoogleAuthorizationPrompt = if (browser) {
            GoogleBrowserPrompt(
                request = GoogleOAuthRequest(
                    state = "state",
                    verifier = "verifier",
                    challenge = "challenge",
                    loginHint = loginHint,
                    selectAccount = selectAccount,
                ),
                client = GoogleOAuthClientConfig(
                    clientId = "client",
                    clientSecret = null,
                    redirect = GoogleOAuthRedirect.Loopback,
                ),
            )
        } else {
            GooglePlatformPrompt(platform, loginHint, selectAccount)
        }

        override suspend fun signIn(authorization: GoogleAuthorization): OAuthAccount {
            exchange?.await()
            return account
        }

        override suspend fun accessToken(account: OAuthAccount, forceRefresh: Boolean): String = error("Unused")
    }

    private companion object {
        /** The fake scope translates a resource to its key. */
        const val DEFAULT_BACKUPS_FOLDER = "google_drive_settings_folder_default_backups"

        fun tokens() = GoogleOAuthTokens(
            accessToken = "token",
            expiresIn = null,
            refreshToken = null,
            scopes = setOf(GoogleDrive.SCOPE_FILE),
        )
    }
}

private class TestStateScope(
    override val appScope: CoroutineScope,
) : RememberStateFlowScope,
    CoroutineScope by appScope {
    val failures = mutableListOf<String>()
    val navigation = mutableListOf<NavigationIntent>()
    override val screenScope: CoroutineScope = appScope
    override val screenId: String = "google_drive_test"
    override val screenName: String = "google_drive_test"
    override val context: LeContext get() = error("Unused")
    override val appearance: StateFlow<ScreenAppearance> get() = error("Unused")
    override val isStartedFlow: Flow<Boolean> = MutableStateFlow(true)

    override fun screenExecutor() = LoadingTask(
        translator = this,
        scope = appScope,
        exceptionHandler = { exception ->
            val title = exception.message.orEmpty()
            failures += title
            ReadableExceptionMessage(title = title)
        },
    )

    override suspend fun translate(res: StringResource): String = res.key

    override suspend fun translate(
        res: StringResource,
        vararg args: Any,
    ): String = res.key

    override suspend fun translate(
        res: PluralStringResource,
        quantity: Int,
        vararg args: Any,
    ): String = res.key

    override fun navigate(intent: NavigationIntent) {
        navigation += intent
    }

    override fun copier(): CopyText = error("Unused")

    override fun message(message: ToastMessage): Unit = error("Unused")

    override fun message(exception: Throwable): Unit = error("Unused")

    override fun interceptExit(
        isEnabledFlow: Flow<Boolean>,
        callback: ((Boolean) -> Unit) -> Unit,
    ): Unit = error("Unused")

    override fun interceptBackPress(interceptorFlow: Flow<(() -> Unit)?>): () -> Unit = error("Unused")

    override fun interceptKeyEvent(interceptorFlow: Flow<((KeyPress) -> Boolean)?>): () -> Unit = error("Unused")

    override fun launchUi(block: suspend CoroutineScope.() -> Unit): () -> Unit = error("Unused")

    override fun action(block: suspend () -> Unit): Unit = error("Unused")

    override suspend fun loadDiskHandle(
        key: String,
        global: Boolean,
    ): DiskHandle = error("Unused")

    override fun <T> mutablePersistedFlow(
        key: String,
        storage: PersistedStorage,
        initialValue: () -> T,
    ): MutableStateFlow<T> = error("Unused")

    override fun <T, S> mutablePersistedFlow(
        key: String,
        storage: PersistedStorage,
        serialize: (Json, T) -> S,
        deserialize: (Json, S) -> T,
        initialValue: () -> T,
    ): MutableStateFlow<T> = error("Unused")

    override fun clearPersistedFlow(key: String): Unit = error("Unused")

    override fun persistedState(): LeBundle = error("Unused")
}

/**
 * Runs the work that is due within a second. Unlike `advanceUntilIdle()`,
 * it does not skip ahead to the timeout of a sign-in that waits.
 */
private fun TestScope.settle() {
    advanceTimeBy(1.seconds)
    runCurrent()
}
