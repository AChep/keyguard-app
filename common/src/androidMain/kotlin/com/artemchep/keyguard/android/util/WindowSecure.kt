package com.artemchep.keyguard.android.util

import android.view.Window
import android.view.WindowManager
import com.artemchep.keyguard.common.model.AllowScreenshots

/** Hides the window from screenshots and screen recordings unless the user allows them. */
fun Window.applyAllowScreenshots(allowScreenshots: AllowScreenshots) {
    if (allowScreenshots >= AllowScreenshots.LIMITED) {
        clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    } else {
        addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}
