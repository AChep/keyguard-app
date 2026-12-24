package com.artemchep.keyguard.feature.auth.bitwarden

import arrow.optics.optics
import com.artemchep.keyguard.feature.auth.bitwarden.sso.BitwardenSsoRoute
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.presentation.editor.EditorAction
import com.artemchep.keyguard.provider.bitwarden.ServerEnv
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

@optics
data class LoginState(
    val email: TextFieldModel,
    val password: TextFieldModel,
    val clientSecret: TextFieldModel? = null,
    val effects: SideEffect = SideEffect(),
    val showCustomEnv: Boolean = false,
    val regionItems: ImmutableList<BitwardenLoginRegionItem> = persistentListOf(),
    val items: List<LoginStateItem> = emptyList(),
    val isLoading: Boolean = false,
    val editor: com.artemchep.keyguard.feature.editor.EditorState = com.artemchep.keyguard.feature.editor.EditorState(),
    val onAuthenticated: () -> Unit = {},
    val onRegisterClick: (() -> Unit)? = null,
    val onLoginClick: (() -> Unit)? = null,
    /** `false` when this login flow cannot offer SSO, e.g. on watches. */
    val isSsoAvailable: Boolean = false,
    val onSsoClick: (() -> Unit)? = null,
    /** `null` while the email has no domain to look up. */
    val serverDiscovery: LoginServerDiscovery? = null,
) {
    companion object;

    @optics
    data class SideEffect(
        val filePickerIntentFlow: Flow<FilePickerIntent<*>> = emptyFlow(),
        val onSuccessFlow: Flow<Unit> = emptyFlow(),
        val onErrorFlow: Flow<BitwardenLoginEvent.Error> = emptyFlow(),
        /** Opens the SSO sign-in for the entered email and server. */
        val onSsoFlow: Flow<BitwardenSsoRoute.Args> = emptyFlow(),
    ) {
        companion object
    }
}

/**
 * Looks up the server published in the DNS records of the email's domain
 * and fills it in. Nothing is looked up until the user asks for it.
 */
data class LoginServerDiscovery(
    val isLoading: Boolean = false,
    /** `null` while the form is busy. */
    val onClick: (() -> Unit)? = null,
)

sealed interface LoginStateItem {
    val id: String

    interface HasOptions<T> {
        val options: List<EditorAction>

        /**
         * Copies the data class replacing the old options with a
         * provided ones.
         */
        fun withOptions(
            options: List<EditorAction>,
        ): T
    }

    interface HasState<T> {
        val state: StateFlow<T>
    }

    data class Url(
        override val id: String,
        override val options: List<EditorAction> = emptyList(),
        override val state: StateFlow<State>,
    ) : LoginStateItem, HasOptions<Url>, HasState<Url.State> {
        override fun withOptions(options: List<EditorAction>): Url =
            copy(
                options = options,
            )

        data class State(
            override val options: List<EditorAction> = emptyList(),
            val label: String,
            val text: TextFieldModel,
        ) : HasOptions<State> {
            override fun withOptions(options: List<EditorAction>): State =
                copy(
                    options = options,
                )
        }
    }

    data class HttpHeader(
        override val id: String,
        override val options: List<EditorAction> = emptyList(),
        override val state: StateFlow<State>,
    ) : LoginStateItem, HasOptions<HttpHeader>, HasState<HttpHeader.State> {
        override fun withOptions(options: List<EditorAction>): HttpHeader =
            copy(
                options = options,
            )

        data class State(
            override val options: List<EditorAction> = emptyList(),
            val label: TextFieldModel,
            val text: TextFieldModel,
        ) : HasOptions<State> {
            override fun withOptions(options: List<EditorAction>) =
                copy(
                    options = options,
                )
        }
    }

    data class MutualTls(
        override val id: String,
        override val options: List<EditorAction> = emptyList(),
        override val state: StateFlow<State>,
    ) : LoginStateItem, HasOptions<MutualTls>, HasState<MutualTls.State> {
        override fun withOptions(options: List<EditorAction>): MutualTls =
            copy(
                options = options,
            )

        data class CertificateMetadata(
            val displayName: String,
            /** Localized labels and values shared by Compose and native renderers. */
            val issuerText: String,
            val expiresText: String,
        )

        data class State(
            override val options: List<EditorAction> = emptyList(),
            val certificateMetadata: CertificateMetadata? = null,
            /** An imported file, or a certificate of the system's store. */
            val certificate: ServerEnv.MutualTls? = null,
            val onPickFile: (() -> Unit)? = null,
            val onFileDrop: ((FilePickerResult) -> Unit)? = null,
            val onClearFile: (() -> Unit)? = null,
            /** The platform has a certificate store that the app can use. */
            val systemStore: Boolean = false,
            /** Opens the certificate chooser of the system. */
            val onChooseSystem: (() -> Unit)? = null,
        ) : HasOptions<State> {
            override fun withOptions(options: List<EditorAction>) =
                copy(
                    options = options,
                )
        }
    }

    //
    // Items that may modify the amount of items in the
    // list.
    //

    data class Section(
        override val id: String,
        val text: String? = null,
    ) : LoginStateItem

    data class Label(
        override val id: String,
        val text: String,
    ) : LoginStateItem

    data class Add(
        override val id: String,
        val text: String,
        val actions: List<EditorAction>,
    ) : LoginStateItem
}
