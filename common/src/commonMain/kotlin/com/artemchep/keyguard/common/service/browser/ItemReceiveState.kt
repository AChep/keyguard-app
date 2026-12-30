package com.artemchep.keyguard.common.service.browser

enum class ReceiveStage {
    CONNECTING,
    SCAN,
    CODE,
    CONFIRM,
    READY,
    PREPARING,
    RECEIVING,
    RECEIVED,
    FAILED,
    CLEARED,
}

class ReceiveField(
    val label: String,
    val revealed: String? = null,
) {
    val labelPreview = shareFieldNamePreview(label)
}

class ReceiveFile(
    val name: String,
    val size: String,
)

/** No attachment bytes or concealed values in UI snapshots. The invitation is visible only until the first join. */
class ReceiveState(
    val stage: ReceiveStage,
    val invitation: String? = null,
    val progress: Int? = null,
    val fields: List<ReceiveField> = emptyList(),
    val files: List<ReceiveFile> = emptyList(),
)
