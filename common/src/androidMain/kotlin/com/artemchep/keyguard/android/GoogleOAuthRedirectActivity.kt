package com.artemchep.keyguard.android

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.artemchep.keyguard.common.service.deeplink.DeeplinkService
import com.artemchep.keyguard.di.keyguardKoin

/**
 * Receives the redirect of a Google sign-in from a browser without Auth Tab,
 * and returns to the app. The redirect has the package name as its custom
 * scheme, which Google allows for the app's OAuth client. Only builds that
 * sign in in the browser declare it.
 */
class GoogleOAuthRedirectActivity : Activity() {
    companion object {
        const val DEEPLINK_KEY = "googleOAuthRedirect"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The sign-in checks that the redirect belongs to its attempt.
        intent?.dataString?.let { redirect ->
            keyguardKoin().get<DeeplinkService>().put(DEEPLINK_KEY, redirect)
        }
        // Closes the browser tab above the app, and brings the app back.
        val intent = MainActivity.getIntent(this)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        startActivity(intent)
        finish()
    }
}
