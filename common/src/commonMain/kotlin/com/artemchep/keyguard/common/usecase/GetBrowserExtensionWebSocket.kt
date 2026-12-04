package com.artemchep.keyguard.common.usecase

import kotlinx.coroutines.flow.Flow

/** Whether the user lets browser extensions reach the app over WebSocket. */
interface GetBrowserExtensionWebSocket : () -> Flow<Boolean>
