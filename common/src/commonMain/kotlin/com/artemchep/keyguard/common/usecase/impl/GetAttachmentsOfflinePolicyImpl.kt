package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.model.AttachmentsOfflineAll
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflineAll
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflineMaxSize
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflinePolicy
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

class GetAttachmentsOfflinePolicyImpl(
    getAttachmentsOfflineAll: GetAttachmentsOfflineAll,
    getAttachmentsOfflineMaxSize: GetAttachmentsOfflineMaxSize,
) : GetAttachmentsOfflinePolicy {
    // A plain cold flow, as the settings it reads.
    private val flow = combine(
        getAttachmentsOfflineAll(),
        getAttachmentsOfflineMaxSize(),
        ::AttachmentsOfflineAll,
    ).distinctUntilChanged()

    override fun invoke() = flow
}
