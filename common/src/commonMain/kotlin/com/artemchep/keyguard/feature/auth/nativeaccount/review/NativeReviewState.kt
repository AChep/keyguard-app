package com.artemchep.keyguard.feature.auth.nativeaccount.review

import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeExcluded
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.provider.nativeaccount.save.NativeConflict
import org.jetbrains.compose.resources.StringResource

internal sealed interface NativeReviewState {
    data object Loading : NativeReviewState

    data object Syncing : NativeReviewState

    data object Saved : NativeReviewState

    data object Unavailable : NativeReviewState

    class Failed(
        val message: StringResource,
        val retry: () -> Unit,
    ) : NativeReviewState

    class Conflicts(
        val fields: List<NativeConflict>,
        val people: Map<Id, NativePerson>,
        val names: Map<Id, String>,
        val folders: Map<String, String> = emptyMap(),
        val refresh: () -> Unit,
        val dates: DateFormatter,
        val resolve: ((NativeConflict, Id) -> Unit)?,
        val title: String? = null,
        /** Null while a sync runs, or if no value is missing. */
        val onSyncNow: (() -> Unit)? = null,
        val syncResult: Boolean? = null,
        /** Position of the resolved field. A fresh list can focus its successor without revealing it. */
        val savedAt: Int? = null,
    ) : NativeReviewState

    data class Excluded(
        val changes: List<NativeExcluded>,
        val dates: DateFormatter,
        val expanded: Id?,
        val folders: Map<String, String> = emptyMap(),
        val values: Map<FieldPath, String> = emptyMap(),
        val loading: Boolean = false,
        val failure: Failed? = null,
        val toggle: (NativeExcluded) -> Unit,
    ) : NativeReviewState
}
