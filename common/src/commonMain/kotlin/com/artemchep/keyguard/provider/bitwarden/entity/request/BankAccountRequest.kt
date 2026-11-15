package com.artemchep.keyguard.provider.bitwarden.entity.request

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class BankAccountRequest(
    @SerialName("bankName")
    val bankName: String?,
    @SerialName("nameOnAccount")
    val nameOnAccount: String?,
    @SerialName("accountType")
    val accountType: String?,
    @SerialName("accountNumber")
    val accountNumber: String?,
    @SerialName("routingNumber")
    val routingNumber: String?,
    @SerialName("branchNumber")
    val branchNumber: String?,
    @SerialName("pin")
    val pin: String?,
    @SerialName("swiftCode")
    val swiftCode: String?,
    @SerialName("iban")
    val iban: String?,
    @SerialName("bankContactPhone")
    val bankContactPhone: String?,
) {
    companion object
}

fun BankAccountRequest.Companion.of(
    model: BitwardenCipher.BankAccount,
) = kotlin.run {
    BankAccountRequest(
        bankName = model.bankName,
        nameOnAccount = model.nameOnAccount,
        accountType = model.accountType,
        accountNumber = model.accountNumber,
        routingNumber = model.routingNumber,
        branchNumber = model.branchNumber,
        pin = model.pin,
        swiftCode = model.swiftCode,
        iban = model.iban,
        bankContactPhone = model.bankContactPhone,
    )
}
