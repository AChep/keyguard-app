package com.artemchep.keyguard.feature.authrequest

import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.common.model.GroupableShapeItem
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.common.model.getShapeState
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.ui.SimpleNote
import kotlin.time.Instant

/** A row of the access request screens. */
sealed interface AuthRequestItem {
    val id: String

    /** A pending request; opens its details. */
    data class Request(
        override val id: String,
        val deviceKind: AuthRequestDeviceKind,
        val device: String,
        val fingerprint: String,
        val ipAddress: String?,
        val creationDate: Instant,
        val shapeState: Int = ShapeState.ALL,
        val onClick: () -> Unit,
    ) : AuthRequestItem, GroupableShapeItem<Request> {
        override fun withShape(shape: Int) = copy(shapeState = shape)
    }

    /** A detail of a request with an [icon], such as the account it asks for. */
    data class Field(
        override val id: String,
        val icon: ImageVector,
        val title: String,
        val value: String,
        val text: String? = null,
        val shapeState: Int = ShapeState.ALL,
    ) : AuthRequestItem, GroupableShapeItem<Field> {
        override fun withShape(shape: Int) = copy(shapeState = shape)
    }

    /** The details of a request, a title and a value per row. */
    data class Table(
        override val id: String,
        val table: VaultViewItem.Table,
    ) : AuthRequestItem, GroupableShapeItem<Table> {
        override fun withShape(shape: Int) = copy(table = table.copy(shapeState = shape))
    }

    /** The fingerprint phrase to compare, shown as on the account screen. */
    data class Fingerprint(
        override val id: String,
        val value: VaultViewItem.Value,
    ) : AuthRequestItem, GroupableShapeItem<Fingerprint> {
        override fun withShape(shape: Int) = copy(value = value.copy(shapeState = shape))
    }

    /** A gap between two groups of rows. */
    data class Section(
        override val id: String,
    ) : AuthRequestItem

    /** Why a request can not be answered or could not be loaded. */
    data class Note(
        override val id: String,
        val text: String,
        val type: SimpleNote.Type,
    ) : AuthRequestItem

    /** How to answer a request, under the rows it explains. */
    data class Hint(
        override val id: String,
        val text: String,
    ) : AuthRequestItem

    /** Answers a request: deny first, as it is the safe choice. */
    data class Actions(
        override val id: String,
        val denyText: String,
        val confirmText: String,
        /** Counted down on the confirm button. */
        val expirationDate: Instant,
        val denying: Boolean = false,
        val confirming: Boolean = false,
        val onDeny: () -> Unit,
        val onConfirm: () -> Unit,
    ) : AuthRequestItem
}

/** Rounds the corners of the consecutive groupable items as one block. */
fun List<AuthRequestItem>.transformShapes(): List<AuthRequestItem> = this
    .mapIndexed { index, item ->
        if (item !is GroupableShapeItem<*>) {
            return@mapIndexed item
        }
        val shapeState = getShapeState(
            list = this,
            index = index,
            predicate = { el, _ -> el is GroupableShapeItem<*> },
        )
        item.withShape(shapeState) as AuthRequestItem
    }
