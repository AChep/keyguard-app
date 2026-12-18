package com.artemchep.keyguard.feature.browserextension.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

// The fields of each message of README section 5 and 6. Byte strings are
// standard Base64 with padding; WebAuthn JSON keeps its own base64url.

/** The state of the vault, as a response or an event reports it. */
@Serializable
enum class BrowserVaultState {
    @SerialName("locked")
    LOCKED,

    @SerialName("unlocked")
    UNLOCKED,
}

@Serializable
data class HelloRequest(
    /** The highest protocol version the extension speaks. */
    val protocol: Int,
    val capabilities: List<String>,
    @SerialName("supported_suites") val supportedSuites: List<Int>? = null,
)

@Serializable
data class HelloResponse(
    /** The version of the session: the lower of both sides' highest. */
    val protocol: Int,
    val capabilities: List<String>,
    val paired: Boolean,
    val vault: BrowserVaultState,
    @SerialName("supported_suites") val supportedSuites: List<Int>? = null,
    @SerialName("selected_suite") val selectedSuite: Int? = null,
)

@Serializable
data class PairCommitRequest(
    /** Base64 of the 32-byte commitment to the extension's nonce. */
    val commit: String,
    /** The name the extension suggests for itself, 1 to 64 characters. */
    val name: String,
)

@Serializable
data class PairCommitResponse(
    /** Base64 of the app's 32-byte nonce. */
    val nonce: String,
)

@Serializable
data class PairRevealRequest(
    /** Base64 of the extension's 32-byte nonce. */
    val nonce: String,
)

/** The response to `unlock` and `authorize`. */
@Serializable
data class VaultResponse(
    val vault: BrowserVaultState,
)

/** The response to `pair_reveal` and `authorize_reveal`: the session holds the new run token from then on. */
@Serializable
data class AuthorizedResponse(
    val vault: BrowserVaultState,
    /** Base64 of the 32-byte run token of the browser's run. */
    val token: String,
)

@Serializable
data class AuthorizeCommitRequest(
    /** Base64 of the 32-byte commitment to the extension's nonce. */
    val commit: String,
)

@Serializable
data class AuthorizeRequest(
    /** Base64 of the 32-byte run token. */
    val token: String,
)

/** Only portable artwork. The desktop resolves any database-local reference. */
@Serializable
data class BrowserItemIcon(
    val predefined: String? = null,
    val png: String? = null,
) {
    override fun toString(): String = "BrowserItemIcon(redacted)"
}

@Serializable
data class SuggestRequest(
    val url: String,
    /** `"login"`, `"passkey"`; `null` means `["login"]`. */
    val kinds: List<String>? = null,
    @SerialName("rp_id")
    val rpId: String? = null,
    /** `true` when the page is in a private window: the app stores no browsing data of it. README section 4. */
    @SerialName("private_window")
    val privateWindow: Boolean? = null,
    @SerialName("include_icons") val includeIcons: Boolean? = null,
)

@Serializable
data class SuggestResponse(
    /** A blocked URI stops autofill on the page; the items are empty. */
    val blocked: Boolean,
    /** A blocked URI stops saving a login on the page: true whenever [blocked] is. */
    @SerialName("save_blocked")
    val saveBlocked: Boolean,
    val truncated: Boolean,
    val items: List<SuggestItem>,
)

@Serializable
data class SuggestItem(
    val handle: String,
    val name: String,
    val username: String? = null,
    val account: String,
    @SerialName("has_password")
    val hasPassword: Boolean,
    @SerialName("has_totp")
    val hasTotp: Boolean,
    val reprompt: Boolean,
    val passkeys: List<SuggestPasskey>? = null,
    /** `true` on the first item when it is the login used last on this device; absent otherwise. */
    @SerialName("last_used")
    val lastUsed: Boolean? = null,
    /** `true` when the item's collections hide its password; absent otherwise. A fill still releases it. */
    @SerialName("password_hidden")
    val passwordHidden: Boolean? = null,
    /** `true` when the item is a favorite; absent otherwise. */
    val favorite: Boolean? = null,
    /**
     * A URI of the item matches the page, as for [SearchItem.matched]; a name
     * alike the page doesn't count. Absent from older apps.
     */
    val matched: Boolean? = null,
    /** The item's URIs, in order, at most 5, without those over 1024 characters; absent when none is listed. */
    val uris: List<String>? = null,
    /** How many URIs the item has in all, when more than [uris] lists; absent otherwise. */
    @SerialName("uri_count")
    val uriCount: Int? = null,
    /** Indices in [uris] that are patterns, never destinations. */
    @SerialName("regex_uris")
    val regexUris: List<Int>? = null,
    /** The name of the item's folder; absent when it has none. */
    val folder: String? = null,
    /** When the item last changed, as an ISO-8601 instant. */
    @SerialName("revision_date")
    val revisionDate: String? = null,
    val icon: BrowserItemIcon? = null,
)

@Serializable
data class SuggestPasskey(
    val handle: String,
    @SerialName("user_name")
    val userName: String,
    @SerialName("user_display_name")
    val userDisplayName: String? = null,
)

/** Without a query, lists favorites. With one, searches all visible logins. */
@Serializable
data class ListLinksRequest(
    val query: String? = null,
    val offset: Int = 0,
    @SerialName("include_icons") val includeIcons: Boolean? = null,
)

@Serializable
data class ListLinksResponse(
    val items: List<BrowserLink>,
    val truncated: Boolean,
)

/** Popup navigation only. No page, fill handle or credentials. */
@Serializable
data class BrowserLink(
    val name: String,
    val uris: List<String>,
    val icon: BrowserItemIcon? = null,
)

@Serializable
data class SearchRequest(
    /** 2 to 100 code points, once trimmed. */
    val query: String,
    /** The page, as for `suggest`. */
    val url: String,
    /** As for [SuggestRequest.privateWindow]. */
    @SerialName("private_window")
    val privateWindow: Boolean? = null,
    @SerialName("include_icons") val includeIcons: Boolean? = null,
)

@Serializable
data class SearchResponse(
    val blocked: Boolean,
    val truncated: Boolean,
    val items: List<SearchItem>,
)

/** A [SuggestItem] without passkeys, last use, folder or revision date. */
@Serializable
data class SearchItem(
    val handle: String,
    val name: String,
    val username: String? = null,
    val account: String,
    @SerialName("has_password")
    val hasPassword: Boolean,
    @SerialName("has_totp")
    val hasTotp: Boolean,
    val reprompt: Boolean,
    /** A URI of the item matches the page; a release of an item that doesn't always prompts. */
    val matched: Boolean,
    /** As for [SuggestItem.passwordHidden]. */
    @SerialName("password_hidden")
    val passwordHidden: Boolean? = null,
    /** As for [SuggestItem.favorite]. */
    val favorite: Boolean? = null,
    /** As for [SuggestItem.uris]. */
    val uris: List<String>? = null,
    /** As for [SuggestItem.uriCount]. */
    @SerialName("uri_count")
    val uriCount: Int? = null,
    /** Indices in [uris] that are patterns, never destinations. */
    @SerialName("regex_uris")
    val regexUris: List<Int>? = null,
    val icon: BrowserItemIcon? = null,
)

/** The request of `fill`, `totp` and `fill_key`. */
@Serializable
data class HandleRequest(
    val handle: String,
    val url: String,
    /** The origin of the tab's top frame, when the frame of [url] has another origin. */
    @SerialName("top_origin")
    val topOrigin: String? = null,
    /** As for [SuggestRequest.privateWindow]. */
    @SerialName("private_window")
    val privateWindow: Boolean? = null,
    /**
     * `fill` only: `true` asks for the item's current one-time password too,
     * see [FillResponse.totp]. The `totp` and `fill_key` requests ignore it.
     */
    val totp: Boolean? = null,
)

@Serializable
data class FillResponse(
    val username: String? = null,
    val password: String? = null,
    /**
     * The item's current one-time password, when the request asks for it, see
     * [HandleRequest.totp], the item has a time-based one-time password and
     * the user turned on auto-copy of one-time passwords; absent otherwise.
     */
    val totp: String? = null,
)

@Serializable
data class TotpResponse(
    val code: String,
)

@Serializable
data class GenerateRequest(
    val url: String? = null,
    /** As for [SuggestRequest.privateWindow]. */
    @SerialName("private_window")
    val privateWindow: Boolean? = null,
)

@Serializable
data class GenerateResponse(
    val password: String,
)

@Serializable
data class ListEmailAliasProvidersRequest(
    val url: String,
    @SerialName("private_window")
    val privateWindow: Boolean? = null,
)

@Serializable
data class BrowserEmailAliasProvider(
    val handle: String,
    val name: String,
    val service: String,
)

@Serializable
data class ListEmailAliasProvidersResponse(
    val providers: List<BrowserEmailAliasProvider>,
)

@Serializable
data class CreateEmailAliasRequest(
    val url: String,
    val handle: String,
    @SerialName("private_window")
    val privateWindow: Boolean? = null,
)

@Serializable
data class CreateEmailAliasResponse(
    val alias: String,
)

@Serializable
data class SavePreviewRequest(
    val url: String,
    val username: String,
    @SerialName("private_window") val privateWindow: Boolean? = null,
)

@Serializable
data class SavePreviewResponse(
    val icon: BrowserItemIcon? = null,
)

@Serializable
data class SaveRequest(
    val url: String,
    val username: String? = null,
    val password: String? = null,
    @SerialName("previous_password")
    val previousPassword: String? = null,
    /** As for [SuggestRequest.privateWindow]. */
    @SerialName("private_window")
    val privateWindow: Boolean? = null,
)

@Serializable
data class NeverSaveRequest(
    /** The page, as for `save`. */
    val url: String,
    /** As for [SuggestRequest.privateWindow]. */
    @SerialName("private_window")
    val privateWindow: Boolean? = null,
)

@Serializable
data class PasskeyGetRequest(
    /** The page's origin, which the background takes from the sender. */
    val origin: String,
    /** `PublicKeyCredentialRequestOptionsJSON`. */
    val options: JsonObject,
    val mediation: String,
    @SerialName("same_origin_with_ancestors")
    val sameOriginWithAncestors: Boolean,
    val handle: String? = null,
    /** As for [SuggestRequest.privateWindow]. */
    @SerialName("private_window")
    val privateWindow: Boolean? = null,
)

@Serializable
data class PasskeyCreateRequest(
    val origin: String,
    /** `PublicKeyCredentialCreationOptionsJSON`. */
    val options: JsonObject,
    @SerialName("same_origin_with_ancestors")
    val sameOriginWithAncestors: Boolean,
    /** As for [SuggestRequest.privateWindow]. */
    @SerialName("private_window")
    val privateWindow: Boolean? = null,
)

/** The response of `passkey_get` and `passkey_create`. */
@Serializable
data class PasskeyResponse(
    /** `AuthenticationResponseJSON` or `RegistrationResponseJSON`. */
    val credential: JsonObject,
)

@Serializable
data class CancelRequest(
    /** The `id` of the request to cancel. */
    val target: Long,
)

/** The fields of the `vault` event. */
@Serializable
data class VaultEvent(
    val state: BrowserVaultState,
)

/** Each property names the HTTPS origin receiving this part of the card. */
@Serializable
data class BrowserCardTargets(
    val number: String,
    val name: String? = null,
    val month: String? = null,
    val year: String? = null,
    val code: String? = null,
    val brand: String? = null,
)

@Serializable
data class SuggestCardsRequest(
    val origin: String,
    val targets: BrowserCardTargets,
    val offset: Int = 0,
    @SerialName("include_details") val includeDetails: Boolean? = null,
    @SerialName("private_window") val privateWindow: Boolean? = null,
    @SerialName("include_icons") val includeIcons: Boolean? = null,
)

@Serializable
data class BrowserCardSuggestion(
    val handle: String,
    val brand: String? = null,
    val last4: String,
    val details: BrowserCardDetails? = null,
    val icon: BrowserItemIcon? = null,
)

/** Vault labels for the toolbar popup. Payment values belong to fill_card. */
@Serializable
data class BrowserCardDetails(
    val title: String,
    val account: String,
    val folder: String? = null,
    @SerialName("revision_date") val revisionDate: String,
)

@Serializable
data class SuggestCardsResponse(
    val items: List<BrowserCardSuggestion>,
    val truncated: Boolean,
)

@Serializable
data class FillCardRequest(
    val origin: String,
    val targets: BrowserCardTargets,
    val handle: String,
    @SerialName("private_window") val privateWindow: Boolean? = null,
)

@Serializable
class FillCardResponse(
    val number: String,
    val name: String? = null,
    val month: String? = null,
    val year: String? = null,
    val code: String? = null,
    val brand: String? = null,
)

@Serializable
data class SuggestKeysRequest(
    val url: String,
    /** `"ssh"` or `"gpg"`: the key the field takes. */
    val kind: String,
    @SerialName("private_window") val privateWindow: Boolean? = null,
    @SerialName("include_icons") val includeIcons: Boolean? = null,
)

@Serializable
data class BrowserKeySuggestion(
    val handle: String,
    val name: String,
    val account: String,
    /** As the app shows it; absent when the key has none. */
    val fingerprint: String? = null,
    val reprompt: Boolean,
    /** `true` when the item is a favorite; absent otherwise. */
    val favorite: Boolean? = null,
    val icon: BrowserItemIcon? = null,
)

@Serializable
data class SuggestKeysResponse(
    val blocked: Boolean,
    val truncated: Boolean,
    val items: List<BrowserKeySuggestion>,
)

@Serializable
data class FillKeyResponse(
    /** The OpenSSH public key line, or the ASCII-armored public key block. */
    @SerialName("public_key") val publicKey: String,
    val name: String,
)
