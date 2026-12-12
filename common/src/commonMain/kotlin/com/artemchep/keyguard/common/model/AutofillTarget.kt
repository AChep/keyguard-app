package com.artemchep.keyguard.common.model

/** Evidence from the form itself. A missing web origin alone is inconclusive. */
enum class AutofillFormKind {
    Unknown,
    Web,
    Native,
}

data class AutofillTarget(
    val username: String? = null,
    val links: List<LinkInfoPlatform> = emptyList(),
    val hints: List<AutofillHint> = emptyList(),
    val maxCount: Int = -1,
    val formKind: AutofillFormKind = AutofillFormKind.Unknown,
)
