package com.artemchep.keyguard.common.model

/**
 * A platform-neutral icon of a filter; each platform maps it to its own
 * icon set.
 */
sealed interface FilterIcon {
    data class CipherType(
        val type: DSecret.Type,
    ) : FilterIcon

    enum class Glyph : FilterIcon {
        Favorite,
        Key,
        Password,
        Attachment,
        AuthReprompt,
        BroadWebsites,
        DuplicateWebsites,
        ExpiringItems,
        FailedItems,
        IgnoredAlerts,
        IncompleteItems,
        Passkey,
        PendingSyncItems,
        PwnedPassword,
        PwnedWebsites,
        ReusedPassword,
        SshKey,
        TwoFa,
        UnsecureWebsites,
        UnusableGpgKey,
        WeakGpgKey,
    }
}
