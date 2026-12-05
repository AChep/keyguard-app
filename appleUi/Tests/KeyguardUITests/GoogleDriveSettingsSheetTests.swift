import XCTest
import KeyguardShared
@testable import KeyguardUI

@MainActor
final class GoogleDriveSettingsModelTests: XCTestCase {
    func testDismissedSheetStaysDismissedWhenRepublished() {
        let source = KeePassSourceProbe()
        let model = RemoteSettingsModel(source: source)

        model.receiveGoogleDrive(googleDriveSnapshot(id: "a"))
        XCTAssertEqual(model.googleDrive?.id, "a")
        model.dismissGoogleDrive()
        model.receiveGoogleDrive(googleDriveSnapshot(id: "a"))

        XCTAssertNil(model.googleDrive)
        XCTAssertEqual(source.cancelledGoogleDrive, 1)
        // A new sheet replaces the dismissed one.
        model.receiveGoogleDrive(googleDriveSnapshot(id: "b"))
        XCTAssertEqual(model.googleDrive?.id, "b")
    }

    func testClearClosesTheSheet() {
        let model = RemoteSettingsModel(source: KeePassSourceProbe())

        model.receiveGoogleDrive(googleDriveSnapshot(id: "a"))
        model.clear()

        XCTAssertNil(model.googleDrive)
    }

    func testPickerActionsReachTheProducer() {
        let source = KeePassSourceProbe()
        let model = RemoteSettingsModel(source: source)

        model.pickGoogleDriveFile(sessionId: "a")
        model.cancelGoogleDrivePicker(sessionId: "a")

        XCTAssertEqual(source.pickedGoogleDrive, 1)
        XCTAssertEqual(source.cancelledGoogleDrivePicker, 1)
    }
}

/// A signed-in sheet that picks a backup folder.
@MainActor
func googleDriveSnapshot(
    id: String,
    folderName: String = "Keyguard backups",
    folderRevision: Int32 = 0
) -> GoogleDriveSettingsSnapshot {
    GoogleDriveSettingsSnapshot(
        id: id, purpose: "Folder", keePassMode: "Open", signedIn: true,
        accountEmail: "user@example.com", accountName: "User", canSignIn: true,
        browserId: nil, browserUrl: nil, callbackScheme: nil,
        folderName: TextFieldSnapshot(
            id: "google_drive.folder_name", text: folderName, textRevision: folderRevision,
            placeholder: nil, error: nil, vlType: nil, vlText: nil, editable: true),
        fileName: nil,
        itemsState: "Loaded", itemsError: nil,
        items: [
            GoogleDriveItemSnapshot(
                key: "f1", title: "Keyguard backups", text: nil, isFolder: true,
                selected: folderName == "Keyguard backups"),
            GoogleDriveItemSnapshot(
                key: "f2", title: "Backups", text: nil, isFolder: true, selected: folderName == "Backups"),
        ],
        canPick: false, pickerUrl: nil,
        isBusy: false, canSave: true)
}

#if os(iOS)
import SwiftUI
import UIKit

@MainActor
final class GoogleDriveSettingsSheetTests: XCTestCase {
    func testFolderFieldAdoptsANameThatTheSheetSets() async throws {
        let source = KeePassSourceProbe()
        let model = KeePassLoginModel(source: source)
        model.startKeePassLoginObservation()
        source.publishGoogleDrive(googleDriveSnapshot(id: "drive"))
        try await Task.sleep(for: .milliseconds(30))
        let host = UIHostingController(rootView: content(model))
        let window = makeWindow(host, size: CGSize(width: 390, height: 844))
        defer { window.isHidden = true; model.stopKeePassLoginObservation() }
        await settle(host.view)
        XCTAssertEqual(try folderField(in: host.view).text, "Keyguard backups")

        // Tapping a folder sets the name with a new revision.
        source.publishGoogleDrive(googleDriveSnapshot(id: "drive", folderName: "Backups", folderRevision: 1))
        await settle(host.view)

        XCTAssertEqual(try folderField(in: host.view).text, "Backups")
    }

    private func content(_ model: KeePassLoginModel) -> some View {
        GoogleDriveSettingsSheet(sessionId: "drive")
            .environment(model.remoteSettings)
            .environment(
                NotificationsModel(
                    observeMessages: { _ in BridgeObservation(cancel: {}) },
                    scheduleDismiss: { _, _ in BridgeObservation(cancel: {}) }))
    }

    private func makeWindow(_ host: UIViewController, size: CGSize) -> UIWindow {
        let scene = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first
        let window = scene.map { UIWindow(windowScene: $0) } ?? UIWindow()
        window.frame = CGRect(origin: .zero, size: size)
        window.rootViewController = host
        window.makeKeyAndVisible()
        return window
    }

    private func folderField(in view: UIView) throws -> UITextField {
        let fields = descendants(view).compactMap { $0 as? UITextField }
        return try XCTUnwrap(fields.first { $0.placeholder == L10n.folder })
    }

    private func descendants(_ view: UIView) -> [UIView] { view.subviews.flatMap { [$0] + descendants($0) } }

    private func settle(_ view: UIView) async {
        view.setNeedsLayout()
        view.layoutIfNeeded()
        try? await Task.sleep(for: .milliseconds(500))
        view.layoutIfNeeded()
    }
}
#endif
