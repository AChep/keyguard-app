package com.artemchep.keyguard.common.service.export.model

/** The intended reader of vault.json, independent of the archive encryption. */
enum class JsonExportTarget {
    Keyguard,
    Bitwarden,
}
