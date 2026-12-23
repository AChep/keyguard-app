@file:JvmName("DSendFun")

package com.artemchep.keyguard.common.model

import kotlin.jvm.JvmName

import arrow.optics.optics
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.exists
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlin.time.Clock
import kotlin.time.Instant

@optics
data class DSend(
    val id: String,
    val accountId: String,
    val accessId: String,
    val keyBase64: String?,
    val revisionDate: Instant,
    val createdDate: Instant?,
    val deletedDate: Instant?,
    val expirationDate: Instant?,
    val service: BitwardenService,
    // common
    val authType: AuthType,
    val name: String,
    val notes: String,
    val accessCount: Int,
    val maxAccessCount: Int? = null,
    val hasPassword: Boolean,
    val synced: Boolean,
    val disabled: Boolean,
    val hideEmail: Boolean,
    val emails: List<String>,
    val type: Type,
    val text: Text?,
    val file: File?,
    val item: Item? = null,
) : HasAccountId {
    companion object {
    }

    val hasError = service.error.exists(revisionDate)

    val accentLight: ArgbColor
    val accentDark: ArgbColor

    init {
        val colors = generateAccentColors(service.remote?.id ?: id)
        accentLight = colors.light
        accentDark = colors.dark
    }

    /**
     * Returns `true` if the Send is protected by an email access. Such a
     * Send will ask a user to provide a code sent to their email.
     */
    val hasEmailProtection: Boolean get() = emails.isNotEmpty()

    enum class Type {
        None,
        File,
        Text,
        Item,
    }

    // Order of items here affects the order of items
    // shown on the new/edit interface.
    enum class AuthType {
        None,
        Password,
        Email,
    }

    data class File(
        val id: String,
        val fileName: String,
        val size: Long? = null,
        val sizeName: String? = null,
        val pendingUpload: Boolean = false,
    ) {
        companion object;
    }

    data class Text(
        val text: String? = null,
        val hidden: Boolean? = null,
    ) {
        companion object;
    }

    /**
     * A copy of one vault item, made when the send was created. Later
     * changes of the item do not reach the send.
     */
    data class Item(
        /** The remote ID of the item that was copied. */
        val itemId: String?,
        val itemRevisionDate: Instant?,
        val folderName: String?,
        val collectionNames: List<String>,
        val organizationName: String?,
        /** The copy of the item, or `null` if it could not be read. */
        val content: DSecret?,
    ) {
        companion object;
    }

    override fun accountId(): String = accountId
}

val DSend.expiredFlow: Flow<Boolean>
    get() {
        val expirationDate = expirationDate
            ?: return flowOf(false)
        return flow {
            val now = Clock.System.now()
            if (expirationDate <= now) {
                emit(true)
                return@flow
            }

            emit(false)
            delay(expirationDate - now)
            emit(true)
        }
    }

/**
 * Keyguard shows item sends, but does not create or change them. They can
 * still be deleted.
 */
val DSend.readOnly: Boolean
    get() = type == DSend.Type.Item

val DSend.expired: Boolean
    get() = expirationDate != null &&
            expirationDate <= Clock.System.now()


fun DSend.AuthType.titleH() = when (this) {
    DSend.AuthType.None -> Res.string.send_auth_type_none
    DSend.AuthType.Password -> Res.string.send_auth_type_password
    DSend.AuthType.Email -> Res.string.send_auth_type_email
}

fun DSend.Type.titleH() = when (this) {
    DSend.Type.Text -> Res.string.send_type_text
    DSend.Type.File -> Res.string.send_type_file
    DSend.Type.Item -> Res.string.send_type_item
    DSend.Type.None -> Res.string.send_type_unknown
}

fun DSend.Companion.requiresPremium(type: DSend.Type) = when (type) {
    DSend.Type.Text -> false
    DSend.Type.File -> true
    DSend.Type.Item -> true
    DSend.Type.None -> false
}
