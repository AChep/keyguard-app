package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApproval
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeSigningAction
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_change_review_required_text

/** What the host reads before they approve [action], which [run] signs: the [title], and [sentences] below it. */
internal class NativeChangeReview(
    val title: String,
    val sentences: List<String>,
    val action: NativeSigningAction,
    val run: (NativeApproval) -> IO<NativeHostAnswer>,
)

/**
 * Shows what [review] gives, then asks for approval and signs it. Where the plan changed in
 * between, nothing was signed: a new review shows, and says so. A null [review] has told why
 * there is none, and ends it.
 */
internal suspend fun RememberStateFlowScope.reviewNativeChange(
    actions: NativeAccountActions,
    vector: ImageVector,
    review: suspend () -> NativeChangeReview?,
) {
    var changed = false
    do {
        val shown = review() ?: return
        val text = listOfNotNull(translate(Res.string.native_change_review_required_text).takeIf { changed })
            .plus(shown.sentences)
            .joinToString(separator = "\n\n")
            .ifEmpty { null }
        val result = reviewNativeRemoval(
            actions = actions,
            action = shown.action,
            vector = vector,
            title = shown.title,
            message = text,
            run = shown.run,
        ) ?: return
        changed = result.getOrNull() == NativeHostAnswer.PlanChanged
        if (!changed) showAnswer(result)
    } while (changed)
}
