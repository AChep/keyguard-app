package com.artemchep.keyguard.common.model

/**
 * @property patch for each item, whether to ignore each alert type.
 * @property opened what a dialog opened on several items showed, in the terms of [patch]; null
 * where no dialog did. A row of a native account then gets only the switches its user flipped;
 * the other rows get the whole patch.
 */
data class PatchWatchtowerAlertCipherRequest(
    val patch: Map<String, Map<DWatchtowerAlertType, Boolean>>,
    val opened: Map<DWatchtowerAlertType, Boolean>? = null,
)
