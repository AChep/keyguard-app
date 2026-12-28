package com.artemchep.keyguard.feature.auth.bitwarden

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActionScope
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Login
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.PhonelinkLock
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.autofill.contentType
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.common.model.fold
import com.artemchep.keyguard.common.model.getShapeState
import com.artemchep.keyguard.feature.auth.bitwarden.sso.BitwardenSsoRoute
import com.artemchep.keyguard.feature.auth.bitwarden.twofactor.BitwardenLoginTwofaRouteFactory
import com.artemchep.keyguard.feature.auth.certificate.ClientCertificateField
import com.artemchep.keyguard.feature.editor.ui.asFlatAction
import com.artemchep.keyguard.feature.filepicker.FilePickerEffect
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.RouteForResult
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.permissions.LocalNetworkPermissionNote
import com.artemchep.keyguard.feature.permissions.rememberLocalNetworkPermission
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.BiFlatTextField
import com.artemchep.keyguard.ui.CollectedEffect
import com.artemchep.keyguard.ui.ConcealedFlatTextField
import com.artemchep.keyguard.ui.DefaultFab
import com.artemchep.keyguard.ui.DropdownMenuItemFlat
import com.artemchep.keyguard.ui.EmailFlatTextField
import com.artemchep.keyguard.ui.ExpandedIfNotEmpty
import com.artemchep.keyguard.ui.FabState
import com.artemchep.keyguard.ui.FakeFlatTextField
import com.artemchep.keyguard.ui.FlatSimpleNote
import com.artemchep.keyguard.ui.KeyguardDropdownMenu
import com.artemchep.keyguard.ui.KeyguardLoadingIndicator
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.OptionsButton
import com.artemchep.keyguard.ui.PasswordFlatTextField
import com.artemchep.keyguard.ui.ScaffoldColumn
import com.artemchep.keyguard.ui.SimpleNote
import com.artemchep.keyguard.ui.UrlFlatTextField
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.icons.KeyguardOrganization
import com.artemchep.keyguard.ui.icons.KeyguardWebsite
import com.artemchep.keyguard.ui.skeleton.SkeletonText
import com.artemchep.keyguard.ui.skeleton.SkeletonTextField
import com.artemchep.keyguard.ui.tabs.SegmentedButtonGroup
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import com.artemchep.keyguard.ui.util.HorizontalDivider
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.currentKoinScope
import kotlin.collections.firstOrNull

@Composable
fun BitwardenLoginScreen(
    transmitter: RouteResultTransmitter<Unit>,
    args: BitwardenLoginRoute.Args,
) {
    val state = produceBitwardenLoginScreenState(
        args = args,
    )
    state.fold(
        ifLoading = {
            LoginContentSkeleton()
        },
        ifOk = { okState ->
            BitwardenLoginScreen(
                transmitter = transmitter,
                state = okState,
            )
        },
    )
}

@Composable
fun BitwardenLoginScreen(
    transmitter: RouteResultTransmitter<Unit>,
    state: LoginState,
) {
    val controller by rememberUpdatedState(LocalNavigationController.current)
    val bitwardenLoginTwofaRouteFactory = currentKoinScope().get<BitwardenLoginTwofaRouteFactory>()
    com.artemchep.keyguard.feature.editor.ui.EditorDialog(state.editor)
    CollectedEffect(state.effects.onSuccessFlow) {
        // Notify that we have successfully logged in, and that
        // the caller can now decide what to do.
        transmitter.invoke(Unit)
    }
    // The login continues on the route, which
    // finishes the login once it succeeds.
    fun navigateToLoginStep(route: RouteForResult<Unit>) {
        val receiver = registerRouteResultReceiver(
            route = route,
        ) {
            state.onAuthenticated()
            controller.queue(NavigationIntent.Pop)
            transmitter.invoke(Unit)
        }
        val intent = NavigationIntent.NavigateToRoute(receiver)
        controller.queue(intent)
    }
    CollectedEffect(state.effects.onErrorFlow) { error ->
        when (error) {
            // Navigate to the OTP screen with current
            // credentials and environment.
            is BitwardenLoginEvent.Error.OtpRequired -> {
                navigateToLoginStep(bitwardenLoginTwofaRouteFactory.create(error.args))
            }
        }
    }
    CollectedEffect(state.effects.onSsoFlow) { args ->
        navigateToLoginStep(BitwardenSsoRoute(args))
    }

    LoginScaffold(
        loginState = state,
    )
}

@OptIn(
    ExperimentalMaterial3Api::class,
)
@Composable
fun LoginContentSkeleton() {
    val scrollBehavior = ToolbarBehavior.behavior()
    ScaffoldColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = {
                    Text(
                        text = stringResource(Res.string.addaccount_header_title),
                    )
                },
                navigationIcon = {
                    NavigationIcon()
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) {
        SkeletonText(
            modifier = Modifier
                .padding(horizontal = Dimens.textHorizontalPadding)
                .fillMaxWidth(0.8f),
            style = MaterialTheme.typography.bodyMedium,
        )
        SkeletonText(
            modifier = Modifier
                .padding(horizontal = Dimens.textHorizontalPadding)
                .fillMaxWidth(0.88f),
            style = MaterialTheme.typography.bodyMedium,
        )
        SkeletonText(
            modifier = Modifier
                .padding(horizontal = Dimens.textHorizontalPadding)
                .fillMaxWidth(0.3f),
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(16.dp))
        SkeletonTextField(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimens.fieldHorizontalPadding),
        )
        Spacer(Modifier.height(8.dp))
        SkeletonTextField(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimens.fieldHorizontalPadding),
        )
    }
}

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalFoundationApi::class,
)
@Composable
fun LoginScaffold(
    loginState: LoginState,
) {
    FilePickerEffect(loginState.effects.filePickerIntentFlow)
    val scrollBehavior = ToolbarBehavior.behavior()
    ScaffoldColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = {
                    Text(
                        text = stringResource(Res.string.addaccount_header_title),
                    )
                },
                navigationIcon = {
                    NavigationIcon()
                },
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionState = run {
            val fabOnClick = loginState.onLoginClick
            val fabState = FabState(
                onClick = fabOnClick,
                model = null,
            )
            rememberUpdatedState(newValue = fabState)
        },
        floatingActionButton = {
            DefaultFab(
                icon = {
                    Crossfade(
                        modifier = Modifier
                            .size(24.dp),
                        targetState = loginState.isLoading,
                    ) { isLoading ->
                        if (isLoading) {
                            KeyguardLoadingIndicator()
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.Login,
                                contentDescription = null,
                            )
                        }
                    }
                },
                text = {
                    Text(
                        text = stringResource(Res.string.addaccount_sign_in_button),
                    )
                },
            )
        },
    ) {
        this.LoginContent(
            loginState = loginState,
        )
    }
}

@Composable
fun ColumnScope.LoginContent(
    loginState: LoginState,
) {
    val localNetworkPermission = rememberLocalNetworkPermission()
    var isEnvironmentVisible by rememberSaveable {
        mutableStateOf(false)
    }

    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    // Autofocus the text field
    // on launch.
    LaunchedEffect(focusRequester) {
        val isWatch = CurrentPlatform.hasWatch()
        if (!isWatch) {
            focusRequester.requestFocus()
        }
    }

    val keyboardOnGo: (KeyboardActionScope.() -> Unit)? =
        if (loginState.onLoginClick != null) {
            // lambda
            {
                loginState.onLoginClick.invoke()
            }
        } else {
            null
        }
    val keyboardOnNext: KeyboardActionScope.() -> Unit = {
        focusManager.moveFocus(FocusDirection.Down)
    }

    Text(
        modifier = Modifier
            .padding(horizontal = Dimens.textHorizontalPadding),
        text = stringResource(Res.string.addaccount_disclaimer_bitwarden_label),
        style = MaterialTheme.typography.bodyMedium,
    )
    Spacer(Modifier.height(16.dp))
    val tabState = rememberUpdatedState(
        newValue = loginState.regionItems
            .firstOrNull { it.checked },
    )
    SegmentedButtonGroup(
        modifier = Modifier
            .padding(
                horizontal = Dimens.buttonHorizontalPadding,
            ),
        tabState = tabState,
        tabs = loginState.regionItems,
        onClick = { tab ->
            tab.onClick?.invoke()
        },
    )
    if (loginState.showCustomEnv) {
        localNetworkPermission?.let {
            Spacer(
                modifier = Modifier
                    .height(16.dp),
            )
            LocalNetworkPermissionNote(permission = it)
        }
    }
    Spacer(Modifier.height(16.dp))
    EmailFlatTextField(
        modifier = Modifier
            .padding(horizontal = Dimens.fieldHorizontalPadding)
            .focusRequester(focusRequester),
        fieldModifier = Modifier
            .contentType(ContentType.EmailAddress),
        value = loginState.email,
        shapeState = ShapeState.START,
        keyboardOptions = KeyboardOptions(
            imeAction = ImeAction.Next,
        ),
        keyboardActions = KeyboardActions(
            onNext = keyboardOnNext,
        ),
    )
    Spacer(Modifier.height(3.dp))
    val passwordIsLastField = loginState.clientSecret == null && !isEnvironmentVisible
    PasswordFlatTextField(
        modifier = Modifier
            .padding(horizontal = Dimens.fieldHorizontalPadding),
        fieldModifier = Modifier
            .contentType(ContentType.Password),
        value = loginState.password,
        shapeState = ShapeState.END,
        keyboardOptions = KeyboardOptions(
            imeAction = when {
                !passwordIsLastField -> ImeAction.Next
                else -> ImeAction.Go
            },
        ),
        keyboardActions = KeyboardActions(
            onGo = keyboardOnGo,
            onNext = keyboardOnNext.takeUnless { passwordIsLastField },
        ),
    )
    if (loginState.isSsoAvailable) {
        val updatedOnSsoClick by rememberUpdatedState(loginState.onSsoClick)
        Spacer(Modifier.height(8.dp))
        TextButton(
            modifier = Modifier
                .padding(horizontal = Dimens.buttonHorizontalPadding),
            enabled = loginState.onSsoClick != null,
            onClick = {
                updatedOnSsoClick?.invoke()
            },
        ) {
            Icon(
                imageVector = Icons.Outlined.KeyguardOrganization,
                contentDescription = null,
            )
            Spacer(
                modifier = Modifier
                    .width(Dimens.buttonIconPadding),
            )
            Text(
                text = stringResource(Res.string.sso_login),
            )
        }
    }
    ExpandedIfNotEmpty(
        valueOrNull = loginState.serverDiscovery,
    ) { discovery ->
        Column {
            Spacer(Modifier.height(8.dp))
            LoginServerDiscoveryButton(
                modifier = Modifier
                    .padding(horizontal = Dimens.buttonHorizontalPadding),
                discovery = discovery,
            )
        }
    }
    val clientSecretOrNull = loginState.clientSecret
    ExpandedIfNotEmpty(
        valueOrNull = clientSecretOrNull,
    ) { clientSecret ->
        Column {
            Box(Modifier.height(32.dp))
            Text(
                modifier = Modifier
                    .padding(horizontal = Dimens.textHorizontalPadding),
                text = stringResource(Res.string.addaccount_captcha_need_client_secret_note),
                style = MaterialTheme.typography.bodyMedium,
            )
            Box(Modifier.height(16.dp))
            val clientSecretIsLastField = !isEnvironmentVisible
            ConcealedFlatTextField(
                modifier = Modifier
                    .padding(horizontal = Dimens.fieldHorizontalPadding),
                label = stringResource(Res.string.addaccount_captcha_need_client_secret_label),
                value = clientSecret,
                keyboardOptions = KeyboardOptions(
                    imeAction = when {
                        !clientSecretIsLastField -> ImeAction.Next
                        else -> ImeAction.Go
                    },
                ),
                keyboardActions = KeyboardActions(
                    onGo = keyboardOnGo,
                    onNext = keyboardOnNext.takeUnless { clientSecretIsLastField },
                ),
                singleLine = true,
                maxLines = 1,
                leading = {
                    IconBox(
                        main = Icons.Outlined.Security,
                    )
                },
            )
        }
    }
    Spacer(Modifier.height(16.dp))
    ExpandedIfNotEmpty(
        valueOrNull = Unit.takeIf { loginState.showCustomEnv },
    ) {
        LoginItems(
            modifier = Modifier
                .padding(
                    top = 16.dp,
                    bottom = 16.dp,
                ),
            items = loginState.items,
        )
    }
    loginState.onRegisterClick?.let { onClick ->
        Button(
            modifier = Modifier
                .padding(horizontal = Dimens.buttonHorizontalPadding),
            onClick = onClick,
            colors = ButtonDefaults.filledTonalButtonColors(),
            elevation = ButtonDefaults.filledTonalButtonElevation(),
        ) {
            Icon(
                modifier = Modifier
                    .size(ButtonDefaults.IconSize),
                imageVector = Icons.Outlined.KeyguardWebsite,
                contentDescription = null,
            )
            Spacer(
                modifier = Modifier
                    .width(ButtonDefaults.IconSpacing),
            )
            Text(
                text = stringResource(Res.string.addaccount_create_an_account_title),
            )
        }
    }
}

@Composable
private fun LoginItems(
    modifier: Modifier = Modifier,
    items: List<LoginStateItem>,
) {
    Column(
        modifier = modifier
            .fillMaxWidth(),
    ) {
        HorizontalDivider()
        Spacer(
            modifier = Modifier
                .height(16.dp),
        )
        items.forEachIndexed { index, item ->
            key(item.id) {
                val shapeState = getShapeState(
                    list = items,
                    index = index,
                    predicate = { el, _ ->
                        el is LoginStateItem.Url ||
                                el is LoginStateItem.HttpHeader
                    },
                )
                LoginItem(
                    modifier = Modifier,
                    item = item,
                    shapeState = shapeState,
                )
            }
        }
    }
}

@Composable
private fun LoginItem(
    modifier: Modifier = Modifier,
    item: LoginStateItem,
    shapeState: Int,
) = when (item) {
    is LoginStateItem.Url -> LoginItemUrl(modifier = modifier, item = item, shapeState = shapeState)
    is LoginStateItem.HttpHeader -> LoginItemField(
        modifier = modifier,
        item = item,
        shapeState = shapeState,
    )

    is LoginStateItem.MutualTls -> LoginItemMutualTls(modifier = modifier, item = item)

    is LoginStateItem.Section -> LoginItemSection(modifier = modifier, item = item)
    is LoginStateItem.Label -> LoginItemLabel(modifier = modifier, item = item)
    is LoginStateItem.Add -> LoginItemAdd(modifier = modifier, item = item)
}

@Composable
private fun LoginItemUrl(
    modifier: Modifier = Modifier,
    item: LoginStateItem.Url,
    shapeState: Int,
) {
    val field by item.state.collectAsState()
    UrlFlatTextField(
        modifier = modifier
            .padding(
                top = 1.dp,
                bottom = 2.dp,
            )
            .padding(horizontal = Dimens.fieldHorizontalPadding),
        value = field.text,
        label = field.label,
        shapeState = shapeState,
    )
}

@Composable
private fun LoginItemField(
    modifier: Modifier = Modifier,
    item: LoginStateItem.HttpHeader,
    shapeState: Int,
) {
    val field by item.state.collectAsState()
    val actions = (field.options + item.options).map { it.asFlatAction() }
    BiFlatTextField(
        modifier = modifier
            .padding(
                top = 1.dp,
                bottom = 2.dp,
            )
            .padding(horizontal = Dimens.fieldHorizontalPadding),
        label = field.label,
        value = field.text,
        shapeState = shapeState,
        trailing = {
            OptionsButton(
                actions = actions,
            )
        },
    )
}

@Composable
private fun LoginItemMutualTls(
    modifier: Modifier = Modifier,
    item: LoginStateItem.MutualTls,
) {
    val field by item.state.collectAsState()
    Column(
        modifier = modifier,
    ) {
        ClientCertificateField(
            displayName = field.certificateMetadata?.displayName,
            issuerText = field.certificateMetadata?.issuerText,
            expiresText = field.certificateMetadata?.expiresText,
            onPick = field.onPickFile,
            onClear = field.onClearFile,
            onFileDrop = field.onFileDrop,
        )
        if (field.systemStore) {
            LoginItemMutualTlsChooseSystem(
                onClick = field.onChooseSystem,
            )
        }
    }
}

/** Offers the certificates that the system keeps, next to importing a file. */
@Composable
private fun LoginItemMutualTlsChooseSystem(
    onClick: (() -> Unit)?,
) {
    Button(
        modifier = Modifier
            .padding(top = 8.dp)
            .padding(horizontal = Dimens.buttonHorizontalPadding),
        enabled = onClick != null,
        onClick = {
            onClick?.invoke()
        },
        colors = ButtonDefaults.filledTonalButtonColors(),
        elevation = ButtonDefaults.filledTonalButtonElevation(),
    ) {
        Icon(
            modifier = Modifier
                .size(ButtonDefaults.IconSize),
            imageVector = Icons.Outlined.PhonelinkLock,
            contentDescription = null,
        )
        Spacer(
            modifier = Modifier
                .width(ButtonDefaults.IconSpacing),
        )
        Text(
            text = stringResource(Res.string.client_certificate_system_choose),
        )
    }
}

@Composable
private fun LoginItemSection(
    modifier: Modifier = Modifier,
    item: LoginStateItem.Section,
) {
    Section(
        modifier = modifier,
        text = item.text,
    )
}

@Composable
private fun LoginItemLabel(
    modifier: Modifier = Modifier,
    item: LoginStateItem.Label,
) {
    Text(
        modifier = modifier
            .padding(top = 8.dp)
            .padding(horizontal = Dimens.textHorizontalPadding),
        text = item.text,
        style = MaterialTheme.typography.bodyMedium,
        color = LocalContentColor.current
            .combineAlpha(MediumEmphasisAlpha),
    )
}

@Composable
private fun LoginItemAdd(
    modifier: Modifier = Modifier,
    item: LoginStateItem.Add,
) {
    val dropdownShownState = remember { mutableStateOf(false) }
    if (item.actions.isEmpty()) {
        dropdownShownState.value = false
    }

    // Inject the dropdown popup to the bottom of the
    // content.
    val onDismissRequest = remember(dropdownShownState) {
        // lambda
        {
            dropdownShownState.value = false
        }
    }

    Button(
        modifier = modifier
            .padding(top = 8.dp)
            .padding(horizontal = Dimens.buttonHorizontalPadding),
        onClick = {
            if (item.actions.size == 1) {
                item.actions.first()
                    .onClick?.invoke()
            } else {
                dropdownShownState.value = true
            }
        },
        colors = ButtonDefaults.filledTonalButtonColors(),
        elevation = ButtonDefaults.filledTonalButtonElevation(),
    ) {
        Icon(
            modifier = Modifier
                .size(ButtonDefaults.IconSize),
            imageVector = Icons.Outlined.Add,
            contentDescription = null,
        )
        Spacer(
            modifier = Modifier
                .width(ButtonDefaults.IconSpacing),
        )
        Text(
            text = item.text,
        )

        KeyguardDropdownMenu(
            expanded = dropdownShownState.value,
            onDismissRequest = onDismissRequest,
        ) {
            item.actions.forEachIndexed { index, action ->
                DropdownMenuItemFlat(
                    action = action.asFlatAction(),
                )
            }
        }
    }
}
