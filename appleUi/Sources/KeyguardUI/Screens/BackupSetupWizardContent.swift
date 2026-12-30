import SwiftUI
import KeyguardShared

struct BackupSetupWizardContent: View {
    @Environment(\.dismiss) private var dismiss

    @State private var path: [BackupSetupStep] = []
    @State private var webDavURL: String
    @State private var webDavUsername: String
    @State private var webDavPassword = ""
    @State private var s3: BackupS3Fields
    @State private var encryptionPassword = ""
    @State private var confirmationPassword = ""
    @State private var replacePassword = false
    @State private var hasEdits = false
    @State private var confirmingDiscard = false
    @FocusState private var focusedField: Field?
    @FocusState private var locationField: BackupLocationField?

    // Preserve the opening configuration across live snapshot re-renders.
    @State private var initialHasPassword: Bool
    @State private var initialWebDavURL: String
    @State private var initialWebDavUsername: String

    private enum Field: Hashable {
        case encryptionPassword, confirmationPassword
    }

    let s: BackupSetupSnapshot
    let setStoreKind: (String) -> Void
    let setWebDav: (String, String, String) -> Void
    let setS3: (BackupS3Fields) -> Void
    let setPassword: (String) -> Void
    let restorePassword: () -> Void
    let setIncludeAttachments: (Bool) -> Void
    let setRetention: (Int32) -> Void
    let submit: () -> Void
    let pickLocation: () -> Void
    /// Opens the Google Drive settings sheet, which signs in and picks the folder.
    let chooseGoogleDriveFolder: () -> Void
    let isValidWebDavURL: (String) -> Bool
    /// Returns the `S3FormError` name of the first invalid field.
    let s3ErrorKind: (BackupS3Fields) -> String?
    /// Whether an empty secret access key keeps the saved key of the fields' account.
    let keepsS3Secret: (BackupS3Fields) -> Bool

    init(
        s: BackupSetupSnapshot,
        setStoreKind: @escaping (String) -> Void,
        setWebDav: @escaping (String, String, String) -> Void,
        setS3: @escaping (BackupS3Fields) -> Void,
        setPassword: @escaping (String) -> Void,
        restorePassword: @escaping () -> Void,
        setIncludeAttachments: @escaping (Bool) -> Void,
        setRetention: @escaping (Int32) -> Void,
        submit: @escaping () -> Void,
        pickLocation: @escaping () -> Void,
        chooseGoogleDriveFolder: @escaping () -> Void,
        isValidWebDavURL: @escaping (String) -> Bool,
        s3ErrorKind: @escaping (BackupS3Fields) -> String?,
        keepsS3Secret: @escaping (BackupS3Fields) -> Bool
    ) {
        self.s = s
        self.setStoreKind = setStoreKind
        self.setWebDav = setWebDav
        self.setS3 = setS3
        self.setPassword = setPassword
        self.restorePassword = restorePassword
        self.setIncludeAttachments = setIncludeAttachments
        self.setRetention = setRetention
        self.submit = submit
        self.pickLocation = pickLocation
        self.chooseGoogleDriveFolder = chooseGoogleDriveFolder
        self.isValidWebDavURL = isValidWebDavURL
        self.s3ErrorKind = s3ErrorKind
        self.keepsS3Secret = keepsS3Secret
        _s3 = State(
            initialValue: BackupS3Fields(
                endpoint: s.s3Endpoint ?? "",
                region: s.s3Region ?? "",
                bucket: s.s3Bucket ?? "",
                prefix: s.s3Prefix ?? "",
                accessKeyId: s.s3AccessKeyId ?? "",
                pathStyle: s.s3PathStyle
            ))
        _initialHasPassword = State(initialValue: s.hasPassword)
        _initialWebDavURL = State(initialValue: s.webDavUrl ?? "")
        _initialWebDavUsername = State(initialValue: s.webDavUsername ?? "")
        _webDavURL = State(initialValue: s.webDavUrl ?? "")
        _webDavUsername = State(initialValue: s.webDavUsername ?? "")
    }

    var body: some View {
        NavigationStack(path: $path) {
            page(.destination)
                .navigationDestination(for: BackupSetupStep.self) { step in page(step) }
                .toolbar {
                    if path.isEmpty {
                        ToolbarItem(placement: .cancellationAction) {
                            Button(L10n.cancel, action: cancel)
                                .disabled(s.isTestingLocation)
                        }
                    }
                }
        }
        .interactiveDismissDisabled(hasEdits || s.isTestingLocation)
        .confirmationDialog(L10n.prefItemAutomaticBackupsWizardDiscardTitle, isPresented: $confirmingDiscard) {
            Button(L10n.prefItemAutomaticBackupsWizardDiscardAction, role: .destructive) { dismiss() }
            Button(L10n.cancel, role: .cancel) {}
        } message: {
            Text(L10n.prefItemAutomaticBackupsWizardDiscardMessage)
        }
        .onChange(of: webDavURL) { _, _ in hasEdits = true }
        .onChange(of: webDavUsername) { _, _ in hasEdits = true }
        .onChange(of: webDavPassword) { _, _ in hasEdits = true }
        .onChange(of: s3) { _, _ in hasEdits = true }
        .onChange(of: encryptionPassword) { _, _ in hasEdits = true }
        .onChange(of: confirmationPassword) { _, _ in hasEdits = true }
        .onChange(of: replacePassword) { _, _ in hasEdits = true }
        .onChange(of: s.localPath) { _, _ in hasEdits = true }
        .appToastOverlay()
    }

    private func page(_ step: BackupSetupStep) -> some View {
        ScrollViewReader { proxy in
            form(step)
                .onChange(of: s.error) { _, error in
                    guard step == .review, let error, !error.isEmpty else { return }
                    proxy.scrollTo(BackupSetupReviewSection.errorID, anchor: .top)
                    AccessibilityNotification.Announcement(error).post()
                }
        }
    }

    private func form(_ step: BackupSetupStep) -> some View {
        Form {
            WizardHeaderSection {
                WizardHeader(
                    title: step.title,
                    subtitle: subtitle(for: step),
                    systemImage: step.systemImage,
                    step: step.number,
                    stepCount: BackupSetupStep.allCases.count
                )
            }
            switch step {
            case .destination: destinationSections
            case .protection: protectionSection
            case .contents: contentsSections
            case .review: reviewSection
            }
        }
        .wizardFormStyle()
        .scrollDismissesKeyboard(.interactively)
        .navigationTitle(L10n.prefItemAutomaticBackupsWizardTitle)
        #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .navigationBarBackButtonHidden(s.isTestingLocation)
        .wizardFooter {
            WizardPrimaryButton {
                advance(from: step)
            } label: {
                HStack {
                    if s.isTestingLocation { ProgressView().controlSize(.small) }
                    Text(actionTitle(for: step))
                        .frame(maxWidth: .infinity)
                }
            }
            .disabled(!canAdvance(from: step) || s.isTestingLocation || !s.loaded)
        }
        .disabled(s.isTestingLocation)
    }

    // A saved Google Drive destination stays visible in a build without it.
    private var showsGoogleDrive: Bool { s.isGoogleDriveAvailable || s.storeKind == "googledrive" }

    private func subtitle(for step: BackupSetupStep) -> String {
        if step == .destination && showsGoogleDrive { return L10n.prefItemAutomaticBackupsWizardDestinationAccess }
        if step == .review && s.error?.isEmpty == false { return "" }
        return step.subtitle
    }

    @ViewBuilder
    private var destinationSections: some View {
        Section {
            destinationChoice(
                kind: "local", title: L10n.prefItemAutomaticBackupsLocalFolderTitle,
                detail: L10n.prefItemAutomaticBackupsWizardFolderDetail, symbol: "folder")
            destinationChoice(
                kind: "webdav", title: L10n.prefItemAutomaticBackupsWebdavServerTitle,
                detail: L10n.prefItemAutomaticBackupsWizardWebdavDetail, symbol: "network")
            destinationChoice(
                kind: "s3", title: L10n.prefItemAutomaticBackupsS3Title,
                detail: L10n.prefItemAutomaticBackupsWizardS3Detail, symbol: "shippingbox")
            if showsGoogleDrive {
                destinationChoice(
                    kind: "googledrive", title: L10n.prefItemAutomaticBackupsGoogleDriveTitle,
                    detail: L10n.googleDriveSettingsNote, symbol: "externaldrive")
            }
        }
        switch s.storeKind {
        case "webdav":
            BackupWebDavSection(
                url: $webDavURL,
                username: $webDavUsername,
                password: $webDavPassword,
                focusedField: $locationField,
                isValidURL: isValidWebDavURL,
                keepsPassword: s.hasWebDavPassword && webDavURL == initialWebDavURL
                    && webDavUsername == initialWebDavUsername
            )
        case "s3":
            BackupS3Sections(
                fields: $s3, focusedField: $locationField, errorKind: currentS3ErrorKind,
                keepsSecret: keepsSavedS3Secret)
        case "googledrive":
            Section {
                if let location = reviewLocation {
                    BackupLocationLabel(kind: "googledrive", location: location)
                }
                Button(L10n.prefItemAutomaticBackupsGoogleDriveTitle) { chooseGoogleDriveFolder() }
                    .accessibilityIdentifier("backup.googleDrive.choose")
            } footer: {
                Text(L10n.googleDriveSettingsFolderNote)
            }
        default:
            Section {
                if let folder = s.localPath, !folder.isEmpty {
                    BackupLocationLabel(kind: "local", location: folder)
                }
                Button(L10n.prefItemAutomaticBackupsChooseFolderAction) { pickLocation() }
            } footer: {
                Text(L10n.prefItemAutomaticBackupsFolderAccessHelp)
            }
        }
    }

    /// The saved secret is kept while the endpoint, bucket and access key are unchanged.
    private var keepsSavedS3Secret: Bool {
        s3.secretAccessKey.isEmpty && keepsS3Secret(s3)
    }

    private var currentS3ErrorKind: String? {
        s3ErrorKind(s3)
    }

    private var reviewLocation: String? {
        BackupLocationLabel.location(
            kind: s.storeKind, localPath: s.localPath, webDavUrl: s.webDavUrl, s3Location: s.s3Location,
            s3EndpointHost: s.s3EndpointHost, googleDriveFolderName: s.googleDriveFolderName,
            googleDriveAccountEmail: s.googleDriveAccountEmail)
    }

    private func destinationChoice(kind: String, title: String, detail: String, symbol: String) -> some View {
        WizardChoiceRow(
            title: title,
            detail: detail,
            systemImage: symbol,
            selected: s.storeKind == kind
        ) {
            applyRemoteFields()
            setStoreKind(kind)
            hasEdits = true
        }
    }

    private var protectionSection: some View {
        Section {
            if initialHasPassword {
                Label(L10n.prefItemAutomaticBackupsPasswordSetSummary, systemImage: "lock.shield")
                Toggle(L10n.prefItemAutomaticBackupsWizardReplacePasswordAction, isOn: $replacePassword)
            }
            if !initialHasPassword || replacePassword {
                SecureField(L10n.prefItemAutomaticBackupsPasswordOptionalLabel, text: $encryptionPassword)
                    .focused($focusedField, equals: .encryptionPassword)
                    .privacySensitive()
                    .submitLabel(.next)
                    .onSubmit { focusedField = .confirmationPassword }
                if !encryptionPassword.isEmpty {
                    SecureField(L10n.prefItemAutomaticBackupsWizardConfirmPasswordLabel, text: $confirmationPassword)
                        .focused($focusedField, equals: .confirmationPassword)
                        .privacySensitive()
                }
            }
        } footer: {
            if (!initialHasPassword || replacePassword) && encryptionPassword.isEmpty {
                Label(L10n.prefItemAutomaticBackupsPasswordNotSet, systemImage: "lock.open")
            } else if (!initialHasPassword || replacePassword) && !confirmationPassword.isEmpty
                && encryptionPassword != confirmationPassword
            {
                WizardErrorLabel(message: L10n.prefItemAutomaticBackupsWizardPasswordMismatchError)
            } else {
                Text(L10n.prefItemAutomaticBackupsPasswordMessage)
            }
        }
    }

    @ViewBuilder
    private var contentsSections: some View {
        Section {
            Toggle(
                L10n.prefItemAutomaticBackupsIncludeAttachmentsTitle,
                isOn: Binding(
                    get: { s.includeAttachments },
                    set: {
                        setIncludeAttachments($0); hasEdits = true
                    }
                ))
        }
        Section {
            Stepper(
                value: Binding(
                    get: { Int(s.retentionMaxSnapshots) },
                    set: {
                        setRetention(Int32($0)); hasEdits = true
                    }
                ), in: 0...365
            ) {
                Text(retentionSummary)
            }
        } header: {
            Text(L10n.prefItemAutomaticBackupsRetentionLabel)
        } footer: {
            Text(L10n.prefItemAutomaticBackupsRetentionPruneNote)
            Text(L10n.prefItemAutomaticBackupsWizardSharedRetention)
        }
    }

    private var reviewSection: some View {
        BackupSetupReviewSection(
            kind: s.storeKind, location: reviewLocation,
            encrypted: hasEncryptionPassword, includeAttachments: s.includeAttachments,
            retention: retentionSummary, error: s.error
        )
    }

    private var retentionSummary: String {
        s.retentionMaxSnapshots == 0
            ? L10n.prefItemAutomaticBackupsRetentionKeepAll
            : L10n.prefItemAutomaticBackupsRetentionKeepSnapshotCount(Int(s.retentionMaxSnapshots))
    }

    private var hasEncryptionPassword: Bool {
        (initialHasPassword && !replacePassword) || !encryptionPassword.isEmpty
    }

    private func actionTitle(for step: BackupSetupStep) -> String {
        if s.isTestingLocation { return L10n.prefItemAutomaticBackupsWizardVerifyingStatus }
        guard step == .review else { return L10n.continue }
        if s.error?.isEmpty == false { return L10n.retry }
        return s.enabled ? L10n.prefItemAutomaticBackupsSaveVerifyAction : L10n.prefItemAutomaticBackupsEnableButton
    }

    private func canAdvance(from step: BackupSetupStep) -> Bool {
        switch step {
        case .destination:
            switch s.storeKind {
            case "webdav": isValidWebDavURL(webDavURL)
            case "s3": currentS3ErrorKind == nil
            case "googledrive": !(s.googleDriveFolderName ?? "").isEmpty
            default: !(s.localPath ?? "").isEmpty
            }
        case .protection:
            (initialHasPassword && !replacePassword) || encryptionPassword.isEmpty
                || encryptionPassword == confirmationPassword
        case .contents, .review: true
        }
    }

    private func advance(from step: BackupSetupStep) {
        guard canAdvance(from: step), !s.isTestingLocation else { return }
        focusedField = nil
        locationField = nil
        switch step {
        case .destination:
            applyRemoteFields()
            path.append(.protection)
        case .protection:
            path.append(.contents)
        case .contents:
            path.append(.review)
        case .review:
            if initialHasPassword && !replacePassword {
                restorePassword()
            } else {
                setPassword(encryptionPassword)
            }
            submit()
        }
    }

    private func applyWebDav() {
        setWebDav(webDavURL, webDavUsername, webDavPassword)
    }

    /// Pushes the typed fields of the selected remote destination into the native draft.
    private func applyRemoteFields() {
        switch s.storeKind {
        case "webdav": applyWebDav()
        case "s3": setS3(s3)
        default: break
        }
    }

    private func cancel() {
        if hasEdits { confirmingDiscard = true } else { dismiss() }
    }
}

struct BackupSetupReviewSection: View {
    static let errorID = "backup.setup.review.error"
    let kind: String
    let location: String?
    let encrypted: Bool
    let includeAttachments: Bool
    let retention: String
    let error: String?

    var body: some View {
        Section {
            if let error, !error.isEmpty {
                WizardErrorLabel(message: error)
                    .id(Self.errorID)
            }
            WizardSummaryRow(
                title: L10n.prefItemAutomaticBackupsLocationTitle,
                value: BackupLocationLabel.displayName(kind: kind, location: location), systemImage: locationSymbol
            )
            .help(location ?? L10n.prefItemAutomaticBackupsNotConfigured)
            WizardSummaryRow(
                title: L10n.prefItemAutomaticBackupsPasswordTitle,
                value: encrypted
                    ? L10n.prefItemAutomaticBackupsPasswordSet : L10n.prefItemAutomaticBackupsPasswordNotSet,
                systemImage: encrypted ? "lock.shield" : "exclamationmark.triangle", warning: !encrypted)
            WizardSummaryRow(
                title: L10n.prefItemAutomaticBackupsIncludeAttachmentsTitle,
                value: includeAttachments
                    ? L10n.prefItemAutomaticBackupsIncludeAttachmentsEnabledSummary
                    : L10n.prefItemAutomaticBackupsIncludeAttachmentsDisabledSummary,
                systemImage: "paperclip")
            WizardSummaryRow(
                title: L10n.prefItemAutomaticBackupsRetentionLabel, value: retention,
                systemImage: "clock.arrow.circlepath"
            )
        } footer: {
            Text(L10n.prefItemAutomaticBackupsWizardExclusions)
                .foregroundStyle(.wizardDetail)
        }
    }

    private var locationSymbol: String {
        switch kind {
        case "webdav": "network"
        case "s3": "shippingbox"
        case "googledrive": "externaldrive"
        default: "folder"
        }
    }
}
