import Foundation
import KeyguardShared
import XCTest
@testable import KeyguardUI

final class LoginSessionModelTests: XCTestCase {
    @MainActor
    func testAccountCancelAndDiscardGoThroughTheLoginSession() async throws {
        let source = BitwardenSourceProbe()
        let model = source.makeModel()
        let form = AccountLoginForm.bitwarden(model)
        model.startLoginObservation()
        form.requestExit { XCTFail("Still waiting for confirmation") }
        source.publish(login("draft@example.test", exitId: "question"))
        try await settle()
        XCTAssertTrue(form.hasUnsavedChanges)
        form.answerExit(id: try XCTUnwrap(form.exitId), discard: true)
        XCTAssertEqual(source.actions, ["exit", "exit-question-true"])
    }

    @MainActor
    func testKeePassExitAndDiscardGoThroughTheLoginSession() async throws {
        let source = KeePassSourceProbe()
        let model = KeePassLoginModel(source: source)
        let form = AccountLoginForm.keepass(model)
        XCTAssertFalse(form.hasUnsavedChanges)
        XCTAssertNil(form.exitId)
        var approved = false
        form.requestExit { approved = true }
        XCTAssertTrue(approved)
        model.startKeePassLoginObservation()
        source.publish(
            KeePassLoginSnapshot(
                tabs: [], locations: [], dbFile: nil, canClearDbFile: false, keyFile: nil, canClearKeyFile: false,
                password: KeePassLoginSnapshot.companion.empty.password, canSubmit: false, isLoading: false,
                hasUnsavedChanges: true, exitId: "question"))
        try await settle()
        XCTAssertTrue(form.hasUnsavedChanges)
        form.answerExit(id: try XCTUnwrap(form.exitId), discard: true)
        XCTAssertEqual(source.actions, ["exit", "exit-question-true"])
    }

    @MainActor
    func testBitwardenFormsKeepDraftsActionsAndTwofaCompletionIndependent() async throws {
        let a = BitwardenSourceProbe()
        let b = BitwardenSourceProbe()
        let first = a.makeModel()
        let second = b.makeModel()
        first.startLoginObservation()
        second.startLoginObservation()
        first.startLoginObservation()
        a.publish(login("first@example.test"))
        b.publish(login("second@example.test"))
        a.requireTwofa()
        try await settle()
        first.startTwofaObservation()
        first.setTwofaCode(text: "123456")
        second.setLoginField(id: "email", text: "changed@example.test")
        XCTAssertEqual(a.loginStarts, 1)
        XCTAssertEqual(a.twofaStarts, 1)
        XCTAssertEqual(a.actions, ["code:123456"])
        XCTAssertEqual(b.actions, ["email:changed@example.test"])
        XCTAssertTrue(first.twofaActive)
        XCTAssertFalse(second.twofaActive)
        XCTAssertEqual(first.login.email.text, "first@example.test")
        XCTAssertEqual(second.login.email.text, "second@example.test")
        // The native session sends parent completion for either password-only or 2FA success.
        a.complete()
        try await settle()
        XCTAssertTrue(first.loginDidSucceed)
        XCTAssertTrue(first.twofaDidSucceed)
        XCTAssertFalse(second.loginDidSucceed)
        first.stopLoginObservation()
        XCTAssertEqual(a.loginCancellations, 1)
        XCTAssertEqual(a.twofaCancellations, 1)
        XCTAssertEqual(a.closes, 1)
        XCTAssertEqual(b.closes, 0)
        XCTAssertEqual(second.login.email.text, "second@example.test")
        second.stopLoginObservation()
    }

    @MainActor
    func testDismissedLoginCannotDeliverQueuedChallengeOrSuccessToReplacement() async throws {
        let old = BitwardenSourceProbe()
        let presentation = FormPresentation<AccountLoginForm>()
        let first = old.makeModel()
        presentation.start { .bitwarden(first) }
        first.startLoginObservation()
        old.publish(login("old@example.test"))
        old.requireTwofa()
        old.complete()
        old.publishFile?(
            AddFilePickerRequest(requestId: "late", kind: .openDocument, mimeTypes: [], suggestedName: nil))
        presentation.close()
        let fresh = BitwardenSourceProbe()
        let next = fresh.makeModel()
        presentation.start { .bitwarden(next) }
        next.startLoginObservation()
        fresh.publish(login("new@example.test"))
        try await settle()
        old.requireTwofa()
        old.complete()
        try await settle()
        XCTAssertEqual(first.login.email.text, "")
        XCTAssertFalse(first.twofaActive)
        XCTAssertFalse(first.loginDidSucceed)
        XCTAssertNil(first.filePicker.pendingFilePicker)
        XCTAssertEqual(next.login.email.text, "new@example.test")
        XCTAssertFalse(next.twofaActive)
        XCTAssertFalse(next.loginDidSucceed)
        XCTAssertEqual(old.closes, 1)
        presentation.close()
    }

    @MainActor
    func testBackingOutOfTwofaPreservesLoginAndRejectsOldChildUpdates() async throws {
        let source = BitwardenSourceProbe()
        let model = source.makeModel()
        model.startLoginObservation()
        source.publish(login("draft@example.test"))
        source.requireTwofa()
        try await settle()
        model.startTwofaObservation()
        model.stopTwofaObservation()
        source.publishTwofa(twofa("old challenge"))
        model.startLoginObservation()
        try await settle()
        XCTAssertEqual(model.login.email.text, "draft@example.test")
        XCTAssertFalse(model.twofaActive)
        XCTAssertNil(model.twofa.emailNote)
        XCTAssertEqual(source.loginStarts, 1)
        XCTAssertEqual(source.loginCancellations, 0)
        model.stopLoginObservation()
    }

    @MainActor
    func testKeePassOwnsWebDavCompletionAndQueuedPickerRequests() async throws {
        let a = KeePassSourceProbe()
        let b = KeePassSourceProbe()
        let first = KeePassLoginModel(source: a)
        let second = KeePassLoginModel(source: b)
        first.startKeePassLoginObservation()
        second.startKeePassLoginObservation()
        first.startKeePassLoginObservation()
        a.publishWebDav(webdav("first"))
        b.publishWebDav(webdav("second"))
        try await settle()
        XCTAssertEqual(a.starts, 1)
        XCTAssertEqual(first.remoteSettings.webDav?.id, "first")
        XCTAssertEqual(second.remoteSettings.webDav?.id, "second")
        first.remoteSettings.dismissWebDav()
        a.publishWebDav(webdav("first"))
        try await settle()
        XCTAssertNil(first.remoteSettings.webDav)
        a.publishWebDav(webdav("new"))
        try await settle()
        XCTAssertEqual(first.remoteSettings.webDav?.id, "new")
        a.publishFile?(
            KeePassFilePickerRequest(requestId: "late", kind: .openDocument, mimeTypes: [], suggestedName: nil))
        first.stopKeePassLoginObservation()
        a.complete()
        try await settle()
        XCTAssertNil(first.filePicker.pendingFilePicker)
        XCTAssertNil(first.remoteSettings.webDav)
        XCTAssertFalse(first.keepassDidSucceed)
        XCTAssertEqual(a.closes, 1)
        XCTAssertEqual(b.closes, 0)
        XCTAssertEqual(second.remoteSettings.webDav?.id, "second")
        b.complete()
        try await settle()
        XCTAssertTrue(second.keepassDidSucceed)
        XCTAssertNil(second.remoteSettings.webDav)
        second.stopKeePassLoginObservation()
    }

    @MainActor
    func testKeePassOwnsS3SheetLifecycle() async throws {
        let source = KeePassSourceProbe()
        let model = KeePassLoginModel(source: source)
        model.startKeePassLoginObservation()
        source.publishS3(s3("first"))
        try await settle()
        XCTAssertEqual(model.remoteSettings.s3?.id, "first")
        model.remoteSettings.dismissS3()
        XCTAssertEqual(source.cancelledS3, 1)
        source.publishS3(s3("first"))
        try await settle()
        XCTAssertNil(model.remoteSettings.s3)
        source.publishS3(s3("new"))
        try await settle()
        XCTAssertEqual(model.remoteSettings.s3?.id, "new")
        source.complete()
        try await settle()
        XCTAssertNil(model.remoteSettings.s3)
        XCTAssertTrue(model.keepassDidSucceed)
        model.stopKeePassLoginObservation()
    }

    @MainActor
    func testCompletionRejectsCallbacksBeforeThePresentationFinishesDismissing() async throws {
        let bitwarden = BitwardenSourceProbe()
        let login = bitwarden.makeModel()
        login.startLoginObservation()
        bitwarden.complete()
        try await settle()
        bitwarden.requireTwofa()
        bitwarden.publishFile?(
            AddFilePickerRequest(requestId: "late", kind: .openDocument, mimeTypes: [], suggestedName: nil))
        let keepass = KeePassSourceProbe()
        let database = KeePassLoginModel(source: keepass)
        database.startKeePassLoginObservation()
        keepass.complete()
        try await settle()
        keepass.publishWebDav(webdav("late"))
        keepass.publishFile?(
            KeePassFilePickerRequest(requestId: "late", kind: .openDocument, mimeTypes: [], suggestedName: nil))
        try await settle()
        XCTAssertFalse(login.twofaActive)
        XCTAssertTrue(login.loginDidSucceed)
        XCTAssertNil(login.filePicker.pendingFilePicker)
        XCTAssertNil(database.remoteSettings.webDav)
        XCTAssertNil(database.filePicker.pendingFilePicker)
        XCTAssertTrue(database.keepassDidSucceed)
        XCTAssertEqual(bitwarden.closes, 1)
        XCTAssertEqual(keepass.closes, 1)
        login.stopLoginObservation()
        database.stopKeePassLoginObservation()
    }

    @MainActor
    func testReleasingLoginClosesParentAndTwofaWithoutRetainingTheModel() {
        let source = BitwardenSourceProbe()
        var model: BitwardenLoginModel? = source.makeModel()
        model?.startLoginObservation()
        model?.startTwofaObservation()
        weak var released = model
        model = nil
        XCTAssertNil(released)
        XCTAssertEqual(source.closes, 1)
        XCTAssertEqual(source.loginCancellations, 1)
        XCTAssertEqual(source.twofaCancellations, 1)
    }

    @MainActor
    func testServerDiscoveryActionRoutesToTheSource() async throws {
        let source = BitwardenSourceProbe()
        let model = source.makeModel()
        model.startLoginObservation()
        let discovery = LoginServerDiscoverySnapshot(isLoading: false, enabled: true)
        source.publish(login("user@example.test", serverDiscovery: discovery))
        try await settle()
        XCTAssertEqual(model.login.serverDiscovery?.enabled, true)
        model.discoverLoginServer()
        XCTAssertEqual(source.actions, ["discovery.lookup"])
    }

    @MainActor
    func testSsoStepRunsUntilPoppedAndItsTwofaReturnsToUnlock() async throws {
        let source = BitwardenSourceProbe()
        let model = source.makeModel()
        model.startLoginObservation()
        model.startSso()
        source.requireSso()
        try await settle()
        XCTAssertTrue(model.ssoActive)
        model.startSsoObservation()
        model.startSsoObservation()
        source.publishSso(ssoUnlock())
        source.requireTwofa()
        try await settle()
        XCTAssertEqual(source.ssoStarts, 1)
        XCTAssertTrue(model.twofaActive)
        // The SSO step reports its own 2FA success; the login stays open for the vault unlock.
        source.finishTwofa()
        try await settle()
        XCTAssertTrue(model.twofaDidSucceed)
        XCTAssertFalse(model.loginDidSucceed)
        XCTAssertNotNil(model.sso.password)
        model.setSsoField(id: "sso.password", text: "secret")
        model.unlockSso()
        model.retrySso()
        model.stopSsoObservation()
        XCTAssertFalse(model.ssoActive)
        XCTAssertNil(model.sso.password)
        XCTAssertEqual(source.ssoCancellations, 1)
        XCTAssertEqual(source.ssoStops, 1)
        XCTAssertEqual(source.actions, ["sso.start", "sso.password:secret", "sso.unlock", "sso.retry"])
        model.stopLoginObservation()
    }

    @MainActor
    func testSsoRootCompletesThePresentation() async throws {
        let source = BitwardenSourceProbe()
        source.startsWithSso = true
        let model = source.makeModel()
        XCTAssertTrue(model.startsWithSso)
        model.startLoginObservation()
        model.startSsoObservation()
        source.publishSso(ssoUnlock())
        try await settle()
        XCTAssertFalse(model.ssoActive)
        source.complete()
        try await settle()
        XCTAssertTrue(model.loginDidSucceed)
        XCTAssertEqual(source.ssoCancellations, 1)
        model.stopLoginObservation()
    }

    private func ssoUnlock() -> SsoLoginSnapshot {
        SsoLoginSnapshot(
            browserId: nil, browserUrl: nil, password: .companion.empty(id: "sso.password"),
            isLoading: false, canUnlock: false, canRetry: false)
    }

    private func login(
        _ email: String, serverDiscovery: LoginServerDiscoverySnapshot? = nil, exitId: String? = nil
    ) -> LoginSnapshot {
        LoginSnapshot(
            email: TextFieldSnapshot(
                id: "email", text: email, textRevision: 0, placeholder: nil, error: nil, vlType: nil, vlText: nil,
                editable: true),
            password: .companion.empty(id: "password"), clientSecret: nil, regions: [], showCustomEnv: false,
            items: [], isLoading: false, canLogin: true, canRegister: true, serverDiscovery: serverDiscovery,
            canSso: true, hasUnsavedChanges: exitId != nil, exitId: exitId
        )
    }

    private func twofa(_ note: String) -> TwofaSnapshot {
        TwofaSnapshot(
            providers: [], kind: .email, code: nil, emailNote: note, canResend: false,
            rememberMe: false, rememberMeEnabled: false, fallbackTitle: nil, webVaultUrl: nil,
            primaryActionText: nil, canSubmit: false, isLoading: false)
    }

    private func webdav(_ id: String) -> WebDavSettingsSnapshot {
        WebDavSettingsSnapshot(
            id: id, purpose: "KeePassDatabase", url: "https://example.test/\(id).kdbx", username: id, password: "draft",
            errorKind: nil,
            isTestingConnection: false)
    }

    private func s3(_ id: String) -> S3SettingsSnapshot {
        S3SettingsSnapshot(
            id: id, purpose: "KeePassDatabase", endpoint: "", region: "", bucket: "vaults", key: "\(id).kdbx",
            accessKeyId: "AKID",
            secretAccessKey: "draft", pathStyle: true, errorKind: nil, isTestingConnection: false,
            fieldErrors: [], validationRequest: 0, validationField: nil)
    }

    @MainActor
    private func settle() async throws { try await Task.sleep(for: .milliseconds(20)) }
}

@MainActor
private final class BitwardenSourceProbe: BitwardenLoginSource {
    var publishFile: ((AddFilePickerRequest) -> Void)?
    func setLoginFilePickerRequestHandler(handler: ((AddFilePickerRequest) -> Void)?) { publishFile = handler }
    func resolveLoginFilePicker(requestId: String, uri: String, name: String?, size: Int64, accessToken: String?) {}
    func cancelLoginFilePicker(requestId: String) {}

    var publish: (LoginSnapshot) -> Void = { _ in }
    var publishTwofa: (TwofaSnapshot) -> Void = { _ in }
    var publishSso: (SsoLoginSnapshot) -> Void = { _ in }
    var complete: () -> Void = {}
    var requireTwofa: () -> Void = {}
    var finishTwofa: () -> Void = {}
    var requireSso: () -> Void = {}
    var startsWithSso = false
    var loginStarts = 0
    var twofaStarts = 0
    var ssoStarts = 0
    var loginCancellations = 0
    var twofaCancellations = 0
    var ssoCancellations = 0
    var ssoStops = 0
    var closes = 0
    var actions: [String] = []

    func makeModel() -> BitwardenLoginModel { BitwardenLoginModel(source: self, openExternalURL: { _ in }) }
    func subscribeLogin(
        onChange: @escaping (LoginSnapshot) -> Void, onClose: @escaping () -> Void,
        onTwofaRequired: @escaping () -> Void, onTwofaFinished: @escaping () -> Void,
        onSsoRequired: @escaping () -> Void
    ) -> BridgeObservation {
        loginStarts += 1
        publish = onChange
        complete = onClose
        requireTwofa = onTwofaRequired
        finishTwofa = onTwofaFinished
        requireSso = onSsoRequired
        return BridgeObservation(cancel: { [weak self] in self?.loginCancellations += 1 })
    }
    func subscribeSso(onChange: @escaping (SsoLoginSnapshot) -> Void) -> BridgeObservation {
        ssoStarts += 1
        publishSso = onChange
        return BridgeObservation(cancel: { [weak self] in self?.ssoCancellations += 1 })
    }
    func stopSso() { ssoStops += 1 }
    func subscribeTwofa(onChange: @escaping (TwofaSnapshot) -> Void) -> BridgeObservation {
        twofaStarts += 1
        publishTwofa = onChange
        return BridgeObservation(cancel: { [weak self] in self?.twofaCancellations += 1 })
    }
    func close() { closes += 1 }
    func stopTwofa() {}
    func setLoginField(id: String, text: String) { actions.append("\(id):\(text)") }
    func setTwofaCode(text: String) { actions.append("code:\(text)") }
    func selectLoginRegion(key: String) {}
    func invokeLoginAction(id: String) {}
    func dropLoginFile(id: String, uri: String, name: String?, size: Int64) {}
    func clickLoginRegister() {}
    func startSso() { actions.append("sso.start") }
    func setSsoField(id: String, text: String) { actions.append("\(id):\(text)") }
    func unlockSso() { actions.append("sso.unlock") }
    func retrySso() { actions.append("sso.retry") }
    func completeSso(browserId: String, callback: String?, failed: Bool) {}
    func requestLoginExit(onApproved: @escaping () -> Void) { actions.append("exit") }
    func answerLoginExit(id: String, discard: Bool) { actions.append("exit-\(id)-\(discard)") }
    func submitLogin() {}
    func discoverLoginServer() { actions.append("discovery.lookup") }
    func selectTwofaProvider(key: String) {}
    func toggleTwofaRememberMe(checked: Bool) {}
    func resendTwofaCode() {}
    func submitTwofa() {}
    func submitTwofaYubiKey(token: String) {}
}

@MainActor
final class KeePassSourceProbe: KeePassLoginSource, RemoteSettingsSource {
    var publish: (KeePassLoginSnapshot) -> Void = { _ in }
    var publishWebDav: (WebDavSettingsSnapshot?) -> Void = { _ in }
    var publishS3: (S3SettingsSnapshot?) -> Void = { _ in }
    var publishGoogleDrive: (GoogleDriveSettingsSnapshot?) -> Void = { _ in }
    var cancelledS3 = 0
    var cancelledGoogleDrive = 0
    var pickedGoogleDrive = 0
    var cancelledGoogleDrivePicker = 0
    var publishFile: ((KeePassFilePickerRequest) -> Void)?
    var complete: () -> Void = {}
    var starts = 0
    var closes = 0
    var actions: [String] = []
    func subscribe(
        onChange: @escaping (KeePassLoginSnapshot) -> Void, onClose: @escaping () -> Void,
        onWebDavChange: @escaping (WebDavSettingsSnapshot?) -> Void,
        onS3Change: @escaping (S3SettingsSnapshot?) -> Void,
        onGoogleDriveChange: @escaping (GoogleDriveSettingsSnapshot?) -> Void
    ) -> BridgeObservation {
        starts += 1
        publish = onChange
        complete = onClose
        publishWebDav = onWebDavChange
        publishS3 = onS3Change
        publishGoogleDrive = onGoogleDriveChange
        return BridgeObservation(cancel: {})
    }
    func close() { closes += 1 }
    func selectKeePassTab(key: String) {}
    func selectKeePassLocation(key: String) {}
    func pickKeePassDbFile() {}
    func clearKeePassDbFile() {}
    func pickKeePassKeyFile() {}
    func clearKeePassKeyFile() {}
    func setKeePassPassword(text: String) {}
    func requestLoginExit(onApproved: @escaping () -> Void) {
        actions.append("exit")
        onApproved()
    }
    func answerLoginExit(id: String, discard: Bool) { actions.append("exit-\(id)-\(discard)") }
    func submitKeePassLogin() {}
    var remoteSettings: any RemoteSettingsSource { self }
    func setWebDavField(sessionId: String, id: String, text: String) {}
    func submitWebDavSettings(sessionId: String) {}
    func testWebDavConnection(sessionId: String) {}
    func cancelWebDavSettings() {}
    func setS3Field(sessionId: String, id: String, text: String) {}
    func blurS3Field(sessionId: String, id: String) {}
    func setS3PathStyle(sessionId: String, value: Bool) {}
    func submitS3Settings(sessionId: String) {}
    func testS3Connection(sessionId: String) {}
    func cancelS3Settings() { cancelledS3 += 1 }
    func setGoogleDriveField(sessionId: String, id: String, text: String) {}
    func signInGoogleDrive(sessionId: String) {}
    func completeGoogleDriveSignIn(sessionId: String, browserId: String, callback: String?, failed: Bool) {}
    func selectGoogleDriveItem(sessionId: String, key: String) {}
    func retryGoogleDriveItems(sessionId: String) {}
    func pickGoogleDriveFile(sessionId: String) { pickedGoogleDrive += 1 }
    func cancelGoogleDrivePicker(sessionId: String) { cancelledGoogleDrivePicker += 1 }
    func submitGoogleDriveSettings(sessionId: String) {}
    func cancelGoogleDriveSettings() { cancelledGoogleDrive += 1 }
    func setKeePassFilePickerRequestHandler(handler: ((KeePassFilePickerRequest) -> Void)?) { publishFile = handler }
    func resolveKeePassFilePicker(requestId: String, uri: String, name: String?, size: Int64, accessToken: String?) {}
    func cancelKeePassFilePicker(requestId: String) {}
}
