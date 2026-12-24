package com.artemchep.keyguard.feature.home.vault.add

import arrow.optics.Lens
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.feature.editor.DraftCodec
import com.artemchep.keyguard.feature.editor.FieldRule
import com.artemchep.keyguard.feature.editor.FieldSpec
import org.jetbrains.compose.resources.StringResource

/** One definition for the persisted control, stored value, review label and write. */
internal class VaultFieldSpec(
    val id: String,
    val label: StringResource,
    private val lens: Lens<CreateRequest, String?>,
    val kind: Kind = Kind.Text,
    val controlId: String = id,
    private val prefill: ((AddRoute.Args.Autofill, String?) -> String?)? = null,
    rules: List<FieldRule<String>> = emptyList(),
    val read: (DSecret) -> String?,
) {
    enum class Kind { Text, Code, Digits, Email, Phone, CardNumber, Date, AccountType }

    val input = FieldSpec<VaultInput, String>(
        id,
        label,
        { it.fields.getValue(this) },
        DraftCodec.text,
        rules,
        controlId,
    ) { value -> copy(fields = fields + (this@VaultFieldSpec to value)) }

    fun initial(args: AddRoute.Args): String {
        val stored = args.initialValue?.let(read)
        return (args.autofill?.let { prefill?.invoke(it, stored) } ?: stored).orEmpty()
    }

    fun write(
        request: CreateRequest,
        text: String,
    ): CreateRequest {
        val value = when (kind) {
            Kind.Date, Kind.AccountType -> text.takeIf { it.isNotBlank() }
            else -> text
        }
        return lens.set(request, value)
    }
}

/** An edit is tied to the original type. A copy or merge can choose a new one. */
internal val AddRoute.Args.editorType: DSecret.Type
    get() = initialValue?.type?.takeIf { ownershipRo } ?: type ?: initialValue?.type ?: DSecret.Type.None

internal fun vaultFields(type: DSecret.Type?): List<VaultFieldSpec> = when (type) {
    DSecret.Type.Card -> cardFields
    DSecret.Type.Identity -> identityFields
    DSecret.Type.BankAccount -> bankAccountFields
    DSecret.Type.DriversLicense -> driversLicenseFields
    DSecret.Type.Passport -> passportFields
    else -> emptyList()
}
