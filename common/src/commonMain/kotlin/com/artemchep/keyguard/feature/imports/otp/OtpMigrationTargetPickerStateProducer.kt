package com.artemchep.keyguard.feature.imports.otp

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.usecase.GetAppIcons
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetWebsiteIcons
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.home.vault.link.CipherLinkPickerState
import com.artemchep.keyguard.feature.home.vault.link.matchesCipherLinkPickerQuery
import com.artemchep.keyguard.feature.home.vault.link.toCipherLinkPickerItem
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
import com.artemchep.keyguard.feature.navigation.state.navigatePopSelf
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import org.koin.compose.currentKoinScope

@Composable
fun produceOtpMigrationTargetPickerState(
    args: OtpMigrationTargetPickerRoute.Args,
    transmitter: RouteResultTransmitter<OtpMigrationTargetPickerResult>,
): CipherLinkPickerState = with(currentKoinScope()) {
    produceOtpMigrationTargetPickerState(
        args = args,
        transmitter = transmitter,
        getCiphers = get(),
        getAppIcons = get(),
        getWebsiteIcons = get(),
    )
}

@Composable
fun produceOtpMigrationTargetPickerState(
    args: OtpMigrationTargetPickerRoute.Args,
    transmitter: RouteResultTransmitter<OtpMigrationTargetPickerResult>,
    getCiphers: GetCiphers,
    getAppIcons: GetAppIcons,
    getWebsiteIcons: GetWebsiteIcons,
): CipherLinkPickerState = produceScreenState(
    key = "otp_migration_target_picker",
    initial = CipherLinkPickerState(),
    args = arrayOf(args, getCiphers, getAppIcons, getWebsiteIcons),
) {
    val queryHandle = textFieldHandle(
        key = "query",
        initial = "",
    )
    // Ranking reads only the account, so it runs when the vault
    // changes; a keystroke only filters the ranked list.
    val candidatesFlow = getCiphers()
        .map { ciphers ->
            val candidates = ciphers
                .otpMigrationTargets()
                .filter { it.id !in args.excludedCipherIds }
            rankOtpMigrationTargets(
                ciphers = candidates,
                issuer = args.issuer,
                name = args.name,
            )
        }
    combine(
        candidatesFlow,
        queryHandle.sink,
        getAppIcons(),
        getWebsiteIcons(),
    ) { candidates, queryCell, appIcons, websiteIcons ->
        val items = filterOtpMigrationTargets(
            ciphers = candidates,
            query = queryCell.text,
        ).map { cipher ->
            cipher.toCipherLinkPickerItem(
                appIcons = appIcons,
                websiteIcons = websiteIcons,
                onClick = {
                    transmitter(OtpMigrationTargetPickerResult.Confirm(cipher.id))
                    navigatePopSelf()
                },
            )
        }
        CipherLinkPickerState(
            query = TextFieldModel(
                text = queryCell.text,
                textRevision = queryCell.revision,
                onChange = queryHandle::onChange,
                onSetText = queryHandle::setText,
            ),
            items = items,
            onDeny = {
                transmitter(OtpMigrationTargetPickerResult.Deny)
                navigatePopSelf()
            },
        )
    }
}

/**
 * Puts the items that look like the account first: the issuer in
 * the name or a website of the item, the account name as its username.
 */
internal fun rankOtpMigrationTargets(
    ciphers: Collection<DSecret>,
    issuer: String?,
    name: String?,
): List<DSecret> {
    val normalizedIssuer = issuer?.trim()?.takeIf { it.isNotEmpty() }
    val normalizedName = name?.trim()?.takeIf { it.isNotEmpty() }
    return ciphers
        .map { cipher ->
            RankedTarget(
                cipher = cipher,
                score = cipher.score(
                    issuer = normalizedIssuer,
                    name = normalizedName,
                ),
                sortName = cipher.name.lowercase(),
            )
        }
        .sortedWith(
            compareByDescending<RankedTarget> { it.score }
                .thenBy { it.sortName }
                .thenBy { it.cipher.id },
        )
        .map { it.cipher }
}

/**
 * The [ciphers] that match the [query], in their order.
 */
internal fun filterOtpMigrationTargets(
    ciphers: List<DSecret>,
    query: String,
): List<DSecret> {
    val normalizedQuery = query.trim()
    if (normalizedQuery.isEmpty()) {
        return ciphers
    }
    return ciphers.filter { it.matchesCipherLinkPickerQuery(normalizedQuery) }
}

private class RankedTarget(
    val cipher: DSecret,
    val score: Int,
    val sortName: String,
)

private fun DSecret.score(
    issuer: String?,
    name: String?,
): Int {
    var score = 0
    if (issuer != null) {
        val issuerMatches = this.name.contains(issuer, ignoreCase = true) ||
                uris.any { it.uri.contains(issuer, ignoreCase = true) }
        if (issuerMatches) {
            score += 2
        }
    }
    if (name != null) {
        val username = login?.username
        when {
            username.equals(name, ignoreCase = true) -> score += 2
            username?.contains(name, ignoreCase = true) == true -> score += 1
        }
    }
    return score
}
