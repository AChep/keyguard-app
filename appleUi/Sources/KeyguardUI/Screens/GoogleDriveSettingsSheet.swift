import SwiftUI
import KeyguardShared

/// Signs in to Google Drive, then picks a folder for backups, or the folder and name of a new KeePass
/// database, or a database to open. Keyguard sees only the files that it created, and those that the
/// user picks in Google's file picker.
struct GoogleDriveSettingsSheet: View {
    let sessionId: String
    @Environment(RemoteSettingsModel.self) private var model
    @State private var browser = SsoBrowserSession()

    private var drive: GoogleDriveSettingsSnapshot? {
        model.googleDrive.flatMap { $0.id == sessionId ? $0 : nil }
    }

    private var isDatabase: Bool { drive?.purpose == "KeePassDatabase" }

    /// An existing database opens by tapping it, so the sheet has no save action.
    private var isOpeningDatabase: Bool { isDatabase && drive?.keePassMode == "Open" }

    var body: some View {
        ModalSheet(
            title: L10n.googleDriveSettingsHeaderTitle,
            width: 460,
            height: 600,
            detents: [.large],
            dismissLabel: L10n.cancel
        ) {
            Form {
                Section {
                    accountRow
                } footer: {
                    Text(L10n.googleDriveSettingsNote)
                }
                if let drive, drive.signedIn {
                    if drive.canPick || drive.pickerUrl != nil {
                        pickSection(drive)
                    }
                    if drive.folderName != nil || drive.fileName != nil {
                        nameSection(drive)
                    }
                    itemsSection(drive)
                }
            }
            .formStyle(.grouped)
        } actions: {
            if !isOpeningDatabase {
                Button(L10n.save) {
                    model.submitGoogleDriveSettings(sessionId: sessionId)
                }
                .keyboardShortcut(.defaultAction)
                .disabled(drive?.canSave != true)
            }
        }
        .background(
            SsoBrowserAnchor(session: browser)
                .frame(width: 0, height: 0)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
        )
        .onChange(of: drive?.browserId, initial: true) { _, id in
            guard let id, let url = drive?.browserUrl, let scheme = drive?.callbackScheme else {
                browser.cancel()
                return
            }
            browser.start(id: id, url: url, callbackScheme: scheme) { callback, failed in
                model.completeGoogleDriveSignIn(
                    sessionId: sessionId, browserId: id, callback: callback, failed: failed)
            }
        }
        .onChange(of: drive?.pickerUrl, initial: true) { old, url in
            guard let url, let scheme = drive?.callbackScheme else {
                if let old { browser.cancel(id: old) }
                return
            }
            // The pick reaches the app directly, and the page then redirects to the scheme; a
            // session that ends without that redirect cancels the pick.
            browser.start(id: url, url: url, callbackScheme: scheme, ephemeral: true) { callback, _ in
                if callback == nil {
                    model.cancelGoogleDrivePicker(sessionId: sessionId)
                }
            }
        }
        .onDisappear { browser.cancel() }
        // Sign-in and listing failures arrive on the message bus; the presenting
        // sheet's overlay is behind this nested modal.
        .appToastOverlay()
    }

    @ViewBuilder
    private var accountRow: some View {
        if let drive, drive.signedIn {
            HStack {
                Label {
                    VStack(alignment: .leading) {
                        Text(drive.accountName ?? drive.accountEmail ?? "")
                        if drive.accountName != nil, let email = drive.accountEmail {
                            Text(email).font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                } icon: {
                    Image(systemName: "person.crop.circle")
                }
                Spacer()
                Button {
                    model.signInGoogleDrive(sessionId: sessionId)
                } label: {
                    Label(L10n.googleDriveSettingsSwitchAccount, systemImage: "arrow.left.arrow.right.circle")
                        .labelStyle(.iconOnly)
                }
                .buttonStyle(.borderless)
                .help(L10n.googleDriveSettingsSwitchAccount)
                .disabled(!drive.canSignIn)
                .accessibilityIdentifier("googleDrive.switchAccount")
            }
        } else {
            Button(L10n.googleDriveSettingsSignIn) {
                model.signInGoogleDrive(sessionId: sessionId)
            }
            .disabled(drive?.canSignIn != true)
            .accessibilityIdentifier("googleDrive.signIn")
        }
    }

    /// Google's file picker opens a database that another app created.
    private func pickSection(_ drive: GoogleDriveSettingsSnapshot) -> some View {
        Section {
            Button {
                model.pickGoogleDriveFile(sessionId: sessionId)
            } label: {
                Label {
                    VStack(alignment: .leading) {
                        Text(L10n.googleDriveSettingsPickFile)
                        Text(L10n.googleDriveSettingsPickFileText)
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    }
                } icon: {
                    Image(systemName: "externaldrive.badge.plus")
                }
            }
            .disabled(!drive.canPick)
            .accessibilityIdentifier("googleDrive.pick")
        }
    }

    private func nameSection(_ drive: GoogleDriveSettingsSnapshot) -> some View {
        Section {
            if let field = drive.folderName {
                nameField(field, label: L10n.folder)
            }
            if let field = drive.fileName {
                nameField(field, label: L10n.databaseName)
            }
        } footer: {
            Text(L10n.googleDriveSettingsFolderNote)
        }
    }

    private func nameField(_ field: TextFieldSnapshot, label: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(label).font(.subheadline).foregroundStyle(.secondary).accessibilityHidden(true)
            BridgedTextField(
                label: label,
                text: field.text,
                textRevision: field.textRevision,
                secure: false,
                send: { text in model.setGoogleDriveField(sessionId: sessionId, id: field.id, text: text) },
                style: .automatic
            )
            .accessibilityIdentifier(field.id)
            .accessibilityHint(field.error ?? "")
            .disabled(!field.editable)
            if let error = field.error {
                Label(error, systemImage: "exclamationmark.triangle")
                    .font(.footnote)
                    .foregroundStyle(.red)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    @ViewBuilder
    private func itemsSection(_ drive: GoogleDriveSettingsSnapshot) -> some View {
        Section {
            switch drive.itemsState {
            case "Loading":
                ProgressView()
                    .frame(maxWidth: .infinity)
            case "Failed":
                VStack(alignment: .leading, spacing: 8) {
                    Label(drive.itemsError ?? "", systemImage: "exclamationmark.triangle")
                        .foregroundStyle(.red)
                    Button(L10n.retry) {
                        model.retryGoogleDriveItems(sessionId: sessionId)
                    }
                }
            default:
                if drive.items.isEmpty {
                    Text(
                        isOpeningDatabase
                            ? L10n.googleDriveSettingsDatabasesEmpty : L10n.googleDriveSettingsFoldersEmpty
                    )
                    .foregroundStyle(.secondary)
                }
                ForEach(drive.items, id: \.key) { item in
                    itemRow(item)
                }
            }
        } header: {
            // Only items Keyguard created get a title: none while they load,
            // nor when there are none.
            if drive.itemsState == "Failed" || !drive.items.isEmpty {
                Text(isOpeningDatabase ? L10n.googleDriveSettingsDatabasesTitle : L10n.googleDriveSettingsFoldersTitle)
            }
        }
    }

    private func itemRow(_ item: GoogleDriveItemSnapshot) -> some View {
        Button {
            model.selectGoogleDriveItem(sessionId: sessionId, key: item.key)
        } label: {
            HStack {
                Label {
                    VStack(alignment: .leading) {
                        Text(item.title)
                        if let text = item.text {
                            Text(text).font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                } icon: {
                    Image(systemName: item.isFolder ? "folder" : "doc")
                }
                Spacer()
                if item.selected {
                    Image(systemName: "checkmark")
                        .foregroundStyle(.tint)
                        .accessibilityHidden(true)
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("googleDrive.item.\(item.key)")
        .accessibilityAddTraits(item.selected ? .isSelected : [])
    }
}
