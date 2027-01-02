package com.artemchep.keyguard.feature.home.vault.model

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.AnnotatedString
import arrow.optics.optics
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.GroupableShapeItem
import com.artemchep.keyguard.common.model.PasswordStrength
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.attachments.SelectableItemState
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.home.vault.search.query.compiler.VaultTextField
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.common.model.AccentColors
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.PersistentSet
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Instant
import kotlin.uuid.Uuid
import com.artemchep.keyguard.ui.theme.toColor

@Immutable
interface VaultItemPresentation {
    val source: DSecret
    val accentLight: Color get() = source.accentLight.toColor()
    val accentDark: Color get() = source.accentDark.toColor()
    val icon: VaultItemIcon
    val title: AnnotatedString
    val text: String?
    val favourite: Boolean get() = source.favorite
    val attachments: Boolean get() = source.attachments.isNotEmpty()
}

@Immutable
data class DefaultVaultItemPresentation(
    override val source: DSecret,
    override val icon: VaultItemIcon,
    override val title: AnnotatedString,
    override val text: String?,
) : VaultItemPresentation

@Immutable
@optics
sealed interface VaultItem2 {
    companion object

    val id: String
    val contentType: String

    @Immutable
    data class QuickFilters(
        override val id: String,
        val items: ImmutableList<Item>,
    ) : VaultItem2 {
        companion object;

        override val contentType: String get() = "quick_filters"

        data class Item(
            val key: String = Uuid.random().toString(),
            val leading: (@Composable () -> Unit)? = null,
            val imageVector: ImageVector? = null,
            val title: String,
            val selected: Boolean = false,
            val primary: Boolean = false,
            val onClick: (() -> Unit)? = null,
        )
    }

    @Immutable
    data class Button(
        override val id: String,
        val title: String,
        val shapeState: Int = ShapeState.ALL,
        val leading: (@Composable () -> Unit)? = null,
        val onClick: (() -> Unit)? = null,
    ) : VaultItem2, GroupableShapeItem<Button> {
        companion object;

        override val contentType: String get() = "button"

        override fun withShape(shape: Int) = copy(shapeState = shape)
    }

    @Immutable
    data object NoSuggestions : VaultItem2 {
        override val id: String get() = "vault_item:no_suggestions"
        override val contentType: String get() = "no_suggestions"
    }

    @Immutable
    data object NoItems : VaultItem2 {
        override val id: String get() = "vault_item:no_items"
        override val contentType: String get() = "no_items"
    }

    @Immutable
    data class Section(
        override val id: String = Uuid.random().toString(),
        val text: TextHolder? = null,
        val caps: Boolean = true,
    ) : VaultItem2 {
        companion object;

        override val contentType: String get() = "section"
    }

    @Immutable
    data class Item(
        override val id: String,
        override val source: DSecret,
        val interactionId: String = source.id,
        override val accentLight: Color,
        override val accentDark: Color,
        val tag: String? = source.accountId,
        val accountId: String,
        val groupId: String?,
        val revisionDate: Instant,
        val createdDate: Instant?,
        val password: String?,
        val passwordRevisionDate: Instant?,
        val score: PasswordStrength?,
        val type: String,
        val folderId: String?,
        override val icon: VaultItemIcon,
        val feature: Feature,
        val copyText: CopyText,
        val token: TotpToken?,
        val passwords: ImmutableList<Password>,
        val passkeys: ImmutableList<Passkey>,
        val attachments2: ImmutableList<Attachment>,
        /**
         * The name of the item.
         */
        override val title: AnnotatedString,
        override val text: String?,
        val searchContextBadge: SearchContextBadge? = null,
        val hasConflicts: Boolean = false,
        override val favourite: Boolean,
        override val attachments: Boolean,
        val shapeState: Int = ShapeState.ALL,
        //
        val action: Action,
        val localStateSource: LocalStateSource,
    ) : VaultItem2, GroupableShapeItem<Item>, VaultItemPresentation {
        companion object;

        override val contentType: String get() = "item"

        override fun withShape(shape: Int) = copy(shapeState = shape)

        @Immutable
        data class LocalState(
            val openedState: OpenedState,
            val selectableItemState: SelectableItemState,
        )

        @Immutable
        data class OpenedState(
            val isOpened: Boolean,
        )

        @Immutable
        sealed interface LocalStateSource {
            @Immutable
            data class PerItem(
                val stateFlow: StateFlow<LocalState>,
            ) : LocalStateSource

            @Immutable
            data class Shared(
                val stateFlow: StateFlow<SharedState>,
                val canSelect: Boolean = true,
                val onToggleSelection: (String) -> Unit,
            ) : LocalStateSource
        }

        @Immutable
        data class SharedState(
            val selectedIds: PersistentSet<String>,
            val openedId: String?,
        ) {
            fun forItem(itemId: String) = SharedItemState(
                selecting = selectedIds.isNotEmpty(),
                selected = itemId in selectedIds,
                opened = itemId == openedId,
            )
        }

        @Immutable
        data class SharedItemState(
            val selecting: Boolean,
            val selected: Boolean,
            val opened: Boolean,
        )

        @Immutable
        sealed interface Action {
            @Immutable
            data object None : Action

            @Immutable
            data class Dropdown(
                val actions: List<ContextItem>,
            ) : Action

            @Immutable
            data class Go(
                val onClick: () -> Unit,
            ) : Action
        }

        @Immutable
        data class Password(
            val conceal: Boolean,
            val source: DSecret.Login,
            val onClick: (() -> Unit)?,
        )

        @Immutable
        data class Passkey(
            val source: DSecret.Login.Fido2Credentials,
            val onClick: () -> Unit,
        )

        @Immutable
        data class Attachment(
            val source: DSecret.Attachment,
            val onClick: () -> Unit,
        )

        @Immutable
        data class SearchContextBadge(
            val field: VaultTextField,
            val text: String,
        )

        @Immutable
        sealed interface Feature {
            @Immutable
            data object None : Feature

            @Immutable
            data class Totp(
                val token: TotpToken,
            ) : Feature

            @Immutable
            data class Organization(
                val name: String,
                val accentColors: AccentColors,
            ) : Feature
        }
    }
}
