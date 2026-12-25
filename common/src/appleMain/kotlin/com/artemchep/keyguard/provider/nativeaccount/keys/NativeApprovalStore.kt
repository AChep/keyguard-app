package com.artemchep.keyguard.provider.nativeaccount.keys

import com.artemchep.keyguard.platform.LeContext

actual fun nativeApprovalStore(context: LeContext): NativeApprovalStore = NativeApprovalStore.None
