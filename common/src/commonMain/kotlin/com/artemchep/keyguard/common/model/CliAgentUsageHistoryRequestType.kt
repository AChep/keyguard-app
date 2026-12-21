package com.artemchep.keyguard.common.model

enum class CliAgentUsageHistoryRequestType(
    val code: Long,
) {
    RUN(code = 0L),
    MCP_AUTHENTICATE(code = 1L),
    MCP_LIST_ENVIRONMENTS(code = 2L),
    MCP_CREATE_ENVIRONMENT(code = 3L),
    MCP_RENAME_ENVIRONMENT(code = 4L),
    MCP_LIST_VARIABLES(code = 5L),
    MCP_APPEND_VARIABLES(code = 6L),
    MCP_CREATE_LOCAL_ENV_FILE(code = 7L),
    MCP_LIST_LOCAL_ENV_FILES(code = 8L),
    READ_LOCAL_ENV_FILE(code = 9L),

    // A browser extension.
    BROWSER_PAIR(code = 10L),
    BROWSER_UNLOCK(code = 11L),
    BROWSER_FILL(code = 12L),
    BROWSER_TOTP(code = 13L),
    BROWSER_SAVE(code = 14L),
    BROWSER_PASSKEY_GET(code = 15L),
    BROWSER_PASSKEY_CREATE(code = 16L),
    BROWSER_NEVER_SAVE(code = 17L),
    BROWSER_AUTHORIZE(code = 18L),
    BROWSER_CREATE_EMAIL_ALIAS(code = 19L),
    BROWSER_FILL_CARD(code = 20L),
    BROWSER_FILL_KEY(code = 21L),
    BROWSER_FILL_IDENTITY(code = 22L),

    /**
     * An unrecognized request type: a command or a tool that this app
     * version does not know, or a code written by a newer app version.
     */
    UNKNOWN(code = -1L),
    ;

    companion object {
        fun of(code: Long): CliAgentUsageHistoryRequestType =
            entries.firstOrNull { it.code == code }
            // Fall back to UNKNOWN instead of crashing so that a database
            // written by a newer app version stays readable.
                ?: UNKNOWN
    }
}
