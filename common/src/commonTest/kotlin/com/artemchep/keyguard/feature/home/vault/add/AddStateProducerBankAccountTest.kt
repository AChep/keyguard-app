package com.artemchep.keyguard.feature.home.vault.add

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.input.key.KeyEvent
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.add.AddStateItem
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.loading.LoadingTask
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.DiskHandle
import com.artemchep.keyguard.feature.navigation.state.PersistedStorage
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.platform.LeBundle
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.provider.bitwarden.usecase.CipherMergeImpl
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringResource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.fail
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class AddStateProducerBankAccountTest {
    @Test
    fun `editing a bank account shows its values in order and saves every value`() = runTest {
        val holder = produce(
            AddRoute.Args(
                initialValue = bankAccountSecret("bank-a", bankAccountA),
            ),
        )

        assertEquals(
            expected = listOf(
                "bank_account_bank_name" to "Bank of Tests",
                "bank_account_name_on_account" to "Jane Doe",
                "bank_account_type" to "bank_account_type_checking",
                "bank_account_number" to "000123456",
                "bank_account_routing_number" to "011000015",
                "bank_account_branch_number" to "0042",
                "bank_account_pin" to "0007",
                "bank_account_swift_code" to "FIXTGB2LXXX",
                "bank_account_iban" to "DE89370400440532013000",
                "bank_account_phone" to "+1 555 0100",
            ),
            actual = holder.items.map { it.labelAndValue() },
        )
        // A known account type does not add its own option.
        assertEquals(8, holder.accountTypeOptions().size)
        assertEquals(bankAccountA.toRequest(), holder.save().bankAccount)

        assertNotNull(holder.textField("routingNumber").onChange).invoke("026009593")
        runCurrent()

        assertEquals(
            expected = bankAccountA.toRequest().copy(routingNumber = "026009593"),
            actual = holder.save().bankAccount,
        )
    }

    @Test
    fun `a custom account type stays an option and is kept on save`() = runTest {
        val holder = produce(
            AddRoute.Args(
                initialValue = bankAccountSecret(
                    id = "bank-a",
                    bankAccount = bankAccountA.copy(accountType = "Business checking"),
                ),
            ),
        )
        val accountType = holder.accountType.state.flow

        assertEquals("Business checking", accountType.value.value)
        assertEquals(
            expected = listOf(
                "none",
                "bank_account_type_checking",
                "bank_account_type_savings",
                "bank_account_type_certificate_of_deposit",
                "bank_account_type_line_of_credit",
                "bank_account_type_investment_brokerage",
                "bank_account_type_money_market",
                "bank_account_type_other",
                "Business checking",
            ),
            actual = holder.accountTypeOptions().map { it.title.text() },
        )
        assertEquals(
            expected = listOf("Business checking"),
            actual = holder.accountTypeOptions()
                .filter { it.selected }
                .map { it.title.text() },
        )
        assertEquals("Business checking", holder.save().bankAccount.accountType)

        holder.selectAccountType("none")
        runCurrent()

        assertEquals("", accountType.value.value)
        assertNull(holder.save().bankAccount.accountType)
        // The custom type can still be picked again.
        assertEquals("Business checking", holder.accountTypeOptions().last().title.text())

        holder.selectAccountType("bank_account_type_savings")
        runCurrent()

        assertEquals("bank_account_type_savings", accountType.value.value)
        assertEquals("savings", holder.save().bankAccount.accountType)
    }

    @Test
    fun `merging bank accounts starts from the first one and offers the other values`() = runTest {
        val first = bankAccountSecret("bank-a", bankAccountA)
        val second = bankAccountSecret("bank-b", bankAccountB)
        val merged = CipherMergeImpl()(listOf(first, second))
        assertEquals(DSecret.Type.BankAccount, merged.type)
        assertEquals(bankAccountA, merged.bankAccount)

        val holder = produce(
            AddRoute.Args(
                initialValue = merged,
                merge = AddRoute.Args.Merge(
                    ciphers = listOf(first, second),
                ),
            ),
        )

        assertEquals(bankAccountA.toRequest(), holder.save().bankAccount)
        assertEquals("bank_account_type_checking", holder.accountType.state.flow.value.value)
        // Each field that differs is followed by the values to pick from;
        // the bank name is the same, so it offers none.
        assertEquals(
            expected = listOf(
                "bankAccount.bankName",
                "bankAccount.nameOnAccount",
                "bankAccount.nameOnAccount.suggestions",
                "bankAccount.accountType",
                "bankAccount.accountNumber",
                "bankAccount.accountNumber.suggestions",
                "bankAccount.routingNumber",
                "bankAccount.routingNumber.suggestions",
                "bankAccount.branchNumber",
                "bankAccount.branchNumber.suggestions",
                "bankAccount.pin",
                "bankAccount.pin.suggestions",
                "bankAccount.swiftCode",
                "bankAccount.swiftCode.suggestions",
                "bankAccount.iban",
                "bankAccount.iban.suggestions",
                "bankAccount.bankContactPhone",
                "bankAccount.bankContactPhone.suggestions",
            ),
            actual = holder.items.map { it.id },
        )
        val accountNumberSuggestions = holder.suggestions("accountNumber")
        assertEquals(
            expected = listOf(
                "000123456" to true,
                "000999888" to false,
            ),
            actual = accountNumberSuggestions.map { it.value to it.selected },
        )

        assertNotNull(accountNumberSuggestions[1].onClick).invoke()
        runCurrent()

        assertEquals(
            expected = bankAccountA.toRequest().copy(accountNumber = "000999888"),
            actual = holder.save().bankAccount,
        )
    }
}

private val bankAccountA = DSecret.BankAccount(
    bankName = "Bank of Tests",
    nameOnAccount = "Jane Doe",
    accountType = "checking",
    accountNumber = "000123456",
    routingNumber = "011000015",
    branchNumber = "0042",
    pin = "0007",
    swiftCode = "FIXTGB2LXXX",
    iban = "DE89370400440532013000",
    bankContactPhone = "+1 555 0100",
)

private val bankAccountB = DSecret.BankAccount(
    bankName = "Bank of Tests",
    nameOnAccount = "Fixture Holder",
    accountType = "savings",
    accountNumber = "000999888",
    routingNumber = "110000000",
    branchNumber = "0043",
    pin = "1234",
    swiftCode = "OTHRGB2L",
    iban = "GB29NWBK60161331926819",
    bankContactPhone = "+44 20 7946 0000",
)

private fun bankAccountSecret(
    id: String,
    bankAccount: DSecret.BankAccount,
) = createSecret(
    id = id,
    type = DSecret.Type.BankAccount,
).copy(
    bankAccount = bankAccount,
)

private fun DSecret.BankAccount.toRequest() = CreateRequest.BankAccount(
    bankName = bankName,
    nameOnAccount = nameOnAccount,
    accountType = accountType,
    accountNumber = accountNumber,
    routingNumber = routingNumber,
    branchNumber = branchNumber,
    pin = pin,
    swiftCode = swiftCode,
    iban = iban,
    bankContactPhone = bankContactPhone,
)

/**
 * Produces the bank account section and subscribes to its items, as the
 * screen does.
 */
private suspend fun TestScope.produce(
    args: AddRoute.Args,
): TmpBankAccount {
    val holder = BankAccountTestScope(backgroundScope)
        .produceBankAccountState(args)
    holder.items
        .filterIsInstance<AddStateItem.HasState<*, *>>()
        .forEach { item ->
            backgroundScope.launch {
                item.state.flow.collect {}
            }
        }
    runCurrent()
    return holder
}

/** Applies the items to a request, as saving the screen does. */
@Suppress("UNCHECKED_CAST")
private fun TmpBankAccount.save(): CreateRequest = items
    .filterIsInstance<AddStateItem.HasState<*, *>>()
    .fold(CreateRequest(now = Instant.fromEpochMilliseconds(0))) { request, item ->
        val state = (item as AddStateItem.HasState<Any?, CreateRequest>).state
        state.populator(request, state.flow.value)
    }

private fun AddStateItem.labelAndValue(): Pair<String?, String> = when (this) {
    is AddStateItem.Text<*> -> state.flow.value.let { it.label to it.value.text }
    is AddStateItem.Enum<*> -> label to state.flow.value.value
    else -> fail("Unexpected item $id")
}

private fun TmpBankAccount.textField(key: String): TextFieldModel = items
    .filterIsInstance<AddStateItem.Text<*>>()
    .first { it.id == "bankAccount.$key" }
    .state.flow.value.value

private fun TmpBankAccount.suggestions(key: String) = items
    .filterIsInstance<AddStateItem.Suggestion<*>>()
    .first { it.id == "bankAccount.$key.suggestions" }
    .state.flow.value.items

private fun TmpBankAccount.accountTypeOptions() = accountType.state.flow.value.dropdown
    .filterIsInstance<FlatItemAction>()

private fun TmpBankAccount.selectAccountType(title: String) {
    val option = accountTypeOptions().first { it.title.text() == title }
    assertNotNull(option.onClick).invoke()
}

private fun TextHolder.text() = when (this) {
    is TextHolder.Res -> data.key
    is TextHolder.Value -> data
}

/** The screen of the producer: translations are the resource keys. */
private class BankAccountTestScope(
    override val appScope: CoroutineScope,
) : RememberStateFlowScope,
    CoroutineScope by appScope {
    private val persisted = mutableMapOf<String, MutableStateFlow<*>>()

    override val screenScope: CoroutineScope = appScope
    override val screenId: String = "bank_account_test"
    override val screenName: String = "bank_account_test"
    override val context: LeContext get() = error("Unused")
    override val colorScheme: ColorScheme get() = error("Unused")
    override val isStartedFlow: Flow<Boolean> = MutableStateFlow(true)

    override fun screenExecutor(): LoadingTask = error("Unused")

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

    override fun navigate(intent: NavigationIntent): Unit = error("Unused")

    override fun copier(): CopyText = error("Unused")

    override fun message(message: ToastMessage): Unit = error("Unused")

    override fun message(exception: Throwable): Unit = error("Unused")

    override fun interceptExit(
        isEnabledFlow: Flow<Boolean>,
        callback: ((Boolean) -> Unit) -> Unit,
    ): Unit = error("Unused")

    override fun interceptBackPress(interceptorFlow: Flow<(() -> Unit)?>): () -> Unit = error("Unused")

    override fun interceptKeyEvent(interceptorFlow: Flow<((KeyEvent) -> Boolean)?>): () -> Unit = error("Unused")

    override fun launchUi(block: suspend CoroutineScope.() -> Unit): () -> Unit = error("Unused")

    override fun action(block: suspend () -> Unit): Unit = error("Unused")

    override suspend fun loadDiskHandle(
        key: String,
        global: Boolean,
    ): DiskHandle = error("Unused")

    @Suppress("UNCHECKED_CAST")
    override fun <T> mutablePersistedFlow(
        key: String,
        storage: PersistedStorage,
        initialValue: () -> T,
    ): MutableStateFlow<T> = persisted.getOrPut(key) {
        MutableStateFlow(initialValue())
    } as MutableStateFlow<T>

    override fun <T, S> mutablePersistedFlow(
        key: String,
        storage: PersistedStorage,
        serialize: (Json, T) -> S,
        deserialize: (Json, S) -> T,
        initialValue: () -> T,
    ): MutableStateFlow<T> = mutablePersistedFlow(key, storage, initialValue)

    override fun clearPersistedFlow(key: String): Unit = error("Unused")

    override fun persistedState(): LeBundle = error("Unused")
}
