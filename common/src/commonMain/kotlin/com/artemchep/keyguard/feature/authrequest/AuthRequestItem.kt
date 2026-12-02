package com.artemchep.keyguard.feature.authrequest

import com.artemchep.keyguard.common.model.GroupableShapeItem
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.common.model.getShapeState

/** A row of the access request screens. */
sealed interface AuthRequestItem {
    val id: String

    /** The account that the requests below it ask to access. */
    data class Account(
        override val id: String,
        val email: String,
        val server: String,
    ) : AuthRequestItem

    /** A pending request; opens its details. */
    data class Request(
        override val id: String,
        val fingerprintTitle: String,
        val fingerprint: String,
        val deviceType: String,
        val date: String,
        val shapeState: Int = ShapeState.ALL,
        val onClick: () -> Unit,
    ) : AuthRequestItem, GroupableShapeItem<Request> {
        override fun withShape(shape: Int) = copy(shapeState = shape)
    }

    /** The question the details of a request ask, [text] names the account. */
    data class Header(
        override val id: String,
        val title: String,
        val text: String?,
    ) : AuthRequestItem

    /** A detail of a request, the [fingerprint] phrase is highlighted. */
    data class Field(
        override val id: String,
        val title: String,
        val value: String,
        val fingerprint: Boolean = false,
        val shapeState: Int = ShapeState.ALL,
    ) : AuthRequestItem, GroupableShapeItem<Field> {
        override fun withShape(shape: Int) = copy(shapeState = shape)
    }

    /** Why a request can not be answered. */
    data class Note(
        override val id: String,
        val text: String,
    ) : AuthRequestItem

    /** Answers a request: deny first, as it is the safe choice. */
    data class Actions(
        override val id: String,
        val denyText: String,
        val confirmText: String,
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
