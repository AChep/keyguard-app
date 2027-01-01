package com.artemchep.keyguard.feature.home.vault.screen.content

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Launch
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PhoneIphone
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DWatchtowerAlertType
import com.artemchep.keyguard.common.model.LinkInfo
import com.artemchep.keyguard.common.model.LinkInfoAndroid
import com.artemchep.keyguard.common.model.LinkInfoExecute
import com.artemchep.keyguard.common.model.LinkInfoLaunch
import com.artemchep.keyguard.common.model.LinkInfoPlatform
import com.artemchep.keyguard.common.model.ignores
import com.artemchep.keyguard.common.model.titleH
import com.artemchep.keyguard.common.service.app.parser.AndroidAppFDroidParser
import com.artemchep.keyguard.common.service.app.parser.AndroidAppGooglePlayParser
import com.artemchep.keyguard.common.service.app.parser.IosAppAppStoreParser
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.util.PROTOCOL_ANDROID_APP
import com.artemchep.keyguard.common.util.PROTOCOL_IOS_APP
import com.artemchep.keyguard.core.store.bitwarden.message
import com.artemchep.keyguard.feature.barcodetype.BarcodeTypeRoute
import com.artemchep.keyguard.feature.dragout.model.DragOutSource
import com.artemchep.keyguard.feature.dragout.model.draggableUrl
import com.artemchep.keyguard.feature.environments.mounts.titleH
import com.artemchep.keyguard.feature.favicon.FaviconUrl
import com.artemchep.keyguard.feature.home.vault.component.UrlAppStoreListings
import com.artemchep.keyguard.feature.home.vault.model.VaultUriIcon
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.screen.verify
import com.artemchep.keyguard.feature.justdeleteme.directory.JustDeleteMeServiceViewDialogRoute
import com.artemchep.keyguard.feature.justgetdata.directory.JustGetMyDataViewDialogRoute
import com.artemchep.keyguard.feature.largetype.LargeTypeRoute
import com.artemchep.keyguard.feature.loading.getErrorReadableMessage
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.send.action.createShareAction
import com.artemchep.keyguard.feature.websiteleak.WebsiteLeakRoute
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.colorizePassword
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.FaviconIcon
import com.artemchep.keyguard.ui.icons.IconBoxContainer
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import io.ktor.http.Url
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.launchIn
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private suspend fun RememberStateFlowScope.createUriItem(
    context: CipherContentContext,
    isCurrent: () -> Boolean,
    holder: Holder,
    id: String,
    cipher: DSecret,
): VaultViewItem.Uri {
    val services = context.services
    val display = context.display
    val accountId = context.account.accountId()
    suspend fun menu(
        uri: String,
        info: List<LinkInfo>,
        canEdit: Boolean,
    ) = createUriItemContextItems(
        services = services,
        canEdit = canEdit,
        uri = uri,
        info = info,
        cipherId = cipher.id,
        copy = context.copy,
    ).verify { block -> if (isCurrent()) block() }

    val overrides = holder
        .overrides
        .map { data ->
            val title = data.override.name
            data.contentOrException.fold(
                ifLeft = { e ->
                    val parsedMessage = getErrorReadableMessage(
                        e,
                        translator = this,
                    )
                    val dropdown = buildContextItems {
                        this += ContextItem.Custom {
                            Column(
                                modifier = Modifier
                                    .padding(
                                        horizontal = Dimens.horizontalPadding,
                                        vertical = 8.dp,
                                    ),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                )
                                Spacer(
                                    modifier = Modifier
                                        .height(12.dp),
                                )
                                Text(
                                    text = stringResource(Res.string.error_failed_format_placeholder),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    text = parsedMessage.title,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = LocalContentColor.current
                                        .combineAlpha(MediumEmphasisAlpha),
                                )
                            }
                        }
                    }
                    VaultViewItem.Uri.Override(
                        title = title,
                        text = parsedMessage.title,
                        error = true,
                        dropdown = dropdown,
                    )
                },
                ifRight = { content ->
                    VaultViewItem.Uri.Override(
                        title = title,
                        text = content.uri,
                        error = false,
                        dropdown = menu(content.uri, content.info, canEdit = false),
                    )
                },
            )
        }

    val uri = holder.uri

    val matchTypeTitle = holder.uri.match
        ?.titleH()
        ?.let {
            translate(it)
        }

    val dropdown = menu(uri.uri, holder.info, canEdit = context.vault?.canEdit == true)

    // A store icon is both an app icon and a download from a website.
    val storeIcons = display.appIcons && display.websiteIcons
    val platformMarker = holder.info
        .firstOrNull { it is LinkInfoPlatform } as LinkInfoPlatform?
    when (platformMarker) {
        is LinkInfoPlatform.Android -> {
            val androidMarker = holder.info
                .firstOrNull { it is LinkInfoAndroid } as LinkInfoAndroid?
            when (androidMarker) {
                is LinkInfoAndroid.Installed -> {
                    return VaultViewItem.Uri(
                        id = id,
                        icon = {
                            Image(
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(CircleShape),
                                painter = androidMarker.icon,
                                contentDescription = null,
                            )
                        },
                        title = AnnotatedString(androidMarker.label),
                        iconSource = VaultUriIcon.AndroidApp(platformMarker.packageName, storeIcons),
                        matchTypeTitle = matchTypeTitle,
                        dropdown = dropdown,
                        overrides = overrides,
                    )
                }

                else -> {
                    return VaultViewItem.Uri(
                        id = id,
                        icon = {
                            Icon(
                                imageVector = Icons.Outlined.Android,
                                contentDescription = null,
                            )
                        },
                        title = AnnotatedString(platformMarker.packageName),
                        iconSource = VaultUriIcon.AndroidApp(platformMarker.packageName, storeIcons),
                        matchTypeTitle = matchTypeTitle,
                        dropdown = dropdown,
                        overrides = overrides,
                    )
                }
            }
        }

        is LinkInfoPlatform.IOS -> {
            return VaultViewItem.Uri(
                id = id,
                icon = {
                    Icon(
                        imageVector = Icons.Outlined.PhoneIphone,
                        contentDescription = null,
                    )
                },
                title = AnnotatedString(platformMarker.bundleId),
                iconSource = VaultUriIcon.IosApp(platformMarker.bundleId, storeIcons),
                matchTypeTitle = matchTypeTitle,
                dropdown = dropdown,
                overrides = overrides,
            )
        }

        is LinkInfoPlatform.Web -> {
            val url = platformMarker.url.toString()

            val isUnsecure = services.cipherUnsecureUrlCheck(holder.uri.uri) &&
                    !cipher.ignores(DWatchtowerAlertType.UNSECURE_WEBSITE)
            val faviconUrl = FaviconUrl(
                serverId = accountId,
                url = url,
            ).takeIf { display.websiteIcons }
            val warningTitle = translate(Res.string.uri_unsecure)
                .takeIf { isUnsecure }
            return VaultViewItem.Uri(
                id = id,
                icon = {
                    FaviconIcon(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape),
                        imageModel = { faviconUrl },
                    )
                },
                title = urlTitle(url, platformMarker.url.host, display.disabledContentColor),
                warningTitle = warningTitle,
                iconSource = VaultUriIcon.Website(FaviconUrl(serverId = accountId, url = url), display.websiteIcons),
                matchTypeTitle = matchTypeTitle,
                dropdown = dropdown,
                overrides = overrides,
                drag = draggableUrl(platformMarker.url, holder.uri.match)
                    ?.let { url ->
                        DragOutSource.url(
                            scope = context.dragScope,
                            url = url,
                            canStart = isCurrent,
                            onError = ::message,
                        )
                    },
            )
        }

        else -> {
            val canLuanch = holder.info
                .firstNotNullOfOrNull { it as? LinkInfoLaunch.Allow }
            val canExecute = holder.info
                .firstNotNullOfOrNull { it as? LinkInfoExecute.Allow }
            return VaultViewItem.Uri(
                id = id,
                icon = {
                    if (canLuanch != null && canLuanch.apps.size == 1) {
                        val icon = canLuanch.apps.first().icon
                        if (icon != null) {
                            IconBoxContainer(
                                main = {
                                    Image(
                                        modifier = Modifier
                                            .size(24.dp)
                                            .clip(CircleShape),
                                        painter = icon,
                                        contentDescription = null,
                                    )
                                },
                                secondary = {
                                    Icon(
                                        imageVector = Icons.Outlined.Link,
                                        contentDescription = null,
                                    )
                                },
                            )
                        } else if (canExecute != null) {
                            Icon(
                                imageVector = Icons.Outlined.Terminal,
                                contentDescription = null,
                            )
                        } else {
                            Icon(Icons.Outlined.Link, null)
                        }
                    } else if (canExecute != null) {
                        Icon(
                            imageVector = Icons.Outlined.Terminal,
                            contentDescription = null,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Link,
                            contentDescription = null,
                        )
                    }
                },
                colorize = uri.match == DSecret.Uri.MatchType.RegularExpression,
                title = when (uri.match) {
                    DSecret.Uri.MatchType.RegularExpression -> {
                        colorizePassword(uri.uri, display.contentColor)
                    }

                    else -> {
                        kotlin.runCatching {
                            urlTitle(uri.uri, Url(uri.uri).host, display.disabledContentColor)
                        }.getOrElse {
                            AnnotatedString(uri.uri)
                        }
                    }
                },
                matchTypeTitle = matchTypeTitle,
                dropdown = dropdown,
                overrides = overrides,
            )
        }
    }
}

/** The [url] with everything around its [host] dimmed. */
internal fun urlTitle(
    url: String,
    host: String,
    dimmed: Color,
) = buildAnnotatedString {
    append(url)
    val hostIndex = url.indexOf(host)
    if (hostIndex != -1) {
        val style = SpanStyle(color = dimmed)
        addStyle(style, start = 0, end = hostIndex)
        addStyle(style, start = hostIndex + host.length, end = url.length)
    }
}

private suspend fun RememberStateFlowScope.createUriItemContextItems(
    services: CipherContentServices,
    canEdit: Boolean,
    uri: String,
    info: List<LinkInfo>,
    cipherId: String,
    copy: CopyText,
): List<ContextItem> {
    val platformMarker = info
        .firstOrNull { it is LinkInfoPlatform } as LinkInfoPlatform?
    when (platformMarker) {
        is LinkInfoPlatform.Android -> {
            val androidMarker = info
                .firstOrNull { it is LinkInfoAndroid } as LinkInfoAndroid?
            when (androidMarker) {
                is LinkInfoAndroid.Installed -> {
                    val dropdown = buildContextItems {
                        section {
                            this += copy.FlatItemAction(
                                id = "cipher.uri.android.copyPackageName",
                                title = Res.string.copy_package_name.wrap(),
                                value = platformMarker.packageName,
                            )
                        }
                        section {
                            this += FlatItemAction(
                                id = "cipher.uri.android.launchApp",
                                leading = {
                                    Image(
                                        modifier = Modifier
                                            .size(24.dp)
                                            .clip(CircleShape),
                                        painter = androidMarker.icon,
                                        contentDescription = null,
                                    )
                                },
                                title = Res.string.uri_action_launch_app_title.wrap(),
                                trailing = {
                                    ChevronIcon()
                                },
                                onClick = {
                                    val intent =
                                        NavigationIntent.NavigateToApp(platformMarker.packageName)
                                    navigate(intent)
                                },
                            )
                            this += createUriContextAppStoreListingAndroid(
                                androidAppGooglePlayParser = services.androidAppGooglePlayParser,
                                androidAppFDroidParser = services.androidAppFDroidParser,
                                platformMarker = platformMarker,
                            )
                        }
                        section {
                            this += BarcodeTypeRoute.showInBarcodeTypeActionOrNull(
                                translator = this@createUriItemContextItems,
                                data = platformMarker.playStoreUrl,
                                disallowFormatSelection = true,
                                navigate = ::navigate,
                            )
                            this += createShareAction(
                                translator = this@createUriItemContextItems,
                                text = platformMarker.playStoreUrl,
                                navigate = ::navigate,
                            )
                        }
                    }
                    return dropdown
                }

                else -> {
                    val dropdown = buildContextItems {
                        section {
                            this += copy.FlatItemAction(
                                id = "cipher.uri.android.copyPackageName",
                                title = Res.string.copy_package_name.wrap(),
                                value = platformMarker.packageName,
                            )
                        }
                        section {
                            this += createUriContextAppStoreListingAndroid(
                                androidAppGooglePlayParser = services.androidAppGooglePlayParser,
                                androidAppFDroidParser = services.androidAppFDroidParser,
                                platformMarker = platformMarker,
                            )
                        }
                        section {
                            this += BarcodeTypeRoute.showInBarcodeTypeActionOrNull(
                                translator = this@createUriItemContextItems,
                                data = platformMarker.playStoreUrl,
                                disallowFormatSelection = true,
                                navigate = ::navigate,
                            )
                            this += createShareAction(
                                translator = this@createUriItemContextItems,
                                text = platformMarker.playStoreUrl,
                                navigate = ::navigate,
                            )
                        }
                    }
                    return dropdown
                }
            }
        }

        is LinkInfoPlatform.IOS -> {
            val dropdown = buildContextItems {
                section {
                    this += copy.FlatItemAction(
                        id = "cipher.uri.ios.copyBundleId",
                        title = Res.string.copy_bundle_id.wrap(),
                        value = platformMarker.bundleId,
                    )
                }
                section {
                    this += createUriContextAppStoreListingIOS(
                        iosAppAppStoreParser = services.iosAppAppStoreParser,
                        platformMarker = platformMarker,
                    )
                }
            }
            return dropdown
        }

        is LinkInfoPlatform.Web -> {
            val url = platformMarker.url.toString()

            val actions = info.filterIsInstance<WebsiteActions>().firstOrNull()
            val isJustDeleteMe = actions?.deleteMe
            val isJustGetMyData = actions?.getMyData
            val isUnsecure = services.cipherUnsecureUrlCheck(uri)
            val dropdown = buildContextItems {
                section {
                    this += copy.FlatItemAction(
                        id = "cipher.uri.web.copyUrl",
                        title = Res.string.copy_url.wrap(),
                        value = url,
                    )
                }
                section {
                    this += FlatItemAction(
                        id = "cipher.uri.web.launchBrowser",
                        icon = Icons.AutoMirrored.Outlined.Launch,
                        title = Res.string.uri_action_launch_browser_title.wrap(),
                        text = TextHolder.Value(url),
                        trailing = {
                            ChevronIcon()
                        },
                        onClick = {
                            val intent = NavigationIntent.NavigateToBrowser(url)
                            navigate(intent)
                        },
                    )
                    if (
                        url.removeSuffix("/") !=
                        platformMarker.frontPageUrl.toString().removeSuffix("/")
                    ) {
                        val launchUrl = platformMarker.frontPageUrl.toString()
                        this += FlatItemAction(
                            id = "cipher.uri.web.launchBrowserMainPage",
                            icon = Icons.AutoMirrored.Outlined.Launch,
                            title = Res.string.uri_action_launch_browser_main_page_title.wrap(),
                            text = TextHolder.Value(launchUrl),
                            trailing = {
                                ChevronIcon()
                            },
                            onClick = {
                                val intent = NavigationIntent.NavigateToBrowser(launchUrl)
                                navigate(intent)
                            },
                        )
                    }
                }
                if (isUnsecure && canEdit) {
                    section {
                        this += FlatItemAction(
                            id = "cipher.uri.web.autofixUnsecure",
                            icon = Icons.Outlined.AutoAwesome,
                            title = Res.string.uri_action_autofix_unsecure_title.wrap(),
                            text = Res.string.uri_action_autofix_unsecure_text.wrap(),
                            onClick = {
                                val ff = mapOf(
                                    cipherId to setOf(uri),
                                )
                                services.cipherUnsecureUrlAutoFix(ff)
                                    .launchIn(appScope)
                            },
                        )
                    }
                }
                section {
                    this += BarcodeTypeRoute.showInBarcodeTypeActionOrNull(
                        translator = this@createUriItemContextItems,
                        data = uri,
                        disallowFormatSelection = true,
                        navigate = ::navigate,
                    )
                    this += createShareAction(
                        translator = this@createUriItemContextItems,
                        text = uri,
                        navigate = ::navigate,
                    )
                }
                section {
                    this += WebsiteLeakRoute.checkBreachesWebsiteActionOrNull(
                        translator = this@createUriItemContextItems,
                        host = platformMarker.url.host,
                        navigate = ::navigate,
                    )
                    if (isJustGetMyData != null) {
                        this += JustGetMyDataViewDialogRoute.actionOrNull(
                            translator = this@createUriItemContextItems,
                            justGetMyData = isJustGetMyData,
                            navigate = ::navigate,
                        )
                    }
                    if (isJustDeleteMe != null) {
                        this += JustDeleteMeServiceViewDialogRoute.actionOrNull(
                            translator = this@createUriItemContextItems,
                            justDeleteMe = isJustDeleteMe,
                            navigate = ::navigate,
                        )
                    }
                }
            }
            return dropdown
        }

        else -> {
            val canLuanch = info
                .firstNotNullOfOrNull { it as? LinkInfoLaunch.Allow }
            val canExecute = info
                .firstNotNullOfOrNull { it as? LinkInfoExecute.Allow }
            val dropdown = buildContextItems {
                section {
                    this += copy.FlatItemAction(
                        id = "cipher.uri.other.copy",
                        title = Res.string.copy.wrap(),
                        value = uri,
                    )
                }
                section {
                    if (canExecute != null) {
                        this += FlatItemAction(
                            id = "cipher.uri.other.execute",
                            icon = Icons.Outlined.Terminal,
                            title = Res.string.execute_command.wrap(),
                            trailing = {
                                ChevronIcon()
                            },
                            onClick = {
                                services.executeCommand(canExecute.command)
                                    .launchIn(appScope)
                            },
                        )
                    }
                    if (canLuanch != null) {
                        if (canLuanch.apps.size > 1) {
                            this += FlatItemAction(
                                id = "cipher.uri.other.launchInChooser",
                                icon = Icons.AutoMirrored.Outlined.Launch,
                                title = Res.string.uri_action_launch_in_smth_title.wrap(),
                                trailing = {
                                    ChevronIcon()
                                },
                                onClick = {
                                    val intent = NavigationIntent.NavigateToBrowser(uri)
                                    navigate(intent)
                                },
                            )
                        } else {
                            val icon = canLuanch.apps.first().icon
                            this += FlatItemAction(
                                id = "cipher.uri.other.launchInApp",
                                leading = {
                                    if (icon != null) {
                                        Image(
                                            modifier = Modifier
                                                .size(24.dp)
                                                .clip(CircleShape),
                                            painter = icon,
                                            contentDescription = null,
                                        )
                                    } else {
                                        Icon(Icons.AutoMirrored.Outlined.Launch, null)
                                    }
                                },
                                title = translate(
                                    Res.string.uri_action_launch_in_app_title,
                                    canLuanch.apps.first().label,
                                ).let(TextHolder::Value),
                                trailing = {
                                    ChevronIcon()
                                },
                                onClick = {
                                    val intent = NavigationIntent.NavigateToBrowser(uri)
                                    navigate(intent)
                                },
                            )
                        }
                    }
                }
                section {
                    this += createTextShareActions(uri)
                }
            }
            return dropdown
        }
    }
}

/** Shows the [text] in large type or as a QR code, or shares it. */
internal suspend fun RememberStateFlowScope.createTextShareActions(
    text: String,
): List<ContextItem> = buildContextItems {
    this += LargeTypeRoute.showInLargeTypeActionOrNull(
        translator = this@createTextShareActions,
        text = text,
        colorize = true,
        navigate = ::navigate,
    )
    this += LargeTypeRoute.showInLargeTypeActionAndLockOrNull(
        translator = this@createTextShareActions,
        text = text,
        colorize = true,
        navigate = ::navigate,
    )
    this += BarcodeTypeRoute.showInBarcodeTypeActionOrNull(
        translator = this@createTextShareActions,
        data = text,
        disallowFormatSelection = true,
        navigate = ::navigate,
    )
    this += createShareAction(
        translator = this@createTextShareActions,
        text = text,
        navigate = ::navigate,
    )
}

private fun RememberStateFlowScope.createUriContextAppStoreListingAndroid(
    androidAppGooglePlayParser: AndroidAppGooglePlayParser,
    androidAppFDroidParser: AndroidAppFDroidParser,
    platformMarker: LinkInfoPlatform.Android,
): ContextItem {
    val androidGooglePlayStoreListingFlow = flow {
        val info = androidAppGooglePlayParser(platformMarker.packageName)
            .attempt()
            .bind()
        emit(info)
    }
    val androidFDroidStoreListingFlow = flow {
        val infoEither = androidAppFDroidParser(platformMarker.packageName)
            .attempt()
            .bind()
        emit(infoEither)
    }
    val listings = listOf(
        VaultViewItem.Uri.AppStoreListing(
            store = "Google Play",
            state = androidGooglePlayStoreListingFlow,
            onClick = {
                val intent =
                    NavigationIntent.NavigateToBrowser(platformMarker.playStoreUrl)
                navigate(intent)
            },
        ),
        VaultViewItem.Uri.AppStoreListing(
            store = "F-Droid",
            state = androidFDroidStoreListingFlow,
            onClick = {
                val intent =
                    NavigationIntent.NavigateToBrowser(platformMarker.fDroidUrl)
                navigate(intent)
            },
        ),
    )
    return ContextItem.Custom {
        UrlAppStoreListings(
            modifier = Modifier
                .fillMaxWidth(),
            listings = listings,
        )
    }
}

private fun RememberStateFlowScope.createUriContextAppStoreListingIOS(
    iosAppAppStoreParser: IosAppAppStoreParser,
    platformMarker: LinkInfoPlatform.IOS,
): ContextItem {
    val iosAppStoreListingFlow = flow {
        val info = iosAppAppStoreParser(platformMarker.bundleId)
            .attempt()
            .bind()
        emit(info)
    }
    val listings = listOf(
        VaultViewItem.Uri.AppStoreListing(
            store = "App Store",
            state = iosAppStoreListingFlow,
            onClick = {
                // Do nothing
            },
        ),
    )
    return ContextItem.Custom {
        UrlAppStoreListings(
            modifier = Modifier
                .fillMaxWidth(),
            listings = listings,
        )
    }
}

/** The apps of [cipher], then its websites, each under their own section. */
internal fun RememberStateFlowScope.cipherUriItems(
    context: CipherContentContext,
    cipher: DSecret,
    websites: CipherWebsites,
) = flow<VaultViewItem> {
    val isCurrent = { websites.isCurrent() && context.live.isCurrent() }
    suspend fun emitGroup(
        id: String,
        one: StringResource,
        many: StringResource,
        holders: List<Holder>,
        count: Int,
        status: VaultViewItem.Status?,
    ) {
        if (holders.isEmpty() && status == null) return
        emit(createSection(context.display.id(id), count, one, many))
        val keys = holders.detailElementKeys { it.uri.elementId }
        holders.forEachIndexed { index, holder ->
            val item = createUriItem(
                context = context,
                isCurrent = isCurrent,
                holder = holder,
                id = context.display.id("$id." + keys[index]),
                cipher = cipher,
            )
            emit(item)
        }
        if (status != null) emit(status)
    }

    val apps = websites.holders.filter { holder ->
        holder.info.any { it is LinkInfoPlatform.Android || it is LinkInfoPlatform.IOS }
    }
    val uris = websites.holders.filter { holder ->
        holder.info.any { it is LinkInfoPlatform.Web || it is LinkInfoPlatform.Other }
    }
    val status = uriStatus(context, websites)
    // Use the stored schemes until resolution identifies each platform.
    // A protected override can hide a command while its URI stays visible.
    val appCount = if (websites.holders.isEmpty()) cipher.countLinkedApps() else apps.size
    val uriCount = if (status == null) uris.size else cipher.uris.size - appCount
    val appsOnly = uriCount == 0
    emitGroup(
        id = "link.app",
        one = Res.string.linked_app,
        many = Res.string.linked_apps,
        holders = apps,
        count = appCount,
        status = if (appsOnly) status else null,
    )
    emitGroup(
        id = "link.website",
        one = Res.string.linked_uri,
        many = Res.string.linked_uris,
        holders = uris,
        count = uriCount,
        status = if (appsOnly) null else status,
    )
}

private fun DSecret.countLinkedApps() = uris.count {
    it.uri.startsWith(PROTOCOL_ANDROID_APP, ignoreCase = true) ||
            it.uri.startsWith(PROTOCOL_IOS_APP, ignoreCase = true)
}

private suspend fun RememberStateFlowScope.uriStatus(
    context: CipherContentContext,
    websites: CipherWebsites,
): VaultViewItem.Status? {
    val verify = context.secrecy.verify
    return when {
        websites.pending -> VaultViewItem.Status(
            id = context.display.id("link.pending"),
            text = translate(Res.string.loading),
        )

        websites.retry != null -> VaultViewItem.Status(
            id = context.display.id("link.retry"),
            text = translate(Res.string.vault_view_uri_load_failed_title),
            error = true,
            action = VaultViewItem.Status.Action(
                title = translate(Res.string.retry),
                onClick = websites.retry,
            ),
        )

        websites.withheld && !context.secrecy.hasCanNotSeePassword && verify != null -> VaultViewItem.Status(
            id = context.display.id("link.reveal"),
            text = translate(Res.string.vault_view_protected_uris_title),
            action = VaultViewItem.Status.Action(
                title = translate(Res.string.vault_view_reveal_protected_uris_action),
                onClick = { verify {} },
            ),
        )

        else -> null
    }
}
