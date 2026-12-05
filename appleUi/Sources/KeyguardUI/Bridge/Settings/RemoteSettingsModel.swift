import Foundation
import Observation
import KeyguardShared

/// The WebDAV, S3 and Google Drive settings sheets a shared producer opened. Every call echoes the
/// sheet id, so a dismissed sheet never edits its replacement.
@MainActor
protocol RemoteSettingsSource: AnyObject {
    func setWebDavField(sessionId: String, id: String, text: String)
    func submitWebDavSettings(sessionId: String)
    func testWebDavConnection(sessionId: String)
    func cancelWebDavSettings()
    func setS3Field(sessionId: String, id: String, text: String)
    func blurS3Field(sessionId: String, id: String)
    func setS3PathStyle(sessionId: String, value: Bool)
    func submitS3Settings(sessionId: String)
    func testS3Connection(sessionId: String)
    func cancelS3Settings()
    func setGoogleDriveField(sessionId: String, id: String, text: String)
    func signInGoogleDrive(sessionId: String)
    func completeGoogleDriveSignIn(sessionId: String, browserId: String, callback: String?, failed: Bool)
    func selectGoogleDriveItem(sessionId: String, key: String)
    func retryGoogleDriveItems(sessionId: String)
    func pickGoogleDriveFile(sessionId: String)
    func cancelGoogleDrivePicker(sessionId: String)
    func submitGoogleDriveSettings(sessionId: String)
    func cancelGoogleDriveSettings()
}

extension RemoteSettingsSheets: RemoteSettingsSource {}

/// The open WebDAV, S3 and Google Drive settings sheets of one presentation: the remote database of
/// a KeePass sign-in, or the backup location of an import or of the backup wizard.
@MainActor
@Observable
final class RemoteSettingsModel {
    @ObservationIgnored private let source: any RemoteSettingsSource

    @ObservationIgnored private var dismissedWebDavId: String?
    private(set) var webDav: WebDavSettingsSnapshot?

    @ObservationIgnored private var dismissedS3Id: String?
    private(set) var s3: S3SettingsSnapshot?

    @ObservationIgnored private var dismissedGoogleDriveId: String?
    private(set) var googleDrive: GoogleDriveSettingsSnapshot?

    init(source: any RemoteSettingsSource) {
        self.source = source
    }

    /// A sheet dismissed here stays dismissed, even if its producer publishes it once more.
    func receiveWebDav(_ snapshot: WebDavSettingsSnapshot?) {
        if let snapshot, snapshot.id == dismissedWebDavId { return }
        webDav = snapshot
    }

    func receiveS3(_ snapshot: S3SettingsSnapshot?) {
        if let snapshot, snapshot.id == dismissedS3Id { return }
        s3 = snapshot
    }

    func receiveGoogleDrive(_ snapshot: GoogleDriveSettingsSnapshot?) {
        if let snapshot, snapshot.id == dismissedGoogleDriveId { return }
        googleDrive = snapshot
    }

    func clear() {
        webDav = nil
        s3 = nil
        googleDrive = nil
    }

    /// `id` is "url", "username" or "password".
    func setWebDavField(sessionId: String, id: String, text: String) {
        source.setWebDavField(sessionId: sessionId, id: id, text: text)
    }

    /// Validates and saves the WebDAV settings; the producer then delivers the location to
    /// whoever opened the sheet, and the sheet dismisses via `webDav`.
    func submitWebDavSettings(sessionId: String) {
        source.submitWebDavSettings(sessionId: sessionId)
    }

    /// Validates the settings and pings the server; the result arrives as a toast.
    func testWebDavConnection(sessionId: String) {
        source.testWebDavConnection(sessionId: sessionId)
    }

    func dismissWebDav() {
        dismissedWebDavId = webDav?.id
        webDav = nil
        source.cancelWebDavSettings()
    }

    /// `id` is "endpoint", "region", "bucket", "key", "accessKeyId" or "secretAccessKey".
    func setS3Field(sessionId: String, id: String, text: String) {
        source.setS3Field(sessionId: sessionId, id: id, text: text)
    }

    func blurS3Field(sessionId: String, id: String) {
        source.blurS3Field(sessionId: sessionId, id: id)
    }

    func setS3PathStyle(sessionId: String, value: Bool) {
        source.setS3PathStyle(sessionId: sessionId, value: value)
    }

    /// Validates and saves the S3 settings; the producer then delivers the location to whoever
    /// opened the sheet, and the sheet dismisses via `s3`.
    func submitS3Settings(sessionId: String) {
        source.submitS3Settings(sessionId: sessionId)
    }

    /// Validates the settings and reads the object (or probes its folder); the result arrives as a toast.
    func testS3Connection(sessionId: String) {
        source.testS3Connection(sessionId: sessionId)
    }

    func dismissS3() {
        dismissedS3Id = s3?.id
        s3 = nil
        source.cancelS3Settings()
    }

    /// `id` is the id of the field's snapshot.
    func setGoogleDriveField(sessionId: String, id: String, text: String) {
        source.setGoogleDriveField(sessionId: sessionId, id: id, text: text)
    }

    /// Signs in, or switches the account; the sheet then opens the browser.
    func signInGoogleDrive(sessionId: String) {
        source.signInGoogleDrive(sessionId: sessionId)
    }

    func completeGoogleDriveSignIn(sessionId: String, browserId: String, callback: String?, failed: Bool) {
        source.completeGoogleDriveSignIn(
            sessionId: sessionId, browserId: browserId, callback: callback, failed: failed)
    }

    /// Picks a folder, or opens a database.
    func selectGoogleDriveItem(sessionId: String, key: String) {
        source.selectGoogleDriveItem(sessionId: sessionId, key: key)
    }

    func retryGoogleDriveItems(sessionId: String) {
        source.retryGoogleDriveItems(sessionId: sessionId)
    }

    /// Opens Google's file picker; the sheet then opens its page.
    func pickGoogleDriveFile(sessionId: String) {
        source.pickGoogleDriveFile(sessionId: sessionId)
    }

    /// The page of the picker closed without a pick.
    func cancelGoogleDrivePicker(sessionId: String) {
        source.cancelGoogleDrivePicker(sessionId: sessionId)
    }

    /// Finds or creates the folder; the producer then delivers the location to whoever opened
    /// the sheet, and the sheet dismisses via `googleDrive`.
    func submitGoogleDriveSettings(sessionId: String) {
        source.submitGoogleDriveSettings(sessionId: sessionId)
    }

    func dismissGoogleDrive() {
        dismissedGoogleDriveId = googleDrive?.id
        googleDrive = nil
        source.cancelGoogleDriveSettings()
    }
}
