package com.artemchep.keyguard.autofillsites

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.artemchep.keyguard.android.autofill.AutofillDebugSettings

/**
 * Debug-only switches of the autofill-sites harness (`integration/autofillSites/`):
 * `--el fillDelayMs <n>` holds every fill answer back by n milliseconds.
 */
class AutofillSitesDebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.hasExtra(EXTRA_FILL_DELAY_MS)) {
            AutofillDebugSettings.fillDelayMs = intent.getLongExtra(EXTRA_FILL_DELAY_MS, 0L).coerceAtLeast(0L)
        }
        val status = "fillDelayMs=${AutofillDebugSettings.fillDelayMs}"
        Log.i(TAG, status)
        resultData = status
    }

    companion object {
        const val EXTRA_FILL_DELAY_MS = "fillDelayMs"

        private const val TAG = "AutofillSitesDebug"
    }
}
