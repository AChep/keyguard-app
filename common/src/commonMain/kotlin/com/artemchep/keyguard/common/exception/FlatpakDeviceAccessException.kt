package com.artemchep.keyguard.common.exception

import com.artemchep.keyguard.feature.localization.TextHolder
import org.jetbrains.compose.resources.StringResource

internal class FlatpakDeviceAccessException(
    title: StringResource,
    message: String,
) : RuntimeException(message), Readable {
    override val title = TextHolder.Res(title)
    override val text = TextHolder.Value(message)
}
