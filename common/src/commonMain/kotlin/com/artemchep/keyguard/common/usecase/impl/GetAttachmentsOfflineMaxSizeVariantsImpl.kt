package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.model.AttachmentsOfflineMaxSize
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflineMaxSizeVariants
import kotlinx.coroutines.flow.flowOf

class GetAttachmentsOfflineMaxSizeVariantsImpl : GetAttachmentsOfflineMaxSizeVariants {
    private val sharedFlow = flowOf(AttachmentsOfflineMaxSize.variants)

    override fun invoke() = sharedFlow
}
