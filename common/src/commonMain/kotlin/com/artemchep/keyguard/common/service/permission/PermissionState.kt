package com.artemchep.keyguard.common.service.permission

import com.artemchep.keyguard.platform.LeContext

sealed interface PermissionState {
    data object Granted : PermissionState

    data class Declined(
        val permission: Permission,
        val ask: (LeContext) -> Unit,
        val openSettings: (LeContext) -> Unit,
    ) : PermissionState
}
