package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CipherVersion
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.create.EditSource
import com.artemchep.keyguard.common.model.create.VaultVersion
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.datepicker.DatePickerResult
import com.artemchep.keyguard.feature.editor.DraftFieldScope
import com.artemchep.keyguard.feature.editor.EditorController
import com.artemchep.keyguard.feature.editor.acceptSaved
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.editor.reviewDialog
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.RouteResultReceiver
import com.artemchep.keyguard.presentation.editor.ConflictChoice
import com.artemchep.keyguard.presentation.editor.EditorChange
import com.artemchep.keyguard.presentation.editor.EditorTextPurpose
import com.artemchep.keyguard.presentation.editor.ValidationIssue
import com.artemchep.keyguard.test.MediumDateFormatter
import com.artemchep.keyguard.test.createSecret
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class VaultFieldEditingTest {
    @BeforeTest
    fun start() = Dispatchers.setMain(StandardTestDispatcher())

    @AfterTest
    fun stop() = Dispatchers.resetMain()

    private class Fixture(
        val scope: AddStateTestScope,
        val form: VaultForm,
        val section: AddStateTestSection,
        val editor: EditorController<VaultInput, VaultVersion>,
        val updates: MutableStateFlow<EditSource<DSecret, CipherVersion>>,
    ) {
        val status get() = editor.state.value
        fun sync(value: DSecret) {
            val version = updates.value.version
            updates.value = EditSource(value, version.copy(counter = version.counter + 1))
        }

        fun request() = form.capture().request(
            CreateRequest(now = kotlin.time.Instant.DISTANT_PAST),
            updates.value.version,
            form.storedIcon,
        )
    }

    private suspend fun TestScope.open(
        original: DSecret,
        autofill: AddRoute.Args.Autofill? = null,
        scope: AddStateTestScope = AddStateTestScope(backgroundScope),
    ): Fixture {
        val args = AddRoute.Args(initialValue = original, autofill = autofill)
        val form = VaultForm(scope, args)
        val updates = MutableStateFlow(EditSource(original, CipherVersion(original.accountId, original.id, 1L)))
        val editor = form.editor(object : GetCiphers {
            override fun invoke() = flowOf(listOf(original))
            override fun observeForEdit(
                accountId: String,
                id: String,
            ) = updates
        })
        val page = form.fields(backgroundScope)
        val items = page.structuredRows(form, args)
        val controls = items.filterIsInstance<EditorItem.HasState<*>>()
        val expected = vaultFields(original.type).map { it.controlId }.toSet()
        assertEquals(expected, controls.map { (it as EditorItem).id }.toSet())
        controls.forEach { item ->
            backgroundScope.launch { item.state.collect() }
        }
        form.loaded(page)
        runCurrent()
        val prefix = vaultFields(original.type).first().id.substringBefore('.')
        return Fixture(scope, form, AddStateTestSection(scope, prefix, items, form), editor, updates)
    }

    private suspend fun DraftFieldScope.structuredRows(
        form: VaultForm,
        args: AddRoute.Args,
    ) = when (args.editorType) {
        DSecret.Type.Card -> produceCardSection(form, args)
        DSecret.Type.Identity -> produceIdentitySection(form, args)
        DSecret.Type.BankAccount -> produceBankAccountSection(form, args)
        DSecret.Type.DriversLicense -> produceDriversLicenseSection(form, args, MediumDateFormatter)
        DSecret.Type.Passport -> producePassportSection(form, args, MediumDateFormatter)
        else -> error("Unexpected type ${args.editorType}")
    }

    @Test
    fun everyStructuredFieldShowsItsCurrentValueBeforeCollection() = runTest {
        for (type in DSecret.Type.entries) {
            val fields = vaultFields(type)
            if (fields.isEmpty()) continue
            val args = AddRoute.Args(initialValue = createSecret("item", type = type))
            val form = VaultForm(AddStateTestScope(backgroundScope), args)
            // Give every field a distinct value while keeping revision zero.
            for (field in fields) form.controls[field.input].onChange(field.id)
            val rows = form.fields(backgroundScope).structuredRows(form, args)
            for ((id, group) in fields.groupBy { it.controlId }) {
                val values = when (val row = rows.single { it.id == id }) {
                    is EditorItem.Text -> listOf(row.state.value.value.text)
                    is EditorItem.Date -> listOf(row.state.value.value.text)
                    is EditorItem.DateMonthYear -> listOf(row.state.value.month.text, row.state.value.year.text)
                    is EditorItem.Enum -> listOf(row.state.value.data)
                    else -> error("Unexpected row $id")
                }
                assertEquals(group.map { it.id }, values, id)
            }
        }
    }

    @Test
    fun iconChangeRebasesIndependentlyAndOnlyWritesAnExplicitSelection() = runTest {
        val original = createSecret("card", type = DSecret.Type.Card, card = DSecret.Card())
        val f = open(original)
        f.form.title.onChange("My title")
        val incoming = original.copy(customIcon = KeePassIcon.World, iconImage = EntryImage("preview"))
        f.sync(incoming)
        runCurrent()
        assertNull(f.status.review)
        assertEquals(incoming.editorIcon(), f.form.icon.value)
        assertNull(f.request().customIcon)
        assertNull(f.request().iconImage)

        f.form.icon.value = EditorIcon(KeePassIcon.Key)
        runCurrent()
        assertTrue(EditorChange("entryIconChoice") in f.status.changes)
        assertEquals(KeePassIcon.Key, f.request().customIcon)
        assertNull(f.request().iconImage)

        val updated = incoming.copy(iconImage = EntryImage("new"))
        f.sync(updated)
        runCurrent()
        val review = assertNotNull(f.status.review)
        assertEquals("entryIconChoice", review.incoming.single().id)
        assertFalse(f.status.canSubmit)
        f.editor.acceptSaved()
        runCurrent()
        assertEquals(updated.editorIcon(), f.form.icon.value)
        assertEquals("My title", f.request().title)
        assertNull(f.request().customIcon)
        assertNull(f.request().iconImage)
    }

    @Test
    fun localImageSurvivesDraftRecoveryAndBlocksSaveWhileBeingRead() = runTest {
        val f = open(createSecret("card", type = DSecret.Type.Card, card = DSecret.Card()))
        val before = f.form.capture()
        f.form.iconBusy.value = true
        runCurrent()
        assertFalse(f.status.canSubmit)
        val choice = EditorIcon(KeePassIcon.World, EntryImage("image"))
        f.form.icon.value = choice
        f.form.iconBusy.value = false
        runCurrent()
        assertTrue(f.status.dirty && f.status.canSave)
        val draft = VaultScalars.icon.save(f.form.capture())
        assertEquals(choice, VaultScalars.icon.restore(before, draft).icon)
        assertEquals(choice.image, f.request().iconImage)
        f.form.icon.value = before.icon
        runCurrent()
        assertFalse(f.status.dirty)
    }

    @Test
    fun blankTitleBlocksSaveWhileAnInvalidCardNumberIsOnlyAWarning() = runTest {
        val f = open(createSecret("card", type = DSecret.Type.Card, card = DSecret.Card()))
        f.scope.textFieldHandle("title").onChange("  ")
        assertNotNull(f.section.textField("number").onChange)("4111111111111112")
        runCurrent()
        val result = f.status.validation
        assertEquals("title", result.errors.single().fieldId)
        val warning = result.issues.single { it.severity == ValidationIssue.Severity.Warning }
        assertEquals("card.number", warning.fieldId)
        assertEquals(warning.message, f.section.textField("number").vl?.text)
        assertTrue(f.status.canSubmit)
        assertFalse(f.status.canSave)
        f.scope.textFieldHandle("title").onChange("Card")
        runCurrent()
        assertTrue(f.status.canSave)
        assertEquals(listOf(warning), f.status.validation.issues)
    }

    @Test
    fun cardNumberSurvivesExpiryRefreshAndSaveReadsTheLastKeystroke() = runTest {
        val card = DSecret.Card(number = "4111", expMonth = "01", expYear = "2027")
        val original = createSecret("card", type = DSecret.Type.Card, card = card)
        val f = open(original)
        val numberItem = f.section.items.filterIsInstance<EditorItem.Text>().first { it.id == "card.number" }
        assertEquals(EditorTextPurpose.CardNumber, numberItem.state.value.purpose)
        val number = f.section.textField("number")
        val oldModel = f.section.save()
        assertNotNull(number.onChange)("42")
        f.sync(original.copy(card = card.copy(expMonth = "03", expYear = "2031")))
        runCurrent()
        assertNull(f.status.review)
        assertEquals(listOf(EditorChange("card.number")), f.status.changes)
        assertEquals(number.textRevision, f.section.textField("number").textRevision)
        assertEquals("03", f.section.save().card.expMonth)
        assertNotNull(number.onChange)("420")
        var saved: CreateRequest? = null
        f.editor.submit(
            lease = { {} },
            write = { input, version ->
                saved = input.request(oldModel, version)
                listOf(original.id)
            },
            onSaved = {},
        )
        runCurrent()
        val result = assertNotNull(saved)
        assertEquals("420", result.card.number)
        assertEquals("03", result.card.expMonth)
        assertEquals("2031", result.card.expYear)
        assertEquals(2L, result.expectedVersion?.counter)
    }

    @Test
    fun chooseEachIdentityConflictAndPreserveUnrelatedEdits() = runTest {
        val identity = DSecret.Identity(firstName = "A", lastName = "B", city = "C")
        val original = createSecret("identity", type = DSecret.Type.Identity, identity = identity)
        val f = open(original)
        val old = f.section.textField("firstName")
        assertNotNull(old.onChange)("mine")
        assertNotNull(f.section.textField("lastName").onChange)("local")
        assertNotNull(f.section.textField("city").onChange)("draft")
        f.sync(original.copy(identity = identity.copy(firstName = "theirs", lastName = "remote", phone = "01")))
        runCurrent()
        val first = assertNotNull(f.status.review)
        first.open()
        val dialog = f.editor.reviewDialog()
        assertEquals(listOf("identity_first_name", "identity_last_name"), dialog.items.map { it.label })
        assertEquals(listOf("mine", "local"), dialog.items.map { it.mine })
        assertEquals(listOf("theirs", "remote"), dialog.items.map { it.saved })
        assertEquals(listOf("identity.firstName", "identity.lastName"), first.incoming.map { it.id })
        dialog.choose("identity.firstName", ConflictChoice.UseLatest)
        assertFalse(f.status.canSave)
        assertNull(f.editor.reviewDialog().apply)
        assertEquals("mine", f.form.capture().fields.entries.first { it.key.id == "identity.firstName" }.value)
        dialog.choose("identity.lastName", ConflictChoice.KeepMine)
        assertNotNull(f.editor.reviewDialog().apply)()
        assertNotNull(old.onChange)("late")
        assertTrue(f.status.canSave)
        val request = f.request().identity
        assertEquals("theirs", request.firstName)
        assertEquals("local", request.lastName)
        assertEquals("draft", request.city)
        assertEquals("01", request.phone)
        assertEquals(listOf("identity.lastName", "identity.city"), f.status.changes.map { it.id })
    }

    @Test
    fun restoredIdentityAndAutofillAreComparedToStorageAndConverge() = runTest {
        val original = createSecret("identity", type = DSecret.Type.Identity)
        val scope = AddStateTestScope(backgroundScope)
        scope.textFieldHandle("identity.company").onChange("restored")
        val f = open(original, AddRoute.Args.Autofill(email = "a@example.com", username = "name"), scope)
        assertEquals(
            setOf("identity.company", "identity.email", "identity.username"),
            f.status.changes.map { it.id }.toSet(),
        )
        val identity = DSecret.Identity(email = "a@example.com", username = "name", company = "restored")
        f.sync(original.copy(identity = identity))
        runCurrent()
        assertFalse(f.status.dirty)
        assertNull(f.status.review)
    }

    @Test
    fun replacingAnUnrelatedSectionKeepsTheCardDraft() = runTest {
        val original = createSecret("card", type = DSecret.Type.Card)
        val f = open(original)
        assertNotNull(f.section.textField("code").onChange)("002")
        f.sync(original.copy(tags = listOf("remote")))
        runCurrent()
        assertNull(f.status.review)
        assertFalse(f.status.canSave)
        val page = f.form.fields(backgroundScope)
        val refreshed = f.form.pages.value.args
        assertEquals(listOf("remote"), refreshed.initialValue?.tags)
        page.produceCardSection(f.form, refreshed)
        f.form.loaded(page)
        runCurrent()
        assertTrue(f.status.canSave)
        assertEquals("002", f.request().card.code)
        assertEquals(listOf(EditorChange("card.code")), f.status.changes)
    }

    @Test
    fun accountTypeCanRefreshWhileTheRoutingNumberIsBeingEdited() = runTest {
        val bank = DSecret.BankAccount(accountType = "checking")
        val original = createSecret("bank", type = DSecret.Type.BankAccount).copy(bankAccount = bank)
        val f = open(original)
        assertNotNull(f.section.textField("routingNumber").onChange)("00019")
        f.sync(original.copy(bankAccount = bank.copy(accountType = "Business")))
        runCurrent()
        val type = f.section.items.filterIsInstance<EditorItem.Enum>().single()
        assertEquals("Business", type.state.value.value)
        assertNull(f.status.review)
        assertEquals("00019", f.request().bankAccount.routingNumber)
        assertEquals("Business", f.request().bankAccount.accountType)
        val options = type.state.value.dropdown
        assertNotNull(options.single { it.id == "bankAccount.accountType.savings" }.onClick)()
        runCurrent()
        val custom = type.state.value.dropdown
            .single { it.id == "bankAccount.accountType.Business" }
        assertNotNull(custom.onClick)()
        assertEquals("Business", f.request().bankAccount.accountType)
    }

    @Test
    fun staleDateActionsCannotUndoAnIncomingPassportDate() = runTest {
        val passport = DSecret.Passport(issueDate = "2020-01-01")
        val original = createSecret("passport", type = DSecret.Type.Passport).copy(passport = passport)
        val f = open(original)
        val date = f.section.items.filterIsInstance<EditorItem.Date>().first { it.id == "passport.issueDate" }
        val old = date.state.value
        val picker = f.scope.pickDate(old)
        assertNotNull(f.section.textField("surname").onChange)("local")
        f.sync(original.copy(passport = passport.copy(issueDate = "2023-01-02")))
        runCurrent()
        picker.confirm(LocalDate(2024, 1, 1))
        assertNotNull(old.onClear)()
        assertEquals("2023-01-02", f.request().passport.issueDate)
        assertEquals("local", f.request().passport.surname)
        assertNotNull(date.state.value.onClear)()
        assertNull(f.request().passport.issueDate)
    }

    @Test
    fun expiryConflictsShareOneRowAndKeepSeparateChoices() = runTest {
        val card = DSecret.Card(expMonth = "03", expYear = "2029")
        val original = createSecret("card", type = DSecret.Type.Card, card = card)
        val f = open(original)
        val expiry = f.section.items.filterIsInstance<EditorItem.DateMonthYear>().single()
        assertNotNull(expiry.state.value.month.onChange)("04")
        assertNotNull(expiry.state.value.year.onChange)("2030")
        f.sync(original.copy(card = card.copy(expMonth = "05", expYear = "2031")))
        runCurrent()
        val review = assertNotNull(f.status.review)
        assertEquals(setOf("card.exp.month", "card.exp.year"), review.fieldIds)
        assertEquals(setOf(expiry.id), review.rowIds)
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun expiryPickerCannotReplaceAnIncomingYear() = runTest {
        val card = DSecret.Card(expMonth = "03", expYear = "2029")
        val original = createSecret("card", type = DSecret.Type.Card, card = card)
        val f = open(original)
        val expiry = f.section.items.filterIsInstance<EditorItem.DateMonthYear>().single()
        expiry.state.value.onClick()
        val intent = f.scope.intents.single() as NavigationIntent.NavigateToRoute
        val picker = intent.route as RouteResultReceiver<DatePickerResult>
        f.sync(original.copy(card = card.copy(expYear = "2030")))
        runCurrent()
        picker.resultTransmitter(DatePickerResult.Confirm(Month.APRIL, 2028))
        assertEquals("2030", f.request().card.expYear)
        assertEquals("03", f.request().card.expMonth)
        assertFalse(f.status.dirty)
    }

    @Test
    fun licenseKeepsItsDraftWhileAnotherFieldChangesAndUndoIsClean() = runTest {
        val license = DSecret.DriversLicense(licenseNumber = "001")
        val original = createSecret("license", type = DSecret.Type.DriversLicense).copy(driversLicense = license)
        val f = open(original)
        val change = assertNotNull(f.section.textField("licenseNumber").onChange)
        change("002")
        f.sync(original.copy(driversLicense = license.copy(issuingState = "CA")))
        runCurrent()
        assertTrue(f.status.canSave)
        assertEquals("002", f.request().driversLicense.licenseNumber)
        assertEquals("CA", f.request().driversLicense.issuingState)
        change("001")
        runCurrent()
        assertFalse(f.status.dirty)
    }
}
