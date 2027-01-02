package com.artemchep.keyguard.provider.nativeaccount.save

import com.artemchep.keyguard.feature.nativeaccount.body.BodyLayout
import com.artemchep.keyguard.feature.nativeaccount.body.FormatNames
import com.artemchep.keyguard.feature.nativeaccount.body.PathKind
import com.artemchep.keyguard.provider.nativeaccount.store.StoredWhat

/** Only known field families leave the reader. Discard element ids, alert types and unfamiliar paths. */
internal class NativeHistoryFields private constructor(
    val changed: Set<String>,
    val removed: Set<String>,
) {
    companion object {
        private val shared = BodyLayout.collectionItem(FormatNames.V1)
        private val view = BodyLayout.view(FormatNames.V1)

        fun of(
            what: StoredWhat,
            personal: Boolean,
        ): NativeHistoryFields {
            val layout = if (personal) view else shared
            val orders = mutableSetOf<String>()

            fun families(paths: List<String>) = paths.mapNotNullTo(mutableSetOf()) { path ->
                when (val part = layout.classify(path)) {
                    PathKind.Unknown -> ""

                    is PathKind.Part -> if (path.startsWith("/ignoredAlerts/")) "/ignoredAlerts" else path

                    is PathKind.Element -> part.list.pointer

                    is PathKind.Order -> {
                        orders += part.list.pointer
                        null
                    }
                }
            }

            val changed = families(what.set)
            val removed = families(what.del)
            // Removing an element often rewrites the order as well. Report that removal only once.
            changed += orders - removed
            return NativeHistoryFields(changed, removed)
        }
    }
}
