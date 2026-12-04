package com.artemchep.keyguard.common.service.export.entity

import kotlinx.serialization.Serializable

/**
 * The `bankAccount` member of an item of the Bitwarden export, with the
 * member names Bitwarden writes.
 */
@Serializable
data class ItemBankAccountExportEntity(
    val bankName: String? = null,
    val nameOnAccount: String? = null,
    val accountType: String? = null,
    val accountNumber: String? = null,
    val routingNumber: String? = null,
    val branchNumber: String? = null,
    val pin: String? = null,
    val swiftCode: String? = null,
    val iban: String? = null,
    val bankContactPhone: String? = null,
)
