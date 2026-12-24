import Foundation
import Observation
import KeyguardShared

@MainActor
@Observable
final class BitwardenLoginModel: SnapshotObserving {
    private let source: any BitwardenLoginSource
    let filePicker = FilePickerSession()
    let dialogs: DialogsModel?
    private let openExternalURL: @MainActor (String) -> Void
    /// Cancelled once the form is dismissed or signs in; the source is then never observed again.
    @ObservationIgnored private let lifetime: BridgeObservation

    init(
        source: any BitwardenLoginSource, dialogs: DialogsModel? = nil,
        openExternalURL: @escaping @MainActor (String) -> Void
    ) {
        self.source = source
        self.dialogs = dialogs
        self.openExternalURL = openExternalURL
        lifetime = BridgeObservation(cancel: { source.close() })
    }

    private(set) var login: LoginSnapshot = LoginSnapshot.companion.empty

    private(set) var loginDidSucceed = false

    private(set) var twofa: TwofaSnapshot = TwofaSnapshot.companion.empty

    /// Flips to `true` when the login producer reports a 2FA challenge, pushing
    /// the 2FA screen on top of the login screen.
    var twofaActive = false

    private(set) var twofaDidSucceed = false

    private(set) var sso: SsoLoginSnapshot = SsoLoginSnapshot.companion.empty

    /// Flips to `true` when the sign-in form opens SSO, pushing the SSO
    /// screen on top of the login screen.
    var ssoActive = false

    /// `true` when the presentation starts with the SSO screen instead of the sign-in form.
    var startsWithSso: Bool { source.startsWithSso }

    @ObservationIgnored private var loginSubscription: BridgeObservation?

    @ObservationIgnored private var ssoSubscription: BridgeObservation?

    @ObservationIgnored private var twofaSubscription: BridgeObservation?

    /// Call when the login screen appears; balance with `stopLoginObservation()`.
    func startLoginObservation() {
        guard !lifetime.isCancelled else { return }
        dialogs?.startFormDialogs()
        startObservation(\.loginSubscription) { deliver in
            source.setLoginFilePickerRequestHandler { [weak self] request in
                deliver { model in
                    // Keep access material only for this import, without copying the private key to a temp file.
                    model.filePicker.presentFilePicker(
                        for: request, persistent: true, resolveAfterDismissal: true,
                        resolve: { [weak self] id, uri, name, size, token in
                            guard let self, !self.lifetime.isCancelled else { return }
                            self.source.resolveLoginFilePicker(
                                requestId: id, uri: uri, name: name, size: size, accessToken: token)
                        },
                        cancel: { [weak self] id in
                            guard let self, !self.lifetime.isCancelled else { return }
                            self.source.cancelLoginFilePicker(requestId: id)
                        }
                    )
                }
            }
            return source.subscribeLogin(
                onChange: { snapshot in deliver { $0.login = snapshot } },
                onClose: { deliver { $0.complete() } },
                onTwofaRequired: { deliver { $0.twofaActive = true } },
                onTwofaFinished: { deliver { $0.twofaDidSucceed = true } },
                onSsoRequired: { deliver { $0.ssoActive = true } }
            )
        }
    }

    /// Ending both subscriptions drops every callback still queued behind the completion.
    private func complete() {
        filePicker.cancel()
        stopObservation(\.twofaSubscription)
        stopObservation(\.ssoSubscription)
        stopObservation(\.loginSubscription)
        lifetime.cancel()
        loginDidSucceed = true
        twofaDidSucceed = true
        dialogs?.stopFormDialogs()
    }

    func stopLoginObservation() {
        filePicker.cancel()
        stopTwofaObservation()
        stopSsoObservation()
        dialogs?.stopFormDialogs()
        lifetime.cancel()
        stopObservation(\.loginSubscription)
        login = LoginSnapshot.companion.empty
        loginDidSucceed = false
    }

    /// Validation runs in Kotlin and flows back through `login`.
    func setLoginField(id: String, text: String) {
        source.setLoginField(id: id, text: text)
    }

    func selectLoginRegion(key: String) {
        source.selectLoginRegion(key: key)
    }

    /// Invokes a custom-environment item action (header menu / add button).
    func invokeLoginAction(id: String) {
        source.invokeLoginAction(id: id)
    }

    /// Imports a file dropped onto a custom-environment item, such as the client certificate.
    func dropLoginFile(id: String, url: URL) {
        let file = url.fileNameAndSize
        source.dropLoginFile(id: id, uri: url.absoluteString, name: file.name, size: file.size)
    }

    /// Opens the Bitwarden registration page.
    func clickLoginRegister() {
        source.clickLoginRegister()
    }

    /// Opens SSO for the entered email and server; the session then reports `ssoActive`.
    func startSso() {
        source.startSso()
    }

    /// Runs the SSO step. Call when the SSO screen appears; it keeps running under the
    /// 2FA screen, so balance it with `stopSsoObservation()` once the SSO screen is gone.
    func startSsoObservation() {
        guard !lifetime.isCancelled else { return }
        startObservation(\.ssoSubscription, into: \.sso, subscribe: source.subscribeSso)
    }

    func stopSsoObservation() {
        source.stopSso()
        stopObservation(\.ssoSubscription)
        sso = SsoLoginSnapshot.companion.empty
        ssoActive = false
    }

    func setSsoField(id: String, text: String) {
        source.setSsoField(id: id, text: text)
    }

    func unlockSso() {
        source.unlockSso()
    }

    func retrySso() {
        source.retrySso()
    }

    func completeSso(browserId: String, callback: String?, failed: Bool) {
        source.completeSso(browserId: browserId, callback: callback, failed: failed)
    }

    func requestLoginExit(onApproved: @escaping () -> Void) {
        source.requestLoginExit(onApproved: onApproved)
    }

    func answerLoginExit(id: String, discard: Bool) {
        source.answerLoginExit(id: id, discard: discard)
    }

    func submitLogin() {
        source.submitLogin()
    }

    /// Looks up the server published in the DNS records of the email domain; the producer
    /// fills it in and reports the outcome as a message.
    func discoverLoginServer() {
        source.discoverLoginServer()
    }

    /// Runs the 2FA producer for the challenge raised by the login producer. Call when
    /// the 2FA screen appears; balance with `stopTwofaObservation()`.
    func startTwofaObservation() {
        guard !lifetime.isCancelled else { return }
        startObservation(\.twofaSubscription, into: \.twofa, subscribe: source.subscribeTwofa)
    }

    func stopTwofaObservation() {
        source.stopTwofa()
        stopObservation(\.twofaSubscription)
        twofa = TwofaSnapshot.companion.empty
        twofaActive = false
        twofaDidSucceed = false
    }

    func setTwofaCode(text: String) {
        source.setTwofaCode(text: text)
    }

    func selectTwofaProvider(key: String) {
        source.selectTwofaProvider(key: key)
    }

    func toggleTwofaRememberMe(checked: Bool) {
        source.toggleTwofaRememberMe(checked: checked)
    }

    /// Requests a fresh verification email (email / email-new-device providers).
    func resendTwofaCode() {
        source.resendTwofaCode()
    }

    func submitTwofa() {
        source.submitTwofa()
    }

    func submitTwofaYubiKey(token: String) {
        source.submitTwofaYubiKey(token: token)
    }

    /// Opens the web vault in the system browser so the user can finish a 2FA
    /// method not supported in-app (Duo / FIDO2-WebAuthn).
    func openTwofaWebVault() {
        guard let urlString = twofa.webVaultUrl else { return }
        openExternalURL(urlString)
    }
}
