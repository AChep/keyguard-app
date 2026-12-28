package com.artemchep.keyguard.feature.confirmation.organization

import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DFolder
import com.artemchep.keyguard.common.model.DOrganization
import com.artemchep.keyguard.common.model.generateAccentColors
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.usecase.CommitImportPlan
import com.artemchep.keyguard.common.usecase.CommitImportPlanRequest
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetFolders
import com.artemchep.keyguard.common.usecase.GetOrganizations
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.feature.auth.nativeaccount.collections.FAMILY
import com.artemchep.keyguard.feature.auth.nativeaccount.collections.TRAVEL
import com.artemchep.keyguard.feature.auth.nativeaccount.collections.WORK
import com.artemchep.keyguard.feature.auth.nativeaccount.collections.idOf
import com.artemchep.keyguard.feature.auth.nativeaccount.collections.nativePerson
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.apple.InMemoryScreenStateStore
import com.artemchep.keyguard.feature.home.vault.apple.JvmTestTranslator
import com.artemchep.keyguard.feature.home.vault.apple.RecordingClipboardService
import com.artemchep.keyguard.feature.home.vault.apple.RecordingNavigationController
import com.artemchep.keyguard.feature.home.vault.apple.RecordingShowMessage
import com.artemchep.keyguard.feature.home.vault.apple.newVaultListTestScope
import com.artemchep.keyguard.feature.imports.chooseImportDestination
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.RouteResultReceiver
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
import com.artemchep.keyguard.provider.nativeaccount.people.NativePeopleNow
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.provider.nativeaccount.people.NativeThisDevice
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.generic_list_separator
import com.artemchep.keyguard.res.native_account_too_old
import com.artemchep.keyguard.res.native_collection_only_you
import com.artemchep.keyguard.res.native_collection_save_choose
import com.artemchep.keyguard.res.native_collection_save_none
import com.artemchep.keyguard.res.native_collection_save_syncing
import com.artemchep.keyguard.res.native_collection_save_view_only
import com.artemchep.keyguard.res.native_collections_none_shared
import com.artemchep.keyguard.res.native_people_count_plural
import com.artemchep.keyguard.res.native_people_you
import com.artemchep.keyguard.test.createAccount
import com.artemchep.keyguard.test.createProfile
import com.artemchep.keyguard.ui.SimpleNote
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.resources.StringResource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

/**
 * "Save to" with a native account: a new item, or a copy, into a
 * shareable account asks for exactly one collection this person may write; a private account
 * keeps its one collection without a choice; an item edited where it is keeps its collection.
 */
@Suppress("TooManyFunctions") // The cases, and the dialog's helpers.
class OrganizationConfirmationNativeTest {
    @Test
    fun `only copies within the same native account keep every attachment`() {
        val warning = AccountChangeWarning(
            sourceAccountIds = setOf("a"),
            note = SimpleNote("Files", SimpleNote.Type.INFO),
            preservedWithin = AccountType.NATIVE,
        )
        assertEquals(false, warning.appliesTo("a", AccountType.NATIVE))
        assertEquals(true, warning.appliesTo("b", AccountType.NATIVE))
        assertEquals(true, warning.appliesTo("a", AccountType.BITWARDEN))
        assertEquals(true, warning.appliesTo("a", AccountType.KEEPASS))
        assertEquals(true, warning.copy(sourceAccountIds = setOf("a", "b")).appliesTo("a", AccountType.NATIVE))
    }

    private val account = "native"

    private val organization = "org"

    private fun collection(
        id: String,
        readOnly: Boolean = false,
        organizationId: String? = organization,
    ) = DCollection(
        id = id,
        externalId = null,
        organizationId = organizationId,
        accountId = account,
        revisionDate = Instant.fromEpochSeconds(0),
        name = id,
        readOnly = readOnly,
        hidePasswords = false,
    )

    private val shareable = listOf(
        DOrganization(
            id = organization,
            accountId = account,
            revisionDate = Instant.fromEpochSeconds(0),
            keyBase64 = "",
            name = "Shared",
            accentColor = generateAccentColors(account),
            selfHost = false,
        ),
    )

    private fun CoroutineScope.pickerScope(navigation: RecordingNavigationController) = newVaultListTestScope(
        screenName = "native-save-to",
        screenScope = this,
        appScope = this,
        screenStateStore = InMemoryScreenStateStore(),
        navigationController = navigation,
        showMessage = RecordingShowMessage(),
        clipboardService = RecordingClipboardService(),
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun importWaitsForACollectionAndKeepsTheReviewOnCancel() = runTest {
        val navigation = RecordingNavigationController(backgroundScope)
        val screen = backgroundScope.pickerScope(navigation)
        val collections = listOf(collection("a"), collection("b"))
        val writer = object : CommitImportPlan {
            override fun invoke(request: CommitImportPlanRequest): Nothing = error("Unexpected commit")

            override suspend fun destinations(accountIds: Set<String>) = mapOf(account to collections)
        }
        val selections = mutableListOf<String?>()
        fun open(): RouteResultReceiver<OrganizationConfirmationResult> {
            screen.chooseImportDestination(writer, AccountId(account), createsItems = true) { selections += it }
            runCurrent()
            val intent = navigation.intents.last() as NavigationIntent.NavigateToRoute
            @Suppress("UNCHECKED_CAST")
            return intent.route as RouteResultReceiver<OrganizationConfirmationResult>
        }
        open().resultTransmitter(OrganizationConfirmationResult.Deny)
        assertEquals(emptyList(), selections)
        val picker = open()
        val args = (picker.innerRoute as OrganizationConfirmationRoute).args
        val flow = backgroundScope.dialog(
            organizations = shareable,
            collections = collections,
            flags = args.flags,
            organizationId = args.organizationId,
            transmitter = picker.resultTransmitter,
        )
        val ready = flow.first { it.content.getOrNull()?.collections != null }
        assertNull(ready.onConfirm)
        val items = assertNotNull(ready.content.getOrNull()?.collections).items
        items.single { it.key.endsWith("|b") }.onClick!!()
        assertNotNull(flow.first { it.onConfirm != null }.onConfirm).invoke()
        assertEquals(listOf<String?>("b"), selections)
    }

    /** The dialog's states for a destination in [account], with [organizations] and [collections]. */
    private suspend fun CoroutineScope.dialog(
        organizations: List<DOrganization>,
        collections: List<DCollection>,
        flags: Int = 0,
        organizationId: String? = null,
        collectionIds: Set<String> = emptySet(),
        transmitter: RouteResultTransmitter<OrganizationConfirmationResult>? = null,
        people: Flow<NativePeopleNow> = flowOf(NativePeopleNow(emptyList(), null)),
    ) = pickerScope(RecordingNavigationController(this)).organizationConfirmationStateProducer(
        args = OrganizationConfirmationRoute.Args(
            decor = OrganizationConfirmationRoute.Args.Decor("Save to"),
            flags = flags,
            accountId = account,
            organizationId = organizationId,
            collectionsIds = collectionIds,
        ),
        transmitter = transmitter ?: object : RouteResultTransmitter<OrganizationConfirmationResult> {
            override fun invoke(unit: OrganizationConfirmationResult) = Unit
        },
        getAccounts = object : GetAccounts {
            override fun invoke() = flowOf(listOf(createAccount(account, AccountType.NATIVE)))
        },
        getProfiles = object : GetProfiles {
            override fun invoke() = flowOf(listOf(createProfile(account)))
        },
        getOrganizations = object : GetOrganizations {
            override fun invoke() = flowOf(organizations)
        },
        getCollections = object : GetCollections {
            override fun invoke() = flowOf(collections)
        },
        getFolders = object : GetFolders {
            override fun invoke() = flowOf(emptyList<DFolder>())
        },
        nativePeople = { id ->
            assertEquals(account, id)
            people
        },
    )

    @Test
    fun `a shareable account with two writable collections asks for one`() = runTest {
        val flow = backgroundScope.dialog(shareable, listOf(collection("a"), collection("b"), collection("c", true)))
        val none = flow.first { it.content.getOrNull()?.collections != null }
        assertNull(none.onConfirm, "No collection is chosen.")
        val items = assertNotNull(none.content.getOrNull()?.collections).items
        items.single { it.key.endsWith("|a") }.onClick!!()
        assertNotNull(flow.first { it.onConfirm != null }.onConfirm)
        val first = flow.first { it.onConfirm != null }
        assertNotNull(first.content.getOrNull()?.collections).items.single { it.key.endsWith("|b") }.onClick!!()
        val second = flow.first { state ->
            state.content.getOrNull()?.collections?.items?.any { it.selected && it.key.endsWith("|b") } == true
        }
        assertNotNull(second.onConfirm)
        assertEquals(1, assertNotNull(second.content.getOrNull()?.collections).items.count { it.selected })
    }

    @Test
    fun `a shareable account with one writable collection chooses it`() = runTest {
        val results = mutableListOf<OrganizationConfirmationResult>()
        val flow = backgroundScope.dialog(
            organizations = shareable,
            collections = listOf(collection("a"), collection("view", readOnly = true)),
            transmitter = object : RouteResultTransmitter<OrganizationConfirmationResult> {
                override fun invoke(unit: OrganizationConfirmationResult) {
                    results += unit
                }
            },
        )
        val state = flow.first { it.onConfirm != null }
        // The account's own organization goes without saying.
        assertNull(assertNotNull(state.content.getOrNull()).organizations)
        assertNotNull(state.onConfirm).invoke()
        val result = results.single() as OrganizationConfirmationResult.Confirm
        assertEquals(organization, result.organizationId)
        assertEquals(setOf("a"), result.collectionsIds)
    }

    @Test
    fun `a shareable account with no collection, or with view only, is not a place to save to`() = runTest {
        listOf(
            emptyList(),
            listOf(collection("view", readOnly = true)),
        ).forEach { collections ->
            val flow = backgroundScope.dialog(shareable, collections)
            val state = flow.first { it.content.getOrNull()?.collections != null }
            assertNull(state.onConfirm, "$collections")
        }
    }

    @Test
    fun `a private account keeps its one collection without a choice`() = runTest {
        val flow = backgroundScope.dialog(emptyList(), listOf(collection("own", organizationId = null)))
        assertNotNull(flow.first { it.onConfirm != null }.onConfirm)
        // Also where the dialog offers it no collection at all.
        val bare = backgroundScope.dialog(emptyList(), emptyList())
        assertNotNull(bare.first { it.onConfirm != null }.onConfirm)
    }

    @Test
    fun `a private account's hidden collection is not shown`() = runTest {
        val own = collection("own", organizationId = null).copy(hidden = true)
        val flow = backgroundScope.dialog(emptyList(), listOf(own))
        val state = flow.first { it.onConfirm != null }
        assertEquals(emptyList(), assertNotNull(state.content.getOrNull()?.collections).items)
    }

    @Test
    fun `an item edited where it is keeps its collection, also one it may only view`() = runTest {
        val flags = OrganizationConfirmationRoute.Args.RO_ACCOUNT or
            OrganizationConfirmationRoute.Args.RO_ORGANIZATION or
            OrganizationConfirmationRoute.Args.RO_COLLECTION
        val flow = backgroundScope.dialog(
            organizations = shareable,
            collections = listOf(collection("view", readOnly = true)),
            flags = flags,
            organizationId = organization,
            collectionIds = setOf("view"),
        )
        assertNotNull(flow.first { it.onConfirm != null }.onConfirm)
    }

    // ---------------------------------------------------------------- who can read what is saved

    private val device = NativeThisDevice(idOf("dd"), stopped = false)

    private val owner = nativePerson("0a", "Alex", isHost = true, isOwn = true)

    private val jordan = nativePerson(
        id = "0b",
        name = "Jordan",
        grants = listOf(FAMILY to GrantLevel.Edit, TRAVEL to GrantLevel.View),
    )

    private fun peopleNow(
        vararg people: NativePerson,
        thisDevice: NativeThisDevice = device,
    ) = flowOf(NativePeopleNow(people.toList(), thisDevice))

    private suspend fun text(res: StringResource) = JvmTestTranslator.translate(res)

    private fun row(
        id: Id,
        name: String,
        readOnly: Boolean = false,
    ) = collection(id.toString(), readOnly).copy(name = name)

    private suspend fun Flow<OrganizationConfirmationState>.section(
        predicate: (OrganizationConfirmationState.Content.Section) -> Boolean,
    ) = mapNotNull { it.content.getOrNull()?.collections }.first(predicate)

    @Test
    fun `each collection says how many can read it, and the chosen one who they are`() = runTest {
        val flow = backgroundScope.dialog(
            organizations = shareable,
            collections = listOf(row(FAMILY, "Family"), row(WORK, "Work")),
            people = peopleNow(owner, jordan),
        )
        // Nothing is chosen.
        val none = flow.section { it.note != null }
        assertEquals(text(Res.string.native_collection_save_choose), none.note)
        assertEquals(
            listOf(
                JvmTestTranslator.translate(Res.plurals.native_people_count_plural, 2, 2),
                text(Res.string.native_collection_only_you),
            ),
            none.items.map { it.text },
        )
        none.items.first().onClick!!()
        val family = flow.section { section -> section.items.first().selected && section.note != none.note }
        val separator = text(Res.string.generic_list_separator)
        assertEquals("${text(Res.string.native_people_you)}${separator}Jordan", family.note)
        family.items.last().onClick!!()
        // "Only you" on the chip says it all.
        assertNull(flow.section { it.items.last().selected && it.note != family.note }.note)
    }

    @Test
    fun `a place without a collection to save to says why`() = runTest {
        suspend fun note(
            people: Flow<NativePeopleNow>,
            vararg collections: DCollection,
        ): String? {
            val flow = backgroundScope.dialog(shareable, collections.toList(), people = people)
            assertNull(flow.first { it.content.getOrNull()?.collections?.note != null }.onConfirm)
            return flow.section { it.note != null }.note
        }
        val guest = arrayOf(owner.copy(isOwn = false), jordan.copy(isOwn = true))
        assertEquals(
            text(Res.string.native_collection_save_none),
            note(peopleNow(owner)),
        )
        assertEquals(text(Res.string.native_collections_none_shared), note(peopleNow(*guest)))
        assertEquals(
            text(Res.string.native_collection_save_view_only),
            note(peopleNow(*guest), row(TRAVEL, "Travel", readOnly = true)),
        )
        assertEquals(
            text(Res.string.native_collection_save_syncing),
            note(peopleNow(*guest), row(FAMILY, "Family", readOnly = true)),
        )
        assertEquals(
            text(Res.string.native_account_too_old),
            note(
                peopleNow(owner, thisDevice = device.copy(belowMinimum = true)),
                row(FAMILY, "Family", readOnly = true),
            ),
        )
    }

    @Test
    fun `a kept copy is not a place to save to`() = runTest {
        val kept = collection("8f7e4a52-8f3c-4f8e-9d0b-111111111111", readOnly = true)
        val flow = backgroundScope.dialog(
            organizations = shareable,
            collections = listOf(kept),
            people = peopleNow(owner.copy(isOwn = false), nativePerson("0b", "Jordan", isOwn = true)),
        )
        val section = flow.section { it.note != null }
        assertEquals(emptyList(), section.items)
        assertEquals(text(Res.string.native_collections_none_shared), section.note)
    }

    @Test
    fun `an item that stays in its collection, and a private account, add nothing`() = runTest {
        val edited = backgroundScope.dialog(
            organizations = shareable,
            collections = listOf(row(FAMILY, "Family")),
            flags = OrganizationConfirmationRoute.Args.RO_COLLECTION,
            organizationId = organization,
            collectionIds = setOf(FAMILY.toString()),
            people = peopleNow(owner, jordan),
        )
        runCurrent()
        val section = edited.section { it.items.isNotEmpty() }
        assertNull(section.items.single().text)
        assertNull(section.note)
        val private = backgroundScope.dialog(
            organizations = emptyList(),
            collections = listOf(row(FAMILY, "Family").copy(organizationId = null)),
            people = peopleNow(owner),
        )
        val own = private.section { it.items.any { item -> item.selected } }
        runCurrent()
        assertNull(own.items.single().text)
        assertNull(own.note)
    }
}
