package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.icon.IconPng
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserItemIcon

internal fun DSecret.browserIcon(include: Boolean?): BrowserItemIcon? {
    if (include != true) return null
    val predefined = customIcon?.takeUnless { it == KeePassIcon.Key }?.name
    val png = iconImage?.png?.takeIf(IconPng::isValid)
    return if (predefined == null && png == null) null else BrowserItemIcon(predefined, png)
}
