package com.artemchep.keyguard.feature.navigation

import com.artemchep.keyguard.common.model.CliAgentUsageHistoryClient
import com.artemchep.keyguard.common.model.DFilter
import com.artemchep.keyguard.common.model.DSendFilter
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
sealed interface RouteDescriptor {
    @Serializable
    @SerialName("environments")
    data object Environments : RouteDescriptor

    @Serializable
    @SerialName("account.view")
    data class AccountView(val accountId: String) : RouteDescriptor

    @Serializable
    @SerialName("account.client_certificate")
    data class AccountClientCertificate(val accountId: String) : RouteDescriptor

    /** Creates an environment, or edits the one with the [environmentId]. */
    @Serializable
    @SerialName("environments.edit")
    data class EnvironmentEdit(val environmentId: String? = null) : RouteDescriptor

    @Serializable
    @SerialName("vault.cipher.view")
    data class VaultCipherView(
        val itemId: String,
        val accountId: String,
    ) : RouteDescriptor

    @Serializable
    @SerialName("vault.list")
    data class VaultList(
        val title: String? = null,
        val filter: DFilter? = null,
        val sortId: String? = null,
        val main: Boolean = false,
        // VaultRoute.Args.SearchBy enum name (defaults to ALL on an unknown value).
        val searchBy: String = "ALL",
        val trash: Boolean? = false,
        val archive: Boolean? = false,
        val preselect: Boolean = true,
        val canAddSecrets: Boolean = true,
        // false = VaultRoute; true = the archive/trash/* VaultListRoute
        val stacked: Boolean = false,
    ) : RouteDescriptor

    @Serializable
    @SerialName("send.list")
    data class SendList(
        val title: String? = null,
        val filter: DSendFilter? = null,
        val sortId: String? = null,
        val main: Boolean = false,
        // SendRoute.Args.SearchBy enum name (defaults to ALL on an unknown value).
        val searchBy: String = "ALL",
        val trash: Boolean? = false,
        val preselect: Boolean = true,
        val canAddSecrets: Boolean = true,
    ) : RouteDescriptor

    @Serializable
    @SerialName("send.view")
    data class SendView(
        val sendId: String,
        val accountId: String,
    ) : RouteDescriptor

    @Serializable
    @SerialName("vault.cipher.password_history")
    data class PasswordHistory(
        val itemId: String,
    ) : RouteDescriptor

    /** The SSH agent's signing history, of one cipher or (`null`) of all. */
    @Serializable
    @SerialName("sshagent.history")
    data class SshAgentHistory(
        val cipherId: String? = null,
    ) : RouteDescriptor

    /**
     * The CLI agent's request log, of one environment or (`null`) of
     * the requests of one [client].
     */
    @Serializable
    @SerialName("cliagent.history")
    data class CliAgentHistory(
        val client: CliAgentUsageHistoryClient? = null,
        val cipherId: String? = null,
    ) : RouteDescriptor

    // Intentionally carries no password, attempt, or result data.
    @Serializable
    @SerialName("vault.cipher.password_memory")
    data object PasswordMemory : RouteDescriptor

    @Serializable
    @SerialName("generator")
    data class Generator(
        val uris: List<String> = emptyList(),
        val username: Boolean = false,
        val password: Boolean = false,
        val sshKey: Boolean = false,
        val gpgKey: Boolean = false,
        val storageKey: String? = null,
    ) : RouteDescriptor

    @Serializable
    @SerialName("generator.wordlist.view")
    data class WordlistView(
        val wordlistId: Long,
    ) : RouteDescriptor

    @Serializable
    @SerialName("vault.organizations")
    data class Organizations(
        val accountId: String,
    ) : RouteDescriptor

    @Serializable
    @SerialName("vault.collections")
    data class Collections(
        val accountId: String,
        val organizationId: String?,
    ) : RouteDescriptor

    @Serializable
    @SerialName("vault.equivalent_domains")
    data class EquivalentDomains(
        val accountId: String,
    ) : RouteDescriptor

    /** The access requests of other devices that wait for an answer of an account. */
    @Serializable
    @SerialName("account.auth_requests")
    data class AuthRequests(
        val accountId: String,
    ) : RouteDescriptor

    /** Confirms or denies one access request of another device. */
    @Serializable
    @SerialName("account.auth_request")
    data class AuthRequest(
        val accountId: String,
        val requestId: String,
    ) : RouteDescriptor

    @Serializable
    @SerialName("vault.folders")
    data class Folders(
        val filter: DFilter? = null,
        val empty: Boolean = false,
        val parent: Parent? = null,
    ) : RouteDescriptor {
        @Serializable
        data class Parent(
            val accountId: String,
            val folderId: String,
        )
    }

    @Serializable
    @SerialName("vault.duplicates")
    data class Duplicates(
        val filter: DFilter? = null,
    ) : RouteDescriptor

    @Serializable
    @SerialName("vault.export")
    data class Export(
        val title: String? = null,
        val filter: DFilter? = null,
    ) : RouteDescriptor

    /** Imports items from another password manager into the account. */
    @Serializable
    @SerialName("vault.import")
    data class Import(
        val accountId: String,
        val configuredBackup: Boolean = false,
    ) : RouteDescriptor

    @Serializable
    @SerialName("vault.cipher_filter.view")
    data class CipherFilterView(
        val filterId: String,
        val title: String,
    ) : RouteDescriptor

    @Serializable
    @SerialName("vault.attachments")
    data object Downloads : RouteDescriptor

    @Serializable
    @SerialName("watchtower")
    data class Watchtower(
        val filter: DFilter? = null,
    ) : RouteDescriptor

    @Serializable
    @SerialName("watchtower.alerts")
    data class WatchtowerAlerts(val filter: DFilter? = null) : RouteDescriptor

    @Serializable
    @SerialName("vault.cipher_filters")
    data object CipherFilters : RouteDescriptor

    @Serializable
    @SerialName("generator.history")
    data object GeneratorHistory : RouteDescriptor

    @Serializable
    @SerialName("generator.email_relay")
    data object EmailRelayList : RouteDescriptor

    @Serializable
    @SerialName("generator.wordlist.list")
    data object WordlistList : RouteDescriptor

    @Serializable
    @SerialName("gpg.tools")
    data object GpgTools : RouteDescriptor

    @Serializable
    @SerialName("settings")
    data object Settings : RouteDescriptor

    @Serializable
    @SerialName("feedback")
    data object Feedback : RouteDescriptor

    @Serializable
    @SerialName("settings.subscriptions")
    data object Subscriptions : RouteDescriptor

    @Serializable
    @SerialName("directory.two_fa")
    data object TwoFaServices : RouteDescriptor

    @Serializable
    @SerialName("directory.passkeys")
    data object PasskeysServices : RouteDescriptor

    @Serializable
    @SerialName("directory.get_my_data")
    data object JustGetMyDataServices : RouteDescriptor

    @Serializable
    @SerialName("directory.delete_me")
    data object JustDeleteMeServices : RouteDescriptor

    /** Links this app with the apps on the user's other devices. */
    @Serializable
    @SerialName("settings.app_link")
    data object AppLink : RouteDescriptor

    /**
     * Pairs this app with the app on another device, and [scan]s the code of the other one
     * or shows one.
     */
    @Serializable
    @SerialName("settings.app_link.pair")
    data class AppLinkPair(
        val scan: Boolean = false,
    ) : RouteDescriptor

    /** How this device reaches its linked apps: the relay and the local network. */
    @Serializable
    @SerialName("settings.app_link.connection")
    data object AppLinkConnection : RouteDescriptor

    @Serializable
    @SerialName("unmapped")
    data class Unmapped(
        val type: String,
    ) : RouteDescriptor
}
