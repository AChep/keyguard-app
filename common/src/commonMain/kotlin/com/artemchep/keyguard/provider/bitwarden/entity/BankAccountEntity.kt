package com.artemchep.keyguard.provider.bitwarden.entity

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

/**
 * The members of a bank account item. Each one is free text, numbers
 * included: an account number may start with zeros.
 */
@Serializable
data class BankAccountEntity(
    @JsonNames("bankName")
    @SerialName("BankName")
    val bankName: String? = null,
    @JsonNames("nameOnAccount")
    @SerialName("NameOnAccount")
    val nameOnAccount: String? = null,
    @JsonNames("accountType")
    @SerialName("AccountType")
    val accountType: String? = null,
    @JsonNames("accountNumber")
    @SerialName("AccountNumber")
    val accountNumber: String? = null,
    @JsonNames("routingNumber")
    @SerialName("RoutingNumber")
    val routingNumber: String? = null,
    @JsonNames("branchNumber")
    @SerialName("BranchNumber")
    val branchNumber: String? = null,
    @JsonNames("pin")
    @SerialName("Pin")
    val pin: String? = null,
    @JsonNames("swiftCode")
    @SerialName("SwiftCode")
    val swiftCode: String? = null,
    @JsonNames("iban")
    @SerialName("Iban")
    val iban: String? = null,
    @JsonNames("bankContactPhone")
    @SerialName("BankContactPhone")
    val bankContactPhone: String? = null,
)
