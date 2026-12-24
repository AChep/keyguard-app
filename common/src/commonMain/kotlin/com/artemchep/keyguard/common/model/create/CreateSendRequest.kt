package com.artemchep.keyguard.common.model.create

import arrow.optics.optics
import com.artemchep.keyguard.common.model.DSend
import kotlin.time.Instant
import kotlinx.datetime.LocalDateTime
import kotlin.time.Duration

@optics
data class CreateSendRequest(
    val ownership: Ownership? = null,
    val title: String? = null,
    val note: String? = null,
    val password: String? = null,
    val maxAccessCount: String? = null,
    val deletionDateAsDuration: Duration? = null,
    val deletionDate: LocalDateTime? = null,
    val expirationDateAsDuration: Duration? = null,
    val expirationDate: LocalDateTime? = null,
    val disabled: Boolean = false,
    val hideEmail: Boolean = false,
    val authType: DSend.AuthType? = null,
    val emails: List<String> = emptyList(),
    // types
    val type: DSend.Type? = null,
    val text: Text = Text(),
    val file: File = File(),
    // other
    val now: Instant,
    val draftLease: String? = null,
    val expectedVersion: SendVersion? = null,
    val copyOfDeleted: DeletedItem? = null,
) {
    companion object;

    @optics
    data class Ownership(
        val accountId: String?,
    ) {
        companion object;
    }

    @optics
    data class File(
        val uri: String? = null,
        val name: String? = null,
        val size: Long? = null,
    ) {
        companion object;
    }

    @optics
    data class Text(
        val text: String? = null,
        val hidden: Boolean? = null,
    ) {
        companion object;
    }
}
