package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.flatMap
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DNotification
import com.artemchep.keyguard.common.model.DNotificationChannel
import com.artemchep.keyguard.common.model.DNotificationId
import com.artemchep.keyguard.common.model.DNotificationKey
import com.artemchep.keyguard.common.service.authrequest.AuthRequestEvents
import com.artemchep.keyguard.common.service.notification.NotificationFingerprintRepository
import com.artemchep.keyguard.common.service.notification.NotificationRepository
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetAuthRequestById
import com.artemchep.keyguard.common.usecase.ShowNotification
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.feature.navigation.RouteDescriptor
import com.artemchep.keyguard.feature.navigation.toDeepLink
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.auth_request_notification_text
import com.artemchep.keyguard.res.auth_request_notification_title
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlin.time.Clock

/**
 * Tells the open screens about each change and keeps one system
 * notification per pending request, see [AuthRequestEvents].
 */
class AuthRequestEventsImpl(
    private val getAccounts: GetAccounts,
    private val getAuthRequestById: GetAuthRequestById,
    private val context: LeContext,
    private val showNotification: ShowNotification,
    private val notificationRepository: NotificationRepository,
    private val notificationFingerprintRepository: NotificationFingerprintRepository,
) : AuthRequestEvents {
    private val changesSink = MutableSharedFlow<AccountId>(
        extraBufferCapacity = CHANGES_BUFFER_CAPACITY,
    )

    override val changes: Flow<AccountId> = changesSink.asSharedFlow()

    override suspend fun onAuthRequest(
        accountId: AccountId,
        requestId: String,
    ) {
        changesSink.emit(accountId)

        val request = getAuthRequestById(accountId, requestId).bind()
        if (request.isAnswered || request.isExpired(Clock.System.now())) {
            return
        }

        val notification = DNotification(
            id = DNotificationId.AUTH_REQUEST,
            tag = requestId,
            title = textResource(Res.string.auth_request_notification_title, context),
            text = notificationText(accountId),
            channel = DNotificationChannel.AUTH_REQUESTS,
            url = RouteDescriptor.AuthRequest(
                accountId = accountId.id,
                requestId = requestId,
            ).toDeepLink(),
        )
        showNotification(notification)
            .attempt()
            .bind()
    }

    override suspend fun onAuthResponse(
        accountId: AccountId,
        requestId: String,
    ) {
        changesSink.emit(accountId)

        val key = DNotificationKey(
            id = DNotificationId.AUTH_REQUEST.value,
            tag = requestId,
        )
        notificationRepository.delete(key)
            .flatMap { notificationFingerprintRepository.delete(key) }
            .attempt()
            .bind()
    }

    private suspend fun notificationText(
        accountId: AccountId,
    ): String? {
        val email = getAccounts()
            .first()
            .firstOrNull { account -> account.id == accountId }
            ?.username
            ?: return null
        return textResource(Res.string.auth_request_notification_text, context, email)
    }
}

/** Absorbs a burst of events while a screen reloads its requests. */
private const val CHANGES_BUFFER_CAPACITY = 16
