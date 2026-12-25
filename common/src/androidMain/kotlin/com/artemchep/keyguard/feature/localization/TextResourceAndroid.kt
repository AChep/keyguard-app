package com.artemchep.keyguard.feature.localization

import android.content.Context
import com.artemchep.keyguard.platform.LeContext

suspend fun textResource(text: TextHolder, context: Context): String =
    textResource(text, LeContext(context))
