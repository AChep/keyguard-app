import Observation
import KeyguardShared

/// Makes one session or editor model per presentation; holds no presentation state.
/// Observable only so it can live in the environment like the feature models.
@MainActor
@Observable
final class SessionFactory {
    @ObservationIgnored private let core: KeyguardCore

    init(core: KeyguardCore) { self.core = core }

    func makeGeneratorSession() -> GeneratorSession { core.generator.makeGeneratorSession() }

    func makeGeneratorHistorySession() -> ListSession<GeneratorHistorySnapshot> {
        core.generator.makeGeneratorHistorySession()
    }

    func makeEnvironmentsModel() -> EnvironmentsModel {
        EnvironmentsModel(session: core.agents.makeEnvironmentsSession())
    }

    func makeCliModel() -> CliModel { CliModel(session: core.agents.makeCliSession()) }

    func makeCliAgentHistorySession(target: CliAgentHistoryTarget) -> CliAgentHistorySession {
        core.agents.makeCliAgentHistorySession(client: target.client, cipherId: target.cipherId)
    }

    /// Clears without asking; confirm with the user first.
    func clearCliAgentHistory(client: String) { core.agents.clearCliAgentHistory(client: client) }

    func makeGpgToolsModel() -> GpgToolsModel { GpgToolsModel(source: core.agents.makeGpgToolsSession()) }

    func makeAddForm() -> AddFormModel { AddFormModel(core: core) }

    func makeSendListSession() -> SendListSession { core.send.makeSendListSession() }

    /// A filtered Send list pushed onto a navigation stack, such as an account's Sends.
    func makeEntrySendListSession(instanceId: Int64) -> SendListSession {
        core.send.makeEntrySendListSession(instanceId: instanceId)
    }

    func makeSendDetailSession(target: ItemDetailTarget) -> SendDetailSession {
        core.send.makeSendDetailSession(itemId: target.itemId, accountId: target.accountId)
    }

    func makeUrlOverrideListSession() -> ListSession<UrlRuleListSnapshot> { core.settings.makeUrlOverrideListSession() }

    func makeLogsSession() -> LogsSession { core.settings.makeLogsSession() }

    func makeChangePasswordSession() -> ChangePasswordSession { core.settings.makeChangePasswordSession() }

    func makeChangeKdfSession() -> ChangeKdfSession { core.settings.makeChangeKdfSession() }

    func makeFeedbackSession() -> FeedbackSession { core.settings.makeFeedbackSession() }

    func makeAppLinkSession() -> AppLinkSession { core.appLink.makeAppLinkSession() }

    func makeItemReceiveSession() -> ItemReceiveSession { core.appLink.makeItemReceiveSession() }

    func makeWebShareSession(itemId: String?) -> WebShareSession {
        core.appLink.makeWebShareSession(itemId: itemId)
    }

    /// A temporary browser session approved from the unlocked vault.
    func makeVaultAuthenticatorSession(_ result: VaultQrResult) -> VaultAuthenticatorSession {
        core.appLink.makeVaultAuthenticatorSession(result: result, fallback: L10n.oneTimePasswordAuthenticatorKey)
    }

    func makePhoneShareSession() -> PhoneShareSession { core.appLink.makePhoneShareSession() }

    /// How this device reaches its linked apps.
    func makeAppLinkConnectionSession() -> AppLinkConnectionSession { core.appLink.makeAppLinkConnectionSession() }

    /// The devices of the link of this app.
    func makeAppLinkDevicesSession() -> KeyguardDevicesSession { core.appLink.makeAppLinkDevicesSession() }

    func makeAppLinkDeviceDetailsSession(deviceId: String) -> AppLinkDeviceDetailsSession {
        core.appLink.makeAppLinkDeviceDetailsSession(deviceId: deviceId)
    }

    /// Pairs this app with the app of another device; this device scans the code of the other one,
    /// if `scan`, or shows its own.
    func makeAppLinkPairingSession(scan: Bool) -> KeyguardPairingSession {
        core.appLink.makeAppLinkPairingSession(scan: scan)
    }
}
