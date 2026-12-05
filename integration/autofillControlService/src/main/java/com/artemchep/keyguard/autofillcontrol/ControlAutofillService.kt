package com.artemchep.keyguard.autofillcontrol

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.assist.AssistStructure
import android.content.Intent
import android.os.CancellationSignal
import android.os.SystemClock
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.Field
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.InlinePresentation
import android.service.autofill.Presentations
import android.service.autofill.SaveCallback
import android.service.autofill.SaveRequest
import android.text.InputType
import android.util.Log
import android.view.View
import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import android.widget.RemoteViews
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.v1.InlineSuggestionUi
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/**
 * A control for the autofill-sites harness: answers every fill request at once with one
 * fixed login and one inline suggestion, and nothing else. If the keyboard misses its
 * suggestion as often as Keyguard's, the cause is not Keyguard.
 *
 * It fills the login the harness expects on its own page (`local-login`), and logs the
 * same JSON line as Keyguard's debug probe, so the harness reads both alike.
 */
class ControlAutofillService : AutofillService() {
    companion object {
        private const val PROBE_TAG = "KeyguardAutofillProbe"
        private const val SITE_ID = "local-login"
        private const val TITLE = "Control"
    }

    private val username = "kg-$SITE_ID@example.test"

    // The harness's fixed password for the site, see integration/autofillSites/harness/sites.py.
    private val password = kotlin.run {
        val digest = MessageDigest.getInstance("SHA-256").digest(SITE_ID.toByteArray())
        val hex = digest.joinToString(separator = "") { "%02x".format(it) }
        "Kg-${hex.take(10)}!"
    }

    override fun onFillRequest(
        request: FillRequest,
        cancellationSignal: CancellationSignal,
        callback: FillCallback,
    ) {
        val receivedAt = System.currentTimeMillis()
        val startedAt = SystemClock.elapsedRealtime()
        val context = request.fillContexts.last()
        val fields = findLoginFields(context.structure, context.focusedId)
        val probe = JSONObject()
            .put("v", 2)
            .put("event", "fill")
            .put("service", "control")
            .put("requestId", request.id)
            .put("inline", request.inlineSuggestionsRequest != null)
            .put("receivedAt", receivedAt)
        if (fields == null) {
            callback.onSuccess(null)
            Log.d(PROBE_TAG, probe.put("outcome", "abort").put("reason", "Nothing to autofill.").toString())
            return
        }

        val inline = buildInlinePresentation(request)
        val presentations = Presentations.Builder()
            .setMenuPresentation(
                RemoteViews(packageName, android.R.layout.simple_list_item_1).apply {
                    setTextViewText(android.R.id.text1, TITLE)
                },
            )
            .apply { inline?.let(::setInlinePresentation) }
            .build()
        val dataset = Dataset.Builder(presentations)
            .apply {
                fields.username?.let { setField(it, field(username)) }
                fields.password?.let { setField(it, field(password)) }
            }
            .build()
        callback.onSuccess(FillResponse.Builder().addDataset(dataset).build())

        val hints = JSONArray().apply {
            fields.username?.let { put("USERNAME") }
            fields.password?.let { put("PASSWORD") }
        }
        probe
            .put("outcome", "response")
            .put("totalMs", SystemClock.elapsedRealtime() - startedAt)
            .put("inlineBuilt", if (inline != null) 1 else 0)
            .put("app", context.structure.activityComponent.packageName)
            .put("domain", fields.webDomain)
            .put("fields", hints)
            .put("vault", "open")
            .put("suggestions", 1)
            .put("response", "datasets")
            .put("datasets", 1)
        request.inlineSuggestionsRequest?.let {
            probe.put("inlineMax", it.maxSuggestionCount).put("inlineSpecs", it.inlinePresentationSpecs.size)
        }
        Log.d(PROBE_TAG, probe.toString())
    }

    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) {
        callback.onSuccess()
    }

    private fun field(value: String) = Field.Builder()
        .setValue(AutofillValue.forText(value))
        .build()

    @SuppressLint("RestrictedApi")
    private fun buildInlinePresentation(request: FillRequest): InlinePresentation? {
        val spec = request.inlineSuggestionsRequest
            ?.inlinePresentationSpecs
            ?.firstOrNull()
            ?: return null
        if (!UiVersions.getVersions(spec.style).contains(UiVersions.INLINE_UI_VERSION_1)) {
            return null
        }
        val attribution = PendingIntent.getBroadcast(
            this,
            0,
            Intent().setPackage(packageName),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val slice = InlineSuggestionUi.newContentBuilder(attribution)
            .setTitle(TITLE)
            .setSubtitle(username)
            .build()
            .slice
        return InlinePresentation(slice, spec, false)
    }

    private class LoginFields(
        val username: AutofillId?,
        val password: AutofillId?,
        val webDomain: String?,
    )

    /** The focused text field as the username, unless it is the password, and the first password field. */
    private fun findLoginFields(structure: AssistStructure, focused: AutofillId?): LoginFields? {
        var password: AutofillId? = null
        var focusedIsText = false
        var webDomain: String? = null
        fun visit(node: AssistStructure.ViewNode) {
            node.webDomain?.takeIf { it.isNotBlank() }?.let { webDomain = it }
            val id = node.autofillId
            if (id != null && node.autofillType == View.AUTOFILL_TYPE_TEXT) {
                if (isPassword(node)) {
                    if (password == null) password = id
                } else if (id == focused) {
                    focusedIsText = true
                }
            }
            for (i in 0 until node.childCount) {
                visit(node.getChildAt(i))
            }
        }
        for (i in 0 until structure.windowNodeCount) {
            visit(structure.getWindowNodeAt(i).rootViewNode)
        }
        val username = focused.takeIf { focusedIsText }
        if (username == null && password == null) {
            return null
        }
        return LoginFields(username = username, password = password, webDomain = webDomain)
    }

    private fun isPassword(node: AssistStructure.ViewNode): Boolean {
        val htmlType = node.htmlInfo
            ?.attributes
            ?.firstOrNull { it.first == "type" }
            ?.second
        if (htmlType.equals("password", ignoreCase = true)) {
            return true
        }
        val variation = node.inputType and InputType.TYPE_MASK_VARIATION
        return node.inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
            (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
    }
}
