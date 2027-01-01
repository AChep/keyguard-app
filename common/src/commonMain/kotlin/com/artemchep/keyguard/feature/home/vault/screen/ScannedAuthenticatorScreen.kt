package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Key
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DProfile
import com.artemchep.keyguard.common.model.displayName
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.feature.home.vault.component.SearchTextField
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.home.vault.component.itemGroup
import com.artemchep.keyguard.feature.imports.otp.OtpMigrationImportRoute
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.qr.AuthenticatorRow
import com.artemchep.keyguard.feature.qr.AuthenticatorStep
import com.artemchep.keyguard.feature.qr.AuthenticatorView
import com.artemchep.keyguard.feature.qr.ScanAuthenticator
import com.artemchep.keyguard.feature.qr.VaultQrScan
import com.artemchep.keyguard.feature.qr.scanAuthenticator
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.focus.FocusRequester2
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.wizard.WizardBottomBar
import com.artemchep.keyguard.ui.wizard.WizardHeading
import com.artemchep.keyguard.ui.wizard.WizardLoading
import com.artemchep.keyguard.ui.wizard.WizardSecondaryButton
import com.artemchep.keyguard.ui.wizard.WizardWarning
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.currentKoinScope

@Composable
internal fun ScannedMigrationScreen(scan: VaultQrScan) {
    val koin = currentKoinScope()
    val profiles = produceScreenState<List<DProfile>?>("scan_accounts", initial = null) {
        koin.get<GetProfiles>()().map { all -> all.filterNot { it.hidden } }
    } ?: return
    val controller = LocalNavigationController.current
    fun open(profile: DProfile) {
        val args = OtpMigrationImportRoute.Args(AccountId(profile.accountId), scan)
        val route = NavigationIntent.NavigateToRoute(OtpMigrationImportRoute(args))
        controller.queue(NavigationIntent.Composite(listOf(NavigationIntent.Pop, route)))
    }
    when (profiles.size) {
        0 -> ShareResult(Res.string.scanqr_title, Res.string.scanqr_authenticator_error)

        1 -> LaunchedEffect(scan) { open(profiles.single()) }

        else -> ShareList(stringResource(Res.string.otp_migration_pick_account_title)) {
            itemGroup(profiles) { profile ->
                ShareRow(profile.displayName, profile.accountHost) {
                    open(profile)
                }
            }
        }
    }
}

@Composable
internal fun ScannedAuthenticatorScreen(scan: VaultQrScan) {
    val koin = currentKoinScope()
    val view = produceScreenState("scan_authenticator", initial = AuthenticatorView(AuthenticatorStep.LOADING)) {
        koin.scanAuthenticator(screenScope, scan, translate(Res.string.one_time_password_authenticator_key)).state
    }
    ScannedAuthenticatorContent(view)
}

@Composable
internal fun ScannedAuthenticatorContent(view: AuthenticatorView) {
    val title = Res.string.scanqr_authenticator_title
    key(view) {
        when (view.step) {
            AuthenticatorStep.LOADING -> ShareList(stringResource(title)) {
                item { WizardLoading(stringResource(title)) }
            }

            AuthenticatorStep.KEYS, AuthenticatorStep.TARGET -> AuthenticatorPicker(view)

            AuthenticatorStep.CONFIRM -> ConfirmAuthenticator(view)

            AuthenticatorStep.SAVED -> ShareResult(
                title,
                Res.string.scanqr_authenticator_saved_title,
                outcome = ShareOutcome.RECEIVED,
            )

            AuthenticatorStep.FAILED -> ShareResult(
                title,
                Res.string.scanqr_authenticator_error,
                outcome = ShareOutcome.FAILED,
            )
        }
    }
}

private fun AuthenticatorRow.section() = when {
    suggested -> Res.string.scanqr_authenticator_suggested_logins
    create -> Res.string.otp_migration_target_new
    else -> Res.string.autofill_other_logins
}

@Composable
private fun AuthenticatorPicker(view: AuthenticatorView) {
    var query by remember { mutableStateOf("") }
    val groups = remember(view, query) {
        val term = query.trim()
        view.rows.withIndex().filter { (_, row) ->
            row.title.contains(term, true) || row.detail.contains(term, true)
        }.groupBy { it.value.section() }
    }
    val focus = remember { FocusRequester2() }
    ShareList(
        title = stringResource(Res.string.scanqr_authenticator_title),
        belowTitle = {
            SearchTextField(
                text = query,
                placeholder = stringResource(Res.string.vault_main_search_placeholder),
                searchIcon = false,
                focusRequester = focus,
                focusFlow = null,
                count = groups.values.sumOf { it.size },
                leading = {},
                trailing = {},
                onTextChange = { query = it },
            )
        },
    ) {
        item { WizardHeading(view.title, view.detail.takeUnless { it == view.title }) }
        if (groups.isEmpty()) item { ShareNoMatches() }
        groups.forEach { (section, rows) ->
            item { Section(text = stringResource(section)) }
            itemGroup(rows, key = { it.index }) { (original, row) ->
                ShareRow(
                    row.title,
                    row.detail,
                    leading = icon<RowScope>(if (row.create) Icons.Outlined.Add else Icons.Outlined.Key),
                ) { view.submit(original, "") }
            }
        }
    }
}

@Composable
private fun ConfirmAuthenticator(view: AuthenticatorView) {
    val row = view.rows.single()
    val password = rememberSharePassword()
    val action = if (row.replaces) Res.string.scanqr_authenticator_replace_button else Res.string.save
    ShareList(
        title = stringResource(Res.string.scanqr_authenticator_title),
        bottomBar = {
            WizardBottomBar(
                text = stringResource(action),
                onClick = if (row.reprompt && password.text.isEmpty()) {
                    null
                } else {
                    {
                        view.submit(0, password.text.toString())
                        password.clearText()
                    }
                },
            )
        },
    ) {
        item { WizardHeading(view.title, view.detail.takeUnless { it == view.title }) }
        item {
            val heading = if (row.create) Res.string.otp_migration_target_new else Res.string.cipher_type_login
            Section(text = stringResource(heading))
            ShareRow(row.title, row.detail)
        }
        if (row.replaces) item { WizardWarning(Res.string.scanqr_authenticator_replace_warning) }
        if (row.reprompt) item { SharePassword(password) }
        item {
            WizardSecondaryButton(
                text = stringResource(Res.string.otp_migration_picker_title),
                onClick = { view.submit(ScanAuthenticator.BACK, "") },
                modifier = Modifier.fillMaxWidth()
                    .padding(horizontal = Dimens.fieldHorizontalPadding)
                    .padding(bottom = 8.dp),
            )
        }
    }
}
