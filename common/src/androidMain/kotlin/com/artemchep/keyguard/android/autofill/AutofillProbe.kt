package com.artemchep.keyguard.android.autofill

import android.annotation.SuppressLint
import android.os.Build
import android.os.SystemClock
import android.service.autofill.FillRequest
import com.artemchep.keyguard.platform.util.isRelease
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * What the autofill service decided for one fill request, and how long it took.
 * Debug builds log it as one JSON line under [TAG]; the autofill-sites harness in
 * `integration/autofillSites/` reads it from logcat.
 */
internal class AutofillProbe(
    request: FillRequest,
) {
    companion object {
        const val TAG = "KeyguardAutofillProbe"

        /** Holds the answer back by [AutofillDebugSettings.fillDelayMs], in debug builds only. */
        suspend fun debugDelay() {
            val delayMs = AutofillDebugSettings.fillDelayMs
            if (!isRelease && delayMs > 0) {
                delay(delayMs)
            }
        }
    }

    private val requestId = request.id

    /** Wall clock, to line the request up with the system's own log. */
    private val receivedAt = System.currentTimeMillis()

    private val startedAt = SystemClock.elapsedRealtime()

    private var parsedAt: Long? = null

    private var vaultAt: Long? = null

    @SuppressLint("InlinedApi")
    private val compat = request.flags and FillRequest.FLAG_COMPATIBILITY_MODE_REQUEST != 0

    private val manual = request.flags and FillRequest.FLAG_MANUAL_REQUEST != 0

    private val inlineRequest = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        request.inlineSuggestionsRequest
    } else {
        null
    }

    var structure: AutofillStructure2? = null
        set(value) {
            field = value
            parsedAt = SystemClock.elapsedRealtime()
        }

    /** `open` or `locked`. */
    var vault: String? = null
        set(value) {
            field = value
            vaultAt = SystemClock.elapsedRealtime()
        }

    /** The number of matching items, when the vault is open. */
    var suggestions: Int? = null

    /** `datasets`, `unlock` or `select`. */
    var response: String? = null

    /** The item suggestions offered, without the manual selection entries. */
    var datasets: Int? = null

    /** The datasets that got an inline presentation, the manual selection ones included. */
    var inlineBuilt: Int = 0

    fun toJson(
        outcome: String,
        reason: String? = null,
    ): String = buildJsonObject {
        val now = SystemClock.elapsedRealtime()
        put("v", 2)
        put("event", "fill")
        put("requestId", requestId)
        put("outcome", outcome)
        reason?.let { put("reason", it) }
        put("compat", compat)
        put("manual", manual)
        put("inline", inlineRequest != null)
        put("receivedAt", receivedAt)
        parsedAt?.let { put("parseMs", it - startedAt) }
        vaultAt?.let { put("vaultMs", it - (parsedAt ?: startedAt)) }
        put("totalMs", now - startedAt)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            inlineRequest?.let {
                put("inlineMax", it.maxSuggestionCount)
                put("inlineSpecs", it.inlinePresentationSpecs.size)
                put("inlineBuilt", inlineBuilt)
            }
        }
        structure?.let { s ->
            put("app", s.applicationId)
            put("scheme", s.webScheme)
            put("domain", s.webDomain)
            s.webView?.let { put("webView", it) }
            putJsonArray("fields") {
                s.items.forEach { item ->
                    add(JsonPrimitive(item.hint.name))
                }
            }
        }
        vault?.let { put("vault", it) }
        suggestions?.let { put("suggestions", it) }
        response?.let { put("response", it) }
        datasets?.let { put("datasets", it) }
    }.toString()
}

/**
 * Switches the autofill-sites harness sets in debug builds, through
 * `AutofillSitesDebugReceiver` in the app's debug source set. Release builds never
 * read them.
 */
object AutofillDebugSettings {
    /** Holds each fill answer back by this long, to test how timing affects the keyboard. */
    @Volatile
    var fillDelayMs: Long = 0L
}
