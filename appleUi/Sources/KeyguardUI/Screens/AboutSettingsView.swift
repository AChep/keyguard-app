import SwiftUI
import KeyguardShared

struct AboutSettingsView: View {
    @Environment(SessionFactory.self) private var sessions
    @Environment(AppInformationModel.self) private var appInformationModel
    @Environment(AppPreferencesModel.self) private var preferencesModel
    let item: SettingsItemSnapshot

    private enum Dialog: String, Identifiable {
        case feedback, team, licenses, localization, dataSafety
        var id: String { rawValue }
    }

    @State private var dialog: Dialog?

    private var appUpdateSettings: AppUpdateSettingsSnapshot { appInformationModel.appUpdateSettings }

    var body: some View {
        SettingsForm(ready: appInformationModel.appInformation.loaded) {
            Section {
                Button {
                    dialog = .feedback
                } label: {
                    Label(L10n.contactusHeaderTitle, systemImage: "envelope")
                }
                .settingsSearchTarget(.feedback)
                Button {
                    dialog = .team
                } label: {
                    Label(L10n.prefItemAppTeamTitle, systemImage: "person.2")
                }
                .settingsSearchTarget(.team)
                Link(destination: URL(string: KeyguardUrls.shared.REDDIT)!) {
                    Label(L10n.prefItemRedditCommunityTitle, systemImage: "bubble.left.and.bubble.right")
                }
                .settingsSearchTarget(.community)
                Link(destination: URL(string: KeyguardUrls.shared.GITHUB)!) {
                    Label(L10n.prefItemGithubTitle, systemImage: "chevron.left.forwardslash.chevron.right")
                }
                .settingsSearchTarget(.source)
            }
            Section {
                Button {
                    dialog = .licenses
                } label: {
                    Label(L10n.prefItemOpenSourceLicensesTitle, systemImage: "doc.plaintext")
                }
                .settingsSearchTarget(.licenses)
                Button {
                    dialog = .localization
                } label: {
                    Label(L10n.settingsLocalizationHeaderTitle, systemImage: "character.bubble")
                }
                .settingsSearchTarget(.translations)
                Button {
                    dialog = .dataSafety
                } label: {
                    Label(L10n.prefItemDataSafetyTitle, systemImage: "lock.shield")
                }
                .settingsSearchTarget(.dataSafety)
                Link(destination: URL(string: KeyguardUrls.shared.PRIVACY_POLICY)!) {
                    Label(L10n.prefItemPrivacyPolicyTitle, systemImage: "hand.raised")
                }
                .settingsSearchTarget(.privacyPolicy)
            }
            Section(L10n.settingsDiagnosticsHeaderTitle) {
                NavigationLink {
                    LogsView(makeSession: sessions.makeLogsSession)
                        .reservesNavigationOverflowBarSpace()
                } label: {
                    Label(L10n.logsHeaderTitle, systemImage: "doc.text.magnifyingglass")
                }
                .settingsSearchTarget(.logs)
                NavigationLink {
                    UrlRuleListScreen(
                        title: L10n.prefItemUrlOverrideTitle,
                        emptyText: L10n.urloverrideListEmptyText,
                        subtitleLabel: L10n.regex,
                        detailLabel: L10n.command,
                        makeSession: sessions.makeUrlOverrideListSession
                    )
                    .reservesNavigationOverflowBarSpace()
                } label: {
                    Label(L10n.prefItemUrlOverrideTitle, systemImage: "arrow.triangle.branch")
                }
                .settingsSearchTarget(.urlRules)
                Toggle(
                    L10n.prefItemWebdavTransactionsTitle,
                    isOn: Binding(
                        get: { preferencesModel.appPreferences.webDavTransactions },
                        set: { preferencesModel.setWebDavTransactions($0) }
                    )
                )
                .disabled(!preferencesModel.appPreferences.loaded)
                .settingsSearchTarget(.webdavTransactions)
                Toggle(
                    isOn: Binding(
                        get: { preferencesModel.appPreferences.attachmentsOfflineAll },
                        set: { preferencesModel.setAttachmentsOfflineAll($0) }
                    )
                ) {
                    Text(L10n.prefItemAttachmentsOfflineAllTitle)
                    Text(L10n.prefItemAttachmentsOfflineAllText)
                }
                .disabled(!preferencesModel.appPreferences.loaded)
                .settingsSearchTarget(.attachmentsOfflineAll)
                if preferencesModel.appPreferences.attachmentsOfflineAll {
                    optionPicker(
                        L10n.prefItemAttachmentsOfflineMaxSizeTitle,
                        options: preferencesModel.appPreferences.attachmentsOfflineMaxSizeOptions,
                        currentTitle: preferencesModel.appPreferences.attachmentsOfflineMaxSizeTitle,
                        set: { preferencesModel.setAttachmentsOfflineMaxSize($0) }
                    )
                    .disabled(!preferencesModel.appPreferences.loaded)
                    optionPicker(
                        L10n.prefItemAttachmentsOfflineNetworkTitle,
                        options: preferencesModel.appPreferences.attachmentsOfflineNetworkOptions,
                        currentTitle: preferencesModel.appPreferences.attachmentsOfflineNetworkTitle,
                        set: { preferencesModel.setAttachmentsOfflineNetwork($0) }
                    )
                    .disabled(!preferencesModel.appPreferences.loaded)
                }
            }
            Section {
                optionPicker(
                    L10n.prefItemAppUpdateLevelTitle,
                    options: appUpdateSettings.levelOptions,
                    currentTitle: "",
                    set: { appInformationModel.setAppUpdateLevel($0) }
                )
                .settingsSearchTarget(.appUpdateLevel)
                optionPicker(
                    L10n.prefItemAppUpdateDelayTitle,
                    options: appUpdateSettings.delayOptions,
                    currentTitle: "",
                    set: { appInformationModel.setAppUpdateDelay($0) }
                )
                .settingsSearchTarget(.appUpdateDelay)
            }
            Section {
                appVersionRow
                    .settingsSearchTarget(.appVersion)
                if !appInformationModel.appInformation.buildDate.isEmpty {
                    LabeledContent(
                        L10n.prefItemAppBuildDateTitle,
                        value: appInformationModel.appInformation.buildDate
                    )
                    .settingsSearchTarget(.buildDate)
                }
                if let ref = appInformationModel.appInformation.buildRef,
                    let urlString = appInformationModel.appInformation.buildRefUrl,
                    let url = URL(string: urlString)
                {
                    Link(destination: url) {
                        LabeledContent(L10n.prefItemAppBuildRefTitle) {
                            Text(ref)
                                .multilineTextAlignment(.trailing)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                    .settingsSearchTarget(.buildRef)
                }
                if let text = appInformationModel.appInformation.changelogText,
                    let urlString = appInformationModel.appInformation.changelogUrl,
                    let url = URL(string: urlString)
                {
                    Link(destination: url) {
                        LabeledContent(L10n.prefItemAppChangelogTitle) {
                            Text(text)
                                .multilineTextAlignment(.trailing)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                    .settingsSearchTarget(.changelog)
                }
            }
        }
        .navigationTitle(item.title)
        .observing(
            start: {
                appInformationModel.startAppInformationObservation()
                appInformationModel.startAppUpdateObservation()
                appInformationModel.startAppUpdateSettingsObservation()
            },
            stop: {
                appInformationModel.stopAppInformationObservation()
                appInformationModel.stopAppUpdateObservation()
                appInformationModel.stopAppUpdateSettingsObservation()
            }
        )
        .sheet(item: $dialog) { dialog in
            switch dialog {
            case .feedback:
                FeedbackSheet(makeSession: sessions.makeFeedbackSession)
            case .team:
                ModalSheet(title: L10n.settingsTeamHeaderTitle) {
                    AboutTeamView()
                }
            case .licenses:
                ModalSheet(title: L10n.settingsOpenSourceLicensesHeaderTitle) {
                    LicenseView()
                }
            case .localization:
                ModalSheet(title: L10n.settingsLocalizationHeaderTitle) {
                    LocalizationContributorsView()
                }
            case .dataSafety:
                ModalSheet(title: L10n.datasafetyHeaderTitle) {
                    DataSafetyView()
                }
            }
        }
    }

    /// The installed version and, if there is one, a newer release. The row opens the
    /// release page or the store listing; without a link to open, the row is plain.
    @ViewBuilder
    private var appVersionRow: some View {
        let update = appInformationModel.appUpdate
        let row = LabeledContent(L10n.prefItemAppVersionTitle) {
            VStack(alignment: .trailing) {
                Text(appInformationModel.appVersion)
                if let update {
                    Text(L10n.prefItemAppVersionUpdateText(update.version))
                        .foregroundStyle(.tint)
                }
            }
        }
        if let url = update?.link {
            Link(destination: url) { row }
        } else {
            row
        }
    }
}
