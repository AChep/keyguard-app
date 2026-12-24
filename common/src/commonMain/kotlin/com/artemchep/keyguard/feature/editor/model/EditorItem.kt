package com.artemchep.keyguard.feature.editor.model

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.model.UsernameVariation2
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.auth.common.SwitchFieldModel
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.filepicker.FileDrop
import com.artemchep.keyguard.feature.home.vault.add.GpgKeyFieldState
import com.artemchep.keyguard.feature.home.vault.add.SshKeyFieldState
import com.artemchep.keyguard.feature.home.vault.model.VaultItemPresentation
import com.artemchep.keyguard.feature.tags.TagsFieldModel
import com.artemchep.keyguard.presentation.editor.EditorAction
import com.artemchep.keyguard.presentation.editor.EditorDecoration
import com.artemchep.keyguard.presentation.editor.EditorTextPurpose
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.StateFlow
import kotlinx.datetime.LocalDateTime

sealed interface EditorItem {
    val id: String

    interface HasOptions<T> {
        val options: ImmutableList<EditorAction>

        /**
         * Copies the data class replacing the old options with a
         * provided ones.
         */
        fun withOptions(options: ImmutableList<EditorAction>): T
    }

    interface HasState<T> {
        val state: StateFlow<T>
    }

    data class Title(
        override val id: String,
        override val state: StateFlow<TextFieldModel>,
    ) : EditorItem,
        HasState<TextFieldModel>

    data class Username(
        override val id: String,
        override val state: StateFlow<State>,
    ) : EditorItem,
        HasState<Username.State> {
        data class State(
            val value: TextFieldModel,
            val type: UsernameVariation2,
        )
    }

    data class Password(
        override val id: String,
        val label: String? = null,
        override val state: StateFlow<TextFieldModel>,
    ) : EditorItem,
        HasState<TextFieldModel>

    data class Text(
        override val id: String,
        val decoration: EditorDecoration? = null,
        val note: String? = null,
        override val state: StateFlow<State>,
    ) : EditorItem,
        HasState<Text.State> {
        data class State(
            val value: TextFieldModel,
            val label: String? = null,
            val singleLine: Boolean = false,
            val purpose: EditorTextPurpose = EditorTextPurpose.Text,
        )
    }

    data class Suggestion(
        override val id: String,
        override val state: StateFlow<State>,
    ) : EditorItem,
        HasState<Suggestion.State> {
        data class State(val items: ImmutableList<Item>)

        data class Item(
            val key: String,
            val text: String,
            val value: String,
            val source: String,
            val selected: Boolean,
            val onClick: (() -> Unit)? = null,
        )
    }

    data class Totp(
        override val id: String,
        override val state: StateFlow<State>,
    ) : EditorItem,
        HasState<Totp.State> {
        data class State(
            val copyText: CopyText,
            val value: TextFieldModel,
            val onScanned: ((String) -> Unit)? = null,
            val totpToken: TotpToken? = null,
        )
    }

    data class Passkey(
        override val id: String,
        override val options: ImmutableList<EditorAction> = persistentListOf(),
        override val state: StateFlow<State>,
    ) : EditorItem,
        HasOptions<Passkey>,
        HasState<Passkey.State> {
        override fun withOptions(options: ImmutableList<EditorAction>) = copy(
            options = options,
        )

        data class State(val passkey: DSecret.Login.Fido2Credentials?)
    }

    data class Attachment(
        override val id: String,
        override val options: ImmutableList<EditorAction> = persistentListOf(),
        val fileDrop: FileDrop? = null,
        override val state: StateFlow<State>,
    ) : EditorItem,
        HasOptions<Attachment>,
        HasState<Attachment.State> {
        override fun withOptions(options: ImmutableList<EditorAction>) = copy(
            options = options,
        )

        data class State(
            val id: String,
            val name: TextFieldModel,
            val size: String? = null,
            /**
             * `true` if the attachment is already uploaded to the server,
             * `false` otherwise.
             */
            val synced: Boolean,
        )
    }

    data class Url(
        override val id: String,
        /** The icon, or `null` for the one of a website. */
        val decoration: EditorDecoration? = null,
        override val options: ImmutableList<EditorAction> = persistentListOf(),
        override val state: StateFlow<State>,
    ) : EditorItem,
        HasOptions<Url>,
        HasState<Url.State> {
        override fun withOptions(options: ImmutableList<EditorAction>) = copy(
            options = options,
        )

        data class State(
            override val options: ImmutableList<EditorAction> = persistentListOf(),
            val text: TextFieldModel,
            /** The label, or `null` for the one of a URI. */
            val label: String? = null,
            val placeholder: String? = null,
            val matchType: DSecret.Uri.MatchType? = null,
            val matchTypeTitle: String? = null,
        ) : HasOptions<State> {
            override fun withOptions(options: ImmutableList<EditorAction>) = copy(
                options = options,
            )
        }
    }

    data class Link(
        override val id: String,
        override val options: ImmutableList<EditorAction> = persistentListOf(),
        override val state: StateFlow<State>,
    ) : EditorItem,
        HasOptions<Link>,
        HasState<Link.State> {
        override fun withOptions(options: ImmutableList<EditorAction>) = copy(
            options = options,
        )

        data class State(
            val link: DSecret.Link? = null,
            /**
             * Presentation of the cipher the link points to, `null` if it
             * can not be resolved.
             */
            val presentation: VaultItemPresentation? = null,
        )
    }

    data class CustomField(
        override val id: String,
        override val options: ImmutableList<EditorAction> = persistentListOf(),
        override val state: StateFlow<State>,
    ) : EditorItem,
        HasOptions<CustomField>,
        HasState<CustomField.State> {
        override fun withOptions(options: ImmutableList<EditorAction>) = copy(
            options = options,
        )

        sealed interface State : HasOptions<State> {
            data class Text(
                override val options: ImmutableList<EditorAction> = persistentListOf(),
                val label: TextFieldModel,
                val text: TextFieldModel,
                val hidden: Boolean = false,
            ) : State {
                override fun withOptions(options: ImmutableList<EditorAction>) = copy(
                    options = options,
                )
            }

            data class Switch(
                override val options: ImmutableList<EditorAction> = persistentListOf(),
                val checked: Boolean = false,
                val onCheckedChange: ((Boolean) -> Unit)? = null,
                val label: TextFieldModel,
            ) : State {
                override fun withOptions(options: ImmutableList<EditorAction>) = copy(
                    options = options,
                )
            }

            data class LinkedId(
                override val options: ImmutableList<EditorAction> = persistentListOf(),
                val value: DSecret.Field.LinkedId?,
                val actions: ImmutableList<EditorAction>,
                val label: TextFieldModel,
            ) : State {
                override fun withOptions(options: ImmutableList<EditorAction>) = copy(
                    options = options,
                )
            }
        }
    }

    data class Tags(
        override val id: String,
        override val state: StateFlow<TagsFieldModel>,
    ) : EditorItem,
        HasState<TagsFieldModel>

    data class Note(
        override val id: String,
        override val state: StateFlow<TextFieldModel>,
        val markdown: Boolean,
    ) : EditorItem,
        HasState<TextFieldModel>

    data class SshKey(
        override val id: String,
        val fileDrop: FileDrop? = null,
        override val state: StateFlow<SshKeyFieldState>,
    ) : EditorItem,
        HasState<SshKeyFieldState>

    data class GpgKey(
        override val id: String,
        val fileDrop: FileDrop? = null,
        override val state: StateFlow<GpgKeyFieldState>,
    ) : EditorItem,
        HasState<GpgKeyFieldState>

    data class Enum(
        override val id: String,
        val decoration: EditorDecoration? = null,
        val label: String,
        override val state: StateFlow<State>,
    ) : EditorItem,
        HasState<Enum.State> {
        data class State(
            val data: Any? = null,
            val value: String = "",
            val dropdown: ImmutableList<EditorAction> = persistentListOf(),
        )
    }

    data class Switch(
        override val id: String,
        val title: String,
        val text: String? = null,
        override val state: StateFlow<SwitchFieldModel>,
    ) : EditorItem,
        HasState<SwitchFieldModel> {
        companion object
    }

    data class Section(
        override val id: String,
        val text: String? = null,
    ) : EditorItem

    //
    // CUSTOM
    //

    data class DateMonthYear(
        override val id: String,
        override val state: StateFlow<State>,
        val label: String,
    ) : EditorItem,
        HasState<DateMonthYear.State> {
        data class State(
            val month: TextFieldModel,
            val year: TextFieldModel,
            val onClick: () -> Unit,
        )
    }

    /**
     * A full date stored as text, picked with a date picker.
     */
    data class Date(
        override val id: String,
        override val state: StateFlow<State>,
        val label: String,
    ) : EditorItem,
        HasState<Date.State> {
        companion object;

        data class State(
            /** The stored text, kept verbatim. */
            val value: TextFieldModel,
            /** The formatted date, or the stored text if it is not a full date. */
            val text: String,
            val onClick: () -> Unit,
            /** Empties the value, `null` if it is already empty. */
            val onClear: (() -> Unit)?,
        )
    }

    data class DateTime(
        override val id: String,
        override val state: StateFlow<State>,
    ) : EditorItem,
        HasState<DateTime.State> {
        companion object;

        data class State(
            val value: LocalDateTime,
            val date: String,
            val time: String,
            val badge: TextFieldModel.Vl? = null,
            val onSelectDate: () -> Unit,
            val onSelectTime: () -> Unit,
        )
    }

    //
    // Items that may modify the amount of items in the
    // list.
    //

    data class AddRow(
        override val id: String,
        val text: String,
        val actions: ImmutableList<EditorAction>,
    ) : EditorItem
}
