package com.artemchep.keyguard.feature.auth.nativeaccount

import com.artemchep.keyguard.feature.nativeaccount.model.Id

/** The first characters of an id: enough to tell devices apart on a screen. */
internal fun shortId(id: Id): String = id.toString().take(SHORT_ID_LENGTH)

internal const val SHORT_ID_LENGTH = 8
