import Foundation
import Observation
import KeyguardShared

@MainActor
@Observable
final class NavigationModel: SnapshotObserving {
    private let core: KeyguardCore

    init(core: KeyguardCore) {
        self.core = core
    }

    @ObservationIgnored private var started = false

    func start() {
        guard !started else { return }
        started = true
        core.navigation.setSelectScopeHandler { [weak self] scope in
            Task { @MainActor [weak self] in
                self?.pendingDeepLinkScope = scope
            }
        }
        core.navigation.setAddCipherHandler { [weak self] type, name, username, password in
            Task { @MainActor [weak self] in
                self?.pendingAddCipher = AddCipherPrefill(
                    type: type,
                    name: name,
                    username: username,
                    password: password
                )
            }
        }
        // A producer "edit" / "clone" action emits an AddRoute / SendAddRoute with a
        // stashed initialValue; surface it as an app-level edit sheet (works from the
        // cipher / Send detail and the vault list regardless of which screen is up).
        core.addItem.setEditFormRequestHandler { [weak self] request in
            Task { @MainActor [weak self] in
                self?.pendingEditItem = AddEditPrefill(
                    requestId: request.requestId,
                    isSend: request.isSend
                )
            }
        }
        // A shared producer navigated to an add-account login route; present the native
        // login flow for the requested provider from the root.
        core.navigation.setAddAccountHandler { [weak self] typeName, requestId in
            Task { @MainActor [weak self] in
                self?.addAccountRequest = AccountLoginRequest(
                    kind: typeName == "KEEPASS" ? .keepass : .bitwarden, requestId: requestId)
            }
        }
    }

    /// Navigation stacks keyed by section scope.
    private(set) var navStacks: [String: [ScreenEntrySnapshot]] = [:]

    func navStack(_ scope: String) -> [ScreenEntrySnapshot] { navStacks[scope] ?? [] }

    /// Live TOTP badges of the stacked cipher details, keyed by cipher id. Kept
    /// off `navStacks` so the per-second countdown does not re-render the stacks.
    private(set) var entryTotp: [String: VaultDetailTotpSnapshot] = [:]

    /// Set when the generator's "create login / SSH key" action fires; the root presents
    /// a create-item sheet prefilled with the generated value. Cleared when that sheet dismisses.
    var pendingAddCipher: AddCipherPrefill?

    var addAccountRequest: AccountLoginRequest?

    var pendingEditItem: AddEditPrefill?

    /// Cipher id the Recents sheet asked the vault list to reveal. On macOS the shell
    /// switches to the Vault section on it; the vault list consumes it by selecting (and
    /// scrolling to) the matching row once it carries it.
    var pendingRevealSecretId: String?

    /// Nav scope a `keyguard://` deep link asked to open. The shell switches its selected
    /// section to match, then clears it; the deep link's screen is already pushed onto
    /// that section's stack by the core.
    var pendingDeepLinkScope: String?

    private(set) var navItems: NavItemsSnapshot = NavItemsSnapshot.companion.empty

    var navSections: [NavSection] {
        guard navItems.loaded, !navItems.sections.isEmpty else {
            return NavSection.defaults
        }
        return navItems.sections.map(NavSection.init)
    }

    // Multiple unlocked windows share this model. Retain shell observations
    // until the last consumer disappears.
    private let navStackSession = SharedObservation()

    @ObservationIgnored private var navScopeConsumers: [String: Int] = [:]

    private let navItemsObservation = SharedObservation()

    @ObservationIgnored private var navItemsSubscription: BridgeObservation?

    @ObservationIgnored private var navScopeSubs: [String: BridgeObservation] = [:]

    /// Starts the whole-stack session gate for the unlocked lifetime; balance with
    /// `stopNavStackSession()`.
    func startNavStackSession() {
        navStackSession.acquire {
            let session = core.navigation.startNavStackSession()
            let totp = core.navigation.observeNavStackTotp { [weak self] states in
                MainActor.assumeIsolated { self?.entryTotp = states }
            }
            return BridgeObservation(cancel: {
                session.cancel()
                totp.cancel()
            })
        }
    }

    func stopNavStackSession() {
        guard navStackSession.release() else { return }
        navScopeSubs.values.forEach { $0.cancel() }
        navScopeSubs = [:]
        navScopeConsumers = [:]
        navStacks = [:]
        entryTotp = [:]
    }

    /// Sets the scope (section / tab) that subsequent producer pushes target. Call
    /// from the shell when the visible section/tab changes.
    func setNavScope(_ scope: String) {
        core.navigation.setNavScope(scope: scope)
    }

    /// Observes one section's navigation stack; balance with `stopNavScopeObservation`.
    func startNavScopeObservation(_ scope: String) {
        navScopeConsumers[scope, default: 0] += 1
        startObservation(\.navScopeSubs[scope]) { deliver in
            BridgeObservation(
                core.navigation.observeNavStack(scope: scope) { entries in
                    deliver { $0.navStacks[scope] = entries }
                })
        }
    }

    func stopNavScopeObservation(_ scope: String) {
        guard let consumers = navScopeConsumers[scope], consumers > 0 else { return }
        guard consumers == 1 else {
            navScopeConsumers[scope] = consumers - 1
            return
        }
        navScopeConsumers[scope] = nil
        stopObservation(\.navScopeSubs[scope])
        navStacks[scope] = nil
    }

    func popToScreen(scope: String, instanceId: Int64?) {
        core.navigation.popToScreen(scope: scope, instanceId: instanceId.map { KotlinLong(value: $0) })
    }

    func clearListDetail(origin: ListNavigationOrigin, detailInstanceId: Int64) {
        core.navigation.clearListDetail(origin: origin, detailInstanceId: detailInstanceId)
    }

    /// Clears the detail branch the list in `context` owns, if one is open.
    func clearListDetail(_ context: NavigationListContext) {
        guard let detail = context.detail else { return }
        clearListDetail(origin: context.origin, detailInstanceId: detail.instanceId)
    }

    func openListSend(origin: ListNavigationOrigin, sendId: String, accountId: String) {
        core.navigation.openListSend(origin: origin, sendId: sendId, accountId: accountId)
    }

    /// Pops every screen instance of a scope back to its root.
    func clearScope(_ scope: String) {
        core.navigation.clearNavScope(scope: scope)
    }

    /// Invokes a cipher-detail item action of the stacked entry with `instanceId`.
    func invokeEntryAction(instanceId: Int64, actionId: String) {
        core.navigation.invokeEntryAction(instanceId: instanceId, actionId: actionId)
    }

    func toggleEntryFavorite(instanceId: Int64) {
        core.navigation.toggleEntryFavorite(instanceId: instanceId)
    }

    func setEntryListQuery(instanceId: Int64, text: String) {
        core.navigation.setEntryListQuery(instanceId: instanceId, text: text)
    }

    /// Restarts a failed list source while preserving its inputs.
    func retryEntryList(instanceId: Int64) {
        core.navigation.retryEntryList(instanceId: instanceId)
    }

    func openEntryListItem(instanceId: Int64, itemId: String) {
        core.navigation.openEntryListItem(instanceId: instanceId, itemId: itemId)
    }

    func toggleEntryListSelection(instanceId: Int64, itemId: String) {
        core.navigation.toggleEntryListSelection(instanceId: instanceId, itemId: itemId)
    }

    func clearEntryListSelection(instanceId: Int64) {
        core.navigation.clearEntryListSelection(instanceId: instanceId)
    }

    func selectAllEntryListItems(instanceId: Int64) {
        core.navigation.selectAllEntryListItems(instanceId: instanceId)
    }

    func requestEntryWordlistAction(
        instanceId: Int64, actionId: String, itemId: String?,
        onResult: @escaping (WordlistActionRequestSnapshot?) -> Void
    ) {
        core.navigation.requestEntryWordlistAction(
            instanceId: instanceId, actionId: actionId, itemId: itemId, onResult: onResult)
    }

    func requestEntryEmailRelayAction(
        instanceId: Int64, actionId: String, itemId: String?,
        onResult: @escaping (EmailRelayActionRequestSnapshot?) -> Void
    ) {
        core.navigation.requestEntryEmailRelayAction(
            instanceId: instanceId, actionId: actionId, itemId: itemId, onResult: onResult)
    }

    func pushSendDetail(sendId: String, accountId: String) {
        core.navigation.pushSendDetail(sendId: sendId, accountId: accountId)
    }

    func pushFailedSends(accountId: String) {
        core.navigation.pushFailedSends(accountId: accountId, title: L10n.sends)
    }

    func pushAccountDetail(accountId: String) {
        core.navigation.pushAccountDetail(accountId: accountId)
    }

    /// Opens a `keyguard://` deep link, switching to the section it belongs to.
    func openDeepLink(_ url: String) {
        core.navigation.handleDeepLink(url: url)
    }

    func setEntryFeedbackMessage(instanceId: Int64, text: String) {
        core.navigation.setEntryFeedbackMessage(instanceId: instanceId, text: text)
    }

    /// Submits a stacked feedback entry (sends the message via a native mailto:).
    func submitEntryFeedback(instanceId: Int64) {
        core.navigation.submitEntryFeedback(instanceId: instanceId)
    }

    func setExportPassword(instanceId: Int64, text: String) {
        core.navigation.setExportPassword(instanceId: instanceId, text: text)
    }

    func setExportConfirmationPassword(instanceId: Int64, text: String) {
        core.navigation.setExportConfirmationPassword(instanceId: instanceId, text: text)
    }

    func setImportPassword(instanceId: Int64, text: String) {
        core.navigation.setImportPassword(instanceId: instanceId, text: text)
    }

    func setImportItemSelected(instanceId: Int64, index: Int32, selected: Bool) {
        core.navigation.setImportItemSelected(instanceId: instanceId, index: index, selected: selected)
    }

    func resolveImportFilePicker(
        instanceId: Int64, requestId: String, uri: String, name: String?, size: Int64, accessToken: String?
    ) {
        core.navigation.resolveImportFilePicker(
            instanceId: instanceId, requestId: requestId, uri: uri, name: name, size: size,
            accessToken: accessToken)
    }

    func cancelImportFilePicker(instanceId: Int64, requestId: String) {
        core.navigation.cancelImportFilePicker(instanceId: instanceId, requestId: requestId)
    }

    /// The WebDAV and S3 settings sheets of a stack entry; see `ScreenEntrySnapshot.webDavSettings`.
    func remoteSettingsSheets(instanceId: Int64) -> RemoteSettingsSheets? {
        core.navigation.remoteSettingsSheets(instanceId: instanceId)
    }

    func pushCollectionsList(accountId: String, organizationId: String?, title: String) {
        core.navigation.pushCollectionsList(accountId: accountId, organizationId: organizationId, title: title)
    }

    /// Observes the resolved top-level navigation sections; balance with
    /// `stopNavItemsObservation()`.
    func startNavItemsObservation() {
        navItemsObservation.acquire {
            startObservation(\.navItemsSubscription, into: \.navItems, observe: core.settings.observeNavItems)
            return BridgeObservation { [weak self] in
                self?.stopObservation(
                    \.navItemsSubscription, resetting: \.navItems, to: NavItemsSnapshot.companion.empty)
            }
        }
    }

    func stopNavItemsObservation() {
        navItemsObservation.release()
    }
}
