package com.artemchep.keyguard.common.model

enum class DNotificationId(
    val value: Int,
) {
    AUTO(value = 0),
    WATCHTOWER(value = 1),
    KEYGUARD_DEVICES(value = 2),
    APP_UPDATE(value = 3),
    AUTH_REQUEST(value = 4),
}
