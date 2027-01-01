package com.artemchep.keyguard.apple.model

import com.artemchep.keyguard.feature.detail.DetailVersion
import com.artemchep.keyguard.feature.home.vault.model.Visibility
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Reveal decisions belong to one native presentation of one version of a detail. */
internal class DetailReveals(val version: DetailVersion?) {
    val isCurrent = { version?.isCurrent != false }
    private val revealed = MutableStateFlow<Set<String>>(emptySet())
    val ids = revealed.asStateFlow()

    fun register(
        id: String,
        visibility: Visibility,
        handlers: MutableMap<String, () -> Unit>,
    ): String {
        val actionId = "$id:reveal"
        handlers[actionId] = toggle@{
            if (!isCurrent()) return@toggle
            if (id in revealed.value) {
                visibility.transformUserEvent(false) {}
                revealed.value = emptySet()
            } else {
                visibility.transformUserEvent(true) { show ->
                    if (show && isCurrent()) revealed.update { it + id }
                }
            }
        }
        return actionId
    }
}
