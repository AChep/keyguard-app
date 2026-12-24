package com.artemchep.keyguard.feature.browserextension.protocol

/** The constants of `browserExtension/protocol/README.md`, version 2. */
object BrowserProtocol {
    /**
     * The protocol versions this app speaks. Version 1 sessions are paired by
     * their static key alone, which version 2 no longer trusts with the vault.
     */
    val VERSIONS: IntRange = 2..2

    /** The largest frame of the stream: one Noise message. */
    const val MAX_FRAME_SIZE: Int = 65_535

    /** How long the handshake of a session may take. */
    const val HANDSHAKE_TIMEOUT_MS: Long = 20_000L

    /** The most requests of one session in flight; the app answers more with `busy`. */
    const val MAX_IN_FLIGHT: Int = 8

    /** The most native messaging sessions the app serves at once. */
    const val MAX_SESSIONS: Int = 8

    /** The most WebSocket sessions the app serves at once, counted apart from [MAX_SESSIONS]. */
    const val MAX_WEBSOCKET_SESSIONS: Int = 4

    /** How long WebSocket `pair_commit`s are accepted after the user opens the pairing window. */
    const val WEBSOCKET_PAIRING_WINDOW_MS: Long = 300_000L

    /**
     * The most `pair_commit`s of all sessions of a transport whose prompt
     * the user hasn't seen, within [UNPROMPTED_COMMIT_WINDOW_MS]; the app
     * answers more with `busy`.
     */
    const val MAX_UNPROMPTED_COMMITS: Int = 3

    /** How long a `pair_commit` without a prompt counts toward [MAX_UNPROMPTED_COMMITS]. */
    const val UNPROMPTED_COMMIT_WINDOW_MS: Long = 3_600_000L

    /** The size of a pairing nonce and of its commitment, in bytes. */
    const val NONCE_SIZE: Int = 32

    /** The size of a run token, in bytes, see README section 8. */
    const val RUN_TOKEN_SIZE: Int = 32

    /** The longest name an extension suggests for itself, in characters. */
    const val MAX_NAME_LENGTH: Int = 64

    /** The largest request ID: 2^53 − 1, the largest integer JavaScript holds exactly. */
    const val MAX_ID: Long = (1L shl 53) - 1

    /** How deep the arrays and objects of a message nest at most. */
    const val MAX_DEPTH: Int = 64

    /**
     * The version of a session with an extension whose highest is
     * [extensionMax], or `null` when it speaks none of [versions].
     */
    fun negotiate(extensionMax: Int, versions: IntRange = VERSIONS): Int? =
        minOf(extensionMax, versions.last).takeIf { it in versions }
}

/** How an extension reaches the app, README section 1. */
enum class BrowserTransport {
    NATIVE_MESSAGING,
    WEBSOCKET,
}

/** The origins of the extensions, as the agent validates them. */
object BrowserOrigin {
    /**
     * The origin of every Safari extension over WebSocket: the scheme
     * without a host. Safari picks a new host on every launch, so the agent
     * passes this instead of the header, and a pairing outlives the launch.
     */
    const val SAFARI_WEBSOCKET = "safari-web-extension://"

    private const val CHROME_PREFIX = "chrome-extension://"
    private const val MOZ_PREFIX = "moz-extension://"
    private const val CHROME_ID_LENGTH = 32
    private const val MAX_FIREFOX_ID_LENGTH = 255
    private const val MAX_MOZ_HOST_LENGTH = 64
    private const val FIRST_PRINTABLE = '!'
    private const val LAST_PRINTABLE = '~'

    /**
     * An origin of native messaging, as the browsers pass it to the
     * connector: `chrome-extension://` with 32 letters `a` to `p`, then `/`;
     * or the ID of a Firefox extension: 1 to 255 printable ASCII characters
     * without spaces or `/`. A string that starts as a Chromium origin is
     * only ever read as one. No WebSocket origin passes.
     */
    fun isValid(origin: String): Boolean {
        if (origin.startsWith(CHROME_PREFIX)) {
            return origin.endsWith("/") &&
                isChromiumId(origin.removePrefix(CHROME_PREFIX).removeSuffix("/"))
        }
        return origin.length in 1..MAX_FIREFOX_ID_LENGTH &&
            origin.all { it in FIRST_PRINTABLE..LAST_PRINTABLE && it != '/' }
    }

    /**
     * An origin of WebSocket, as the agent passes it: the `Origin` header
     * as written, `chrome-extension://` with 32 letters `a` to `p`, without
     * a trailing `/`, or `moz-extension://` with 1 to 64 characters of
     * `0`-`9`, `a`-`z` and `-`; or [SAFARI_WEBSOCKET] for any Safari
     * extension. Only the form: the agent checks which extensions may
     * connect. No origin of native messaging passes.
     */
    fun isValidWebSocket(origin: String): Boolean = when {
        origin.startsWith(CHROME_PREFIX) -> isChromiumId(origin.removePrefix(CHROME_PREFIX))
        origin.startsWith(MOZ_PREFIX) -> isMozExtensionHost(origin.removePrefix(MOZ_PREFIX))
        else -> origin == SAFARI_WEBSOCKET
    }

    /**
     * Whether [origin], over WebSocket, names no extension: Firefox picks its
     * `moz-extension` host at random per profile, and every Safari extension
     * has [SAFARI_WEBSOCKET].
     */
    fun namesNoExtension(origin: String): Boolean =
        origin.startsWith(MOZ_PREFIX) || origin == SAFARI_WEBSOCKET

    private fun isChromiumId(id: String): Boolean =
        id.length == CHROME_ID_LENGTH && id.all { it in 'a'..'p' }

    private fun isMozExtensionHost(host: String): Boolean =
        host.length in 1..MAX_MOZ_HOST_LENGTH &&
            host.all { it in '0'..'9' || it in 'a'..'z' || it == '-' }

    /**
     * The transport whose form [origin] has, or `null` when it is valid for
     * neither. The forms never overlap, so a pairing belongs to one transport.
     */
    fun transportOf(origin: String): BrowserTransport? = when {
        isValid(origin) -> BrowserTransport.NATIVE_MESSAGING
        isValidWebSocket(origin) -> BrowserTransport.WEBSOCKET
        else -> null
    }
}

/** The error codes of a response, README section 9. */
enum class BrowserError(val code: String) {
    VAULT_LOCKED("vault_locked"),
    UNPAIRED("unpaired"),

    /** The session is paired, but holds no run token of the browser's current run. */
    UNAUTHORIZED("unauthorized"),
    UPDATE_REQUIRED("update_required"),
    USER_DENIED("user_denied"),
    APPROVAL_TIMEOUT("approval_timeout"),
    NOT_ALLOWED("not_allowed"),
    SECURITY("security"),
    NOT_SUPPORTED("not_supported"),
    INVALID_REQUEST("invalid_request"),

    /** A passkey that `excludeCredentials` names is already in the vault: the page gets `InvalidStateError`. */
    INVALID_STATE("invalid_state"),
    TOO_LARGE("too_large"),
    BUSY("busy"),

    /** The extension cancelled the request with `cancel`. */
    CANCELLED("cancelled"),
}

/** A request that the app answers with an error [code]. */
class BrowserRequestException(val code: BrowserError) : Exception(code.code)

/** A message that breaks the protocol; the app ends the session. Its text never holds the message. */
class BrowserProtocolException(reason: String) : Exception(reason)

/** The optional features of an extension, README section 5. */
enum class BrowserCapability(val wireName: String) {
    PASSKEYS("passkeys"),
    SAVE("save"),
    SAVE_PREVIEW("save_preview"),
    EMAIL_ALIASES("email_aliases"),
    LINKS("links"),
    CARDS("cards"),
    IDENTITIES("identities"),
    KEYS("keys"),
    TOTP_STEP("totp_step"),
    ;

    companion object {
        fun of(wireName: String): BrowserCapability? = entries.firstOrNull { it.wireName == wireName }
    }
}

/** What a session must be before the app serves a request, README section 4. */
enum class BrowserGate {
    /** Any session. */
    NONE,

    /** An unpaired session. */
    UNPAIRED,

    /** A paired session, with or without a run token. */
    PAIRED,

    /** A paired session that holds the run token of the browser's run. */
    AUTHORIZED,

    /** Authorized, while the vault is unlocked. */
    UNLOCKED,

    /** Unlocked, and the user approves the release. */
    APPROVAL,
    ;

    /** The error that refuses a request of this gate, or `null` when the session passes it. */
    fun check(paired: Boolean, authorized: Boolean, unlocked: Boolean): BrowserError? = when (this) {
        NONE -> null
        UNPAIRED -> BrowserError.INVALID_REQUEST.takeIf { paired }
        PAIRED -> BrowserError.UNPAIRED.takeUnless { paired }
        AUTHORIZED, UNLOCKED, APPROVAL -> when {
            !paired -> BrowserError.UNPAIRED
            !authorized -> BrowserError.UNAUTHORIZED
            this != AUTHORIZED && !unlocked -> BrowserError.VAULT_LOCKED
            else -> null
        }
    }
}

/** The requests of version 2, README section 5. */
enum class BrowserRequestType(
    val wireName: String,
    val gate: BrowserGate,
    /** The capability the session must have agreed on, if any. */
    val capability: BrowserCapability? = null,
) {
    HELLO("hello", BrowserGate.NONE),

    /** Answered at once, and never in flight itself. */
    CANCEL("cancel", BrowserGate.NONE),
    PAIR_COMMIT("pair_commit", BrowserGate.UNPAIRED),
    PAIR_REVEAL("pair_reveal", BrowserGate.UNPAIRED),
    PAIR_CONFIRM("pair_confirm", BrowserGate.UNPAIRED),

    /** Starts the confirmation of a new run of a paired browser, README section 8. */
    AUTHORIZE_COMMIT("authorize_commit", BrowserGate.PAIRED),
    AUTHORIZE_REVEAL("authorize_reveal", BrowserGate.PAIRED),

    /** Presents the run token of the browser's run. */
    AUTHORIZE("authorize", BrowserGate.PAIRED),
    UNLOCK("unlock", BrowserGate.AUTHORIZED),
    SUGGEST("suggest", BrowserGate.UNLOCKED),
    SEARCH("search", BrowserGate.UNLOCKED),
    LIST_LINKS("list_links", BrowserGate.UNLOCKED, BrowserCapability.LINKS),
    SUGGEST_CARDS("suggest_cards", BrowserGate.UNLOCKED, BrowserCapability.CARDS),
    FILL_CARD("fill_card", BrowserGate.APPROVAL, BrowserCapability.CARDS),
    SUGGEST_IDENTITIES("suggest_identities", BrowserGate.UNLOCKED, BrowserCapability.IDENTITIES),
    FILL_IDENTITY("fill_identity", BrowserGate.APPROVAL, BrowserCapability.IDENTITIES),
    SUGGEST_KEYS("suggest_keys", BrowserGate.UNLOCKED, BrowserCapability.KEYS),
    FILL_KEY("fill_key", BrowserGate.APPROVAL, BrowserCapability.KEYS),
    FILL("fill", BrowserGate.APPROVAL),
    TOTP("totp", BrowserGate.APPROVAL),
    TOTP_STEP("totp_step", BrowserGate.APPROVAL, BrowserCapability.TOTP_STEP),
    GENERATE("generate", BrowserGate.AUTHORIZED),
    LIST_EMAIL_ALIAS_PROVIDERS("list_email_alias_providers", BrowserGate.UNLOCKED, BrowserCapability.EMAIL_ALIASES),
    CREATE_EMAIL_ALIAS("create_email_alias", BrowserGate.UNLOCKED, BrowserCapability.EMAIL_ALIASES),
    SAVE_PREVIEW("save_preview", BrowserGate.UNLOCKED, BrowserCapability.SAVE_PREVIEW),
    SAVE("save", BrowserGate.UNLOCKED, BrowserCapability.SAVE),

    /** Adds a blocked URI that stops saving on the site of the page. */
    NEVER_SAVE("never_save", BrowserGate.UNLOCKED, BrowserCapability.SAVE),
    // Authorized: a passkey request shows the unlock prompt while the vault
    // is locked, then asks the user as the approval gate does.
    PASSKEY_GET("passkey_get", BrowserGate.AUTHORIZED, BrowserCapability.PASSKEYS),
    PASSKEY_CREATE("passkey_create", BrowserGate.AUTHORIZED, BrowserCapability.PASSKEYS),
    ;

    companion object {
        /** The request of [wireName], or `null` for one this version does not know. */
        fun of(wireName: String): BrowserRequestType? = entries.firstOrNull { it.wireName == wireName }
    }
}
