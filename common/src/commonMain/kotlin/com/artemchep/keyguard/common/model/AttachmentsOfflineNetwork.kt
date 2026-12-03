package com.artemchep.keyguard.common.model

/**
 * The networks over which the setting that keeps every attachment
 * offline downloads its copies. "Unmetered" follows what the OS reports.
 */
enum class AttachmentsOfflineNetwork(
    val code: String,
) {
    ANY("any"),
    UNMETERED("unmetered"),
    ;

    companion object {
        val DEFAULT = UNMETERED

        /**
         * Reads an unknown code, for example one written by a newer version,
         * as [UNMETERED], the stricter choice.
         */
        fun of(code: String): AttachmentsOfflineNetwork =
            entries.firstOrNull { it.code == code } ?: UNMETERED
    }
}
