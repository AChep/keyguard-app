package com.artemchep.keyguard.feature.browserextension

import com.artemchep.keyguard.common.service.browser.BrowserConnectorBrowser
import com.artemchep.keyguard.common.service.browser.BrowserConnectorClient
import com.artemchep.keyguard.common.service.browser.BrowserConnectorError
import com.artemchep.keyguard.common.service.browser.BrowserConnectorReport
import com.artemchep.keyguard.common.service.browser.BrowserConnectorStatus
import com.artemchep.keyguard.common.service.browser.BrowserExtensionService
import com.artemchep.keyguard.common.service.browser.groups
import com.artemchep.keyguard.common.service.browser.switchGroups
import com.artemchep.keyguard.common.service.browser.toBrowserConnectorError
import kotlinx.coroutines.CancellationException

/** What [syncBrowserConnectors] did. */
data class BrowserConnectorSync(
    /** The report of the last call that succeeded. */
    val report: BrowserConnectorReport,
    /** The browsers whose connectors it installed or repaired. */
    val installed: Set<BrowserConnectorBrowser> = emptySet(),
    val failed: Map<BrowserConnectorBrowser, BrowserConnectorError> = emptyMap(),
)

/**
 * Installs and repairs the connectors of the installable browsers, e.g.
 * after the app moved or the AppImage updated, while the integration of
 * [service] is on. Leaves the browsers whose connectors the user removed
 * alone.
 *
 * @throws Exception If the report can't be read.
 */
suspend fun syncBrowserConnectors(
    client: BrowserConnectorClient,
    service: BrowserExtensionService,
): BrowserConnectorSync = syncBrowserConnectors(
    client = client,
    removed = { service.state.value.removedConnectors },
    enabled = { service.state.value.needsAgent },
)

/**
 * Installs and repairs the connectors of the installable browsers, e.g.
 * after the app moved or the AppImage updated. Leaves the [removed]
 * browsers alone, with every browser that shares their switch, and the
 * manifests that Keyguard didn't write.
 *
 * @param removed The browsers whose connectors the user removed. Read right
 * before each install starts: the user may remove one while the sync runs.
 * @param enabled Whether to go on installing, e.g. while the integration
 * is on. Read right before each install starts.
 * @throws Exception If the report can't be read.
 */
suspend fun syncBrowserConnectors(
    client: BrowserConnectorClient,
    removed: () -> Set<BrowserConnectorBrowser>,
    enabled: () -> Boolean = { true },
): BrowserConnectorSync {
    val report = client.status()
    // The browsers to install of each manifest, with the browsers of its switch.
    val pending = report.browsers.switchGroups()
        .flatMap { switch ->
            val switchBrowsers = switch.mapTo(mutableSetOf()) { it.browser }
            switch.groups().mapNotNull { group ->
                group.browsersToInstall()?.let { browsers -> browsers to switchBrowsers }
            }
        }
        .toMap()
    val changes = changeEachManifest(pending.keys) { browsers ->
        // The user may have removed a connector or turned the integration
        // off since the report, or while another operation held the CLI.
        val switchBrowsers = pending.getValue(browsers)
        client.installIf(browsers) { enabled() && removed().none { it in switchBrowsers } }
    }
    return BrowserConnectorSync(
        report = changes.report ?: report,
        installed = changes.changed,
        failed = changes.failed,
    )
}

/**
 * Installs the connectors of the installable browsers of [statuses], or
 * removes the connectors of them all, a manifest at a time.
 *
 * @throws Exception If every change failed: the first failure.
 */
suspend fun changeBrowserConnectors(
    client: BrowserConnectorClient,
    statuses: List<BrowserConnectorStatus>,
    install: Boolean,
): BrowserConnectorSync {
    val manifests = statuses.groups().mapNotNull { group ->
        group
            .filter { !install || it.installable }
            .mapTo(mutableSetOf()) { it.browser }
            .takeIf { it.isNotEmpty() }
    }
    val changes = changeEachManifest(manifests) { browsers ->
        if (install) client.install(browsers) else client.uninstall(browsers)
    }
    if (changes.report == null && changes.failure != null) {
        throw changes.failure
    }
    return BrowserConnectorSync(
        report = changes.report ?: client.status(),
        installed = changes.changed.takeIf { install }.orEmpty(),
        failed = changes.failed,
    )
}

private class ManifestChanges(
    /** The report of the last change that succeeded. */
    val report: BrowserConnectorReport?,
    val changed: Set<BrowserConnectorBrowser>,
    val failed: Map<BrowserConnectorBrowser, BrowserConnectorError>,
    /** The first failure. */
    val failure: Exception?,
)

/**
 * Runs [change] on the browsers of each manifest, one manifest at a time,
 * so that a file Keyguard refuses to change for one browser doesn't keep
 * the others broken.
 *
 * @param change Returns `null` if it skipped the browsers.
 */
private suspend fun changeEachManifest(
    manifests: Collection<Set<BrowserConnectorBrowser>>,
    change: suspend (Set<BrowserConnectorBrowser>) -> BrowserConnectorReport?,
): ManifestChanges {
    var report: BrowserConnectorReport? = null
    var failure: Exception? = null
    val changed = mutableSetOf<BrowserConnectorBrowser>()
    val failed = mutableMapOf<BrowserConnectorBrowser, BrowserConnectorError>()
    manifests.forEach { browsers ->
        @Suppress("TooGenericExceptionCaught") // A failure of one browser is reported, not thrown.
        try {
            val newReport = change(browsers)
            if (newReport != null) {
                report = newReport
                changed += browsers
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = failure ?: e
            val error = e.toBrowserConnectorError()
            browsers.forEach { failed[it] = error }
        }
    }
    return ManifestChanges(
        report = report,
        changed = changed,
        failed = failed,
        failure = failure,
    )
}

/**
 * The installable browsers of a group that share one manifest, if the
 * manifest needs a repair, or is missing and a browser of the group is
 * installable.
 */
private fun List<BrowserConnectorStatus>.browsersToInstall(): Set<BrowserConnectorBrowser>? {
    val installable = filter { it.installable }.mapTo(mutableSetOf()) { it.browser }
    val stale = any { status ->
        status.state == BrowserConnectorStatus.State.STALE &&
            // Written by Keyguard, for a browser it may still install for.
            status.host != null &&
            status.installable
    }
    val missing = installable.isNotEmpty() && all { status ->
        status.state == BrowserConnectorStatus.State.MISSING ||
            status.state == BrowserConnectorStatus.State.BROWSER_ABSENT
    }
    return installable.takeIf { stale || missing }
}
