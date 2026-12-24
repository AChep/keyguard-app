import SwiftUI
import KeyguardShared
#if os(iOS)
import AuthenticationServices
#endif
#if canImport(UIKit)
import UIKit
#endif

private func markdownText(_ string: String) -> Text {
    if let attributed = try? AttributedString(markdown: string) {
        return Text(attributed)
    }
    return Text(string)
}

/// "Powered by" attribution with the provider as a link.
private func poweredByFooter(_ provider: String, url: String) -> Text {
    markdownText(L10n.poweredByText("[\(provider)](\(url))"))
}

struct SettingsSubroute: View {
    @Environment(SessionFactory.self) private var sessions
    let item: SettingsItemSnapshot

    var body: some View {
        switch item.id {
        case "subscription": SubscriptionsSettingsView(title: item.title)
        case "autofill": AutofillSettingsView(item: item)
        case "automatic_backups": AutomaticBackupsSettingsView(item: item)
        case "app_link": AppLinkSettingsView(title: item.title, sessions: sessions)
        case "security": SecuritySettingsView(item: item)
        case "developer": DeveloperSettingsView(item: item)
        case "watchtower": WatchtowerSettingsView(item: item)
        case "display": DisplaySettingsView(item: item)
        case "behavior": BehaviorSettingsView(item: item)
        case "debug": DebugSettingsView(item: item)
        case "about": AboutSettingsView(item: item)
        default: SettingsPlaceholder(item: item)
        }
    }
}

// MARK: - Behavior

struct BehaviorSettingsView: View {
    @Environment(AppPreferencesModel.self) private var preferencesModel
    #if os(macOS)
    @Environment(LaunchAtLoginModel.self) private var launchAtLoginModel
    @AppStorage(DockIconMode.menuBarOnlyKey) private var menuBarOnly = false
    #endif
    let item: SettingsItemSnapshot

    private var s: AppearanceSettingsSnapshot { preferencesModel.appearanceSettings }

    #if os(macOS)
    private var launch: LaunchAtLoginSnapshot { launchAtLoginModel.launchAtLogin }
    #endif

    private func boolBinding(
        _ get: @escaping @MainActor @Sendable () -> Bool,
        _ set: @escaping @MainActor @Sendable (Bool) -> Void
    ) -> Binding<Bool> {
        Binding(
            get: { get() },
            set: { value in set(value) }
        )
    }

    var body: some View {
        SettingsForm(ready: s.loaded) {
            #if os(macOS)
            if launch.shown {
                Section(L10n.settingsStartupHeaderTitle) {
                    LaunchAtLoginRows(searchTarget: .launchAtLogin)
                    // The preference only applies to a launch at login.
                    if launch.enabled {
                        Toggle(
                            L10n.prefItemStartInBackgroundTitle,
                            isOn: Binding(
                                get: { preferencesModel.appPreferences.startInBackground },
                                set: { preferencesModel.setStartInBackground($0) }
                            )
                        )
                        .settingsSearchTarget(.startInBackground)
                        Text(L10n.prefItemStartInBackgroundText)
                            .font(.callout)
                            .foregroundStyle(.secondary)
                    }
                }
            }
            Section(L10n.settingsMenuBarHeaderTitle) {
                Toggle(L10n.prefItemMenuBarOnlyTitle, isOn: $menuBarOnly)
                    .settingsSearchTarget(.menuBar)
                Text(L10n.prefItemMenuBarOnlyText)
                    .font(.callout)
                    .foregroundStyle(.secondary)
            }
            #endif
            Section(L10n.settingsExperienceHeaderTitle) {
                #if os(iOS)
                Toggle(
                    L10n.prefItemOpenLinksInExternalBrowserTitle,
                    isOn: boolBinding({ s.useExternalBrowser }, { preferencesModel.setUseExternalBrowser($0) })
                )
                .disabled(!s.loaded)
                .settingsSearchTarget(.externalBrowser)
                Toggle(
                    L10n.prefItemKeepScreenOnTitle,
                    isOn: boolBinding({ s.keepScreenOn }, { preferencesModel.setKeepScreenOn($0) })
                )
                .disabled(!s.loaded)
                .settingsSearchTarget(.keepAwake)
                #else
                Toggle(
                    L10n.prefItemMinimizeOnCopyTitle,
                    isOn: boolBinding({ s.minimizeOnCopy }, { preferencesModel.setMinimizeOnCopy($0) })
                )
                .settingsSearchTarget(.minimize)
                Toggle(
                    L10n.prefItemCloseToMenuBarTitle,
                    isOn: boolBinding({ s.closeToTray }, { preferencesModel.setCloseToTray($0) })
                )
                .settingsSearchTarget(.closeToTray)
                #endif
            }
        }
        .navigationTitle(item.title)
        .observing(
            start: { preferencesModel.startAppearanceSettingsObservation() },
            stop: { preferencesModel.stopAppearanceSettingsObservation() }
        )
        #if os(macOS)
        .observing(
            start: { launchAtLoginModel.startLaunchAtLoginObservation() },
            stop: { launchAtLoginModel.stopLaunchAtLoginObservation() }
        )
        #endif
    }
}

#if os(macOS)
/// The launch-at-login toggle, its status message and its recovery actions.
/// The host observes `LaunchAtLoginModel`.
struct LaunchAtLoginRows: View {
    @Environment(LaunchAtLoginModel.self) private var launchAtLoginModel
    /// Only Behavior › Startup anchors the search target, so search keeps one destination.
    var searchTarget: SettingsSearchTarget?

    private var launch: LaunchAtLoginSnapshot { launchAtLoginModel.launchAtLogin }

    var body: some View {
        if let searchTarget {
            toggle.settingsSearchTarget(searchTarget)
        } else {
            toggle
        }
        if let message = launch.message {
            HStack(spacing: 8) {
                if launch.requiresApproval {
                    Image(systemName: "exclamationmark.triangle.fill")
                        .foregroundStyle(.yellow)
                }
                Text(message)
                    .font(.callout)
                    .foregroundStyle(.secondary)
            }
        }
        if launch.failed {
            Button(L10n.retry) { launchAtLoginModel.refresh() }
                .disabled(launch.busy)
        }
        if launch.canOpenSettings {
            Button(L10n.prefItemLaunchAtLoginOpenSettings) { launchAtLoginModel.openLoginItemsSettings() }
                .disabled(launch.busy)
        }
    }

    private var toggle: some View {
        Toggle(
            L10n.prefItemLaunchAtLoginTitle,
            isOn: Binding(
                get: { launch.enabled },
                set: { launchAtLoginModel.setLaunchAtLogin($0) }
            )
        )
        .disabled(!launch.available || launch.busy)
    }
}

/// The Startup section the agent settings screens show above their request log.
struct LaunchAtLoginSection: View {
    @Environment(LaunchAtLoginModel.self) private var launchAtLoginModel

    var body: some View {
        // A hidden section never appears, so the host screen observes the model.
        if launchAtLoginModel.launchAtLogin.shown {
            Section(L10n.settingsStartupHeaderTitle) {
                LaunchAtLoginRows()
            }
        }
    }
}
#endif

// MARK: - Per-category sub-route screens

struct AutofillSettingsView: View {
    @Environment(AutofillIndexService.self) private var autofillIndex
    @Environment(AutofillSettingsModel.self) private var settingsModel
    let item: SettingsItemSnapshot

    private var settings: AutofillSettingsSnapshot { settingsModel.autofillSettings }

    private var indexStatus: String {
        switch autofillIndex.coordinator.state {
        case .updating: L10n.prefItemAutofillServiceUpdatingText
        case .current: L10n.prefItemAutofillServiceCurrentText
        case .failed: L10n.prefItemAutofillServiceIndexFailedText
        case .locked: L10n.prefItemAutofillServiceLockedText
        case .idle, .disabled: L10n.prefItemAutofillServiceDisabledText
        }
    }

    var body: some View {
        SettingsForm(
            ready: settings.loaded,
            aliases: autofillIndex.coordinator.isEnabled ? [.autofillEnable: .autofill] : [:]
        ) {
            Section {
                if !autofillIndex.coordinator.isEnabled {
                    Button(L10n.prefItemAutofillServiceEnableAction) {
                        Task { await autofillIndex.enable() }
                    }
                    .disabled(autofillIndex.isEnabling)
                    .settingsSearchTarget(.autofillEnable)
                }
                Group {
                    if autofillIndex.coordinator.isEnabled {
                        Label(L10n.prefItemAutofillServiceEnabledText, systemImage: "checkmark.circle")
                    } else {
                        Text(L10n.prefItemAutofillServiceDisabledText).foregroundStyle(.secondary)
                    }
                }
                .settingsSearchTarget(.autofillStatus)
                Button(L10n.prefItemAutofillServiceOpenSettingsAction) { Task { await autofillIndex.openSettings() } }
                    .settingsSearchTarget(.autofill)
                Text(indexStatus).foregroundStyle(.secondary)
                    .settingsSearchTarget(.autofillIndexStatus)
                Button(L10n.prefItemAutofillServiceRefreshAction) { autofillIndex.refreshAutofillIdentities() }
                    .disabled(autofillIndex.coordinator.state == .updating)
                    .settingsSearchTarget(.autofillRefresh)
            }
            Section {
                optionPicker(
                    L10n.prefItemAutofillDefaultMatchDetectionTitle,
                    options: settings.defaultMatchDetectionOptions,
                    currentTitle: settings.defaultMatchDetectionTitle
                ) { settingsModel.setAutofillDefaultMatchDetection($0) }
                .settingsSearchTarget(.autofillDefaultMatchDetection)
            }
        }
        .onAppear { autofillIndex.refreshAutofillIdentities() }
        .navigationTitle(item.title)
        .observing(
            start: { settingsModel.startAutofillSettingsObservation() },
            stop: { settingsModel.stopAutofillSettingsObservation() }
        )
    }
}

struct SecuritySettingsView: View {
    @Environment(SessionFactory.self) private var sessions
    @Environment(VaultSessionModel.self) private var authModel
    @Environment(SecuritySettingsModel.self) private var securityModel
    let item: SettingsItemSnapshot

    @State private var changingPassword = false
    @State private var changingKdf = false
    @State private var choosingYubiKeySlot = false
    @State private var enrollment = YubiKeyEnrollmentModel()

    private var s: SecuritySettingsSnapshot { securityModel.securitySettings }

    private var autoUnlockTarget: SettingsSearchTarget {
        if !s.autoUnlockOptions.isEmpty { return .autoUnlockMethod }
        if s.biometricUnlockSupported { return .biometric }
        return s.yubiKeyUnlockSupported ? .yubikey : .fido2
    }

    private func boolBinding(
        _ get: @escaping @MainActor @Sendable () -> Bool,
        _ set: @escaping @MainActor @Sendable (Bool) -> Void
    ) -> Binding<Bool> {
        Binding(
            get: { get() },
            set: { value in set(value) }
        )
    }

    var body: some View {
        SettingsForm(
            ready: s.loaded,
            aliases: [
                .biometricTimeout: s.biometricUnlockEnabled ? .biometricTimeout : .biometric,
                .autoUnlockMethod: autoUnlockTarget,
                .autoUnlockFallback: s.autoUnlockFallbackVisible ? .autoUnlockFallback : autoUnlockTarget,
                .lockReboot: s.lockAfterRebootVisible ? .lockReboot : .persist,
            ]
        ) {
            // Biometric unlock — its own section so the explanation lands in the
            // native inset footnote rather than as a full-width gray row.
            if s.biometricUnlockSupported {
                Section {
                    Toggle(
                        AppleBiometry.current.unlockTitle(bundle: AppLocalization.shared.bundle),
                        isOn: boolBinding({ s.biometricUnlockEnabled }, { securityModel.setBiometricUnlock($0) })
                    )
                    .settingsSearchTarget(.biometric)
                    if s.biometricUnlockEnabled {
                        optionPicker(
                            L10n.prefItemBiometricUnlockTimeoutTitle,
                            options: s.biometricTimeoutOptions,
                            currentTitle: s.biometricTimeoutTitle,
                            set: { securityModel.setBiometricTimeout($0) }
                        )
                        .settingsSearchTarget(.biometricTimeout)
                    }
                } header: {
                    Text(L10n.homeVaultLabel)
                } footer: {
                    Text(L10n.prefItemBiometricUnlockDescription)
                }
            }
            if s.fido2UnlockSupported {
                Section {
                    Toggle(
                        L10n.fido2UnlockTitle,
                        isOn: boolBinding({ s.fido2UnlockEnabled }, { securityModel.setFido2Unlock($0) })
                    )
                    .settingsSearchTarget(.fido2)
                } footer: {
                    Text(L10n.fido2UnlockDescription)
                }
            }
            if s.yubiKeyUnlockSupported {
                Section {
                    Toggle(
                        L10n.unlockYubikeyTitle,
                        isOn: boolBinding(
                            { s.yubiKeyUnlockEnabled },
                            { enabled in
                                if enabled {
                                    choosingYubiKeySlot = true
                                } else {
                                    setYubiKeyUnlock(false)
                                }
                            })
                    )
                    .disabled(enrollment.isBusy)
                    .settingsSearchTarget(.yubikey)
                } header: {
                    // The "Vault" header rides with the first visible section; only
                    // repeat it here when biometric unlock wasn't shown above.
                    if !s.biometricUnlockSupported { Text(L10n.homeVaultLabel) }
                } footer: {
                    Text(L10n.prefItemYubikeyUnlockNote)
                }
            }
            #if os(macOS)
            if !s.autoUnlockOptions.isEmpty {
                Section {
                    optionPicker(
                        L10n.prefItemAutoUnlockMethodTitle,
                        options: s.autoUnlockOptions,
                        currentTitle: s.autoUnlockOptions.first(where: { $0.selected })?.title ?? "",
                        set: { securityModel.setAutoUnlockMethod($0) }
                    )
                    .disabled(enrollment.isBusy)
                    .settingsSearchTarget(.autoUnlockMethod)
                    if s.autoUnlockFallbackVisible {
                        Toggle(
                            L10n.prefItemAutoUnlockFallbackTitle,
                            isOn: boolBinding({ s.autoUnlockFallback }, { securityModel.setAutoUnlockFallback($0) })
                        )
                        .disabled(enrollment.isBusy)
                        .settingsSearchTarget(.autoUnlockFallback)
                    }
                } footer: {
                    if s.autoUnlockFallbackVisible {
                        Text(L10n.prefItemAutoUnlockFallbackText)
                    } else {
                        Text(L10n.prefItemAutoUnlockMethodText)
                    }
                }
            }
            #endif
            Section {
                Toggle(
                    L10n.prefItemVaultLockTimeoutNeverTitle,
                    isOn: boolBinding({ s.vaultPersist }, { securityModel.setVaultPersist($0) })
                )
                .settingsSearchTarget(.persist)
                optionPicker(
                    L10n.prefItemVaultLockTimeoutTitle,
                    options: s.lockTimeoutOptions,
                    currentTitle: s.lockTimeoutTitle,
                    set: { securityModel.setVaultLockTimeout($0) }
                )
                .settingsSearchTarget(.lockTimeout)
                if s.lockAfterRebootVisible {
                    Toggle(
                        L10n.prefItemLockVaultAfterRebootText,
                        isOn: boolBinding({ s.lockAfterReboot }, { securityModel.setVaultLockAfterReboot($0) })
                    )
                    .settingsSearchTarget(.lockReboot)
                }
                Button(L10n.prefItemLockVaultTitle) { authModel.lockVault() }
                    .settingsSearchTarget(.lock)
            } header: {
                // Repeat the "Vault" header only if neither biometric nor YubiKey
                // section rendered it above.
                if !s.biometricUnlockSupported && !s.yubiKeyUnlockSupported { Text(L10n.homeVaultLabel) }
            } footer: {
                // The persist-vault security warning keeps its leading caution glyph
                // (color-plus-icon, not color alone) in the section footer.
                if s.vaultPersist {
                    Label(L10n.prefItemPersistVaultKeyNote, systemImage: "exclamationmark.triangle.fill")
                        .foregroundStyle(.secondary)
                }
            }
            Section(L10n.settingsClipboardHeaderTitle) {
                optionPicker(
                    L10n.prefItemClipboardAutoClearTitle,
                    options: s.clipboardAutoClearOptions,
                    currentTitle: s.clipboardAutoClearTitle,
                    set: { securityModel.setClipboardAutoClear($0) }
                )
                .settingsSearchTarget(.clipboard)
            }
            Section {
                optionPicker(
                    L10n.prefItemGeneratorHistoryRetentionTitle,
                    options: s.generatorHistoryRetentionOptions,
                    currentTitle: s.generatorHistoryRetentionTitle,
                    set: { securityModel.setGeneratorHistoryRetention($0) }
                )
                .settingsSearchTarget(.generatorHistoryRetention)
                Toggle(
                    L10n.prefItemConcealFieldsTitle,
                    isOn: boolBinding({ s.conceal }, { securityModel.setConcealFields($0) })
                )
                .settingsSearchTarget(.conceal)
                Toggle(
                    L10n.prefItemLoadWebsiteIconsTitle,
                    isOn: boolBinding({ s.websiteIcons }, { securityModel.setWebsiteIcons($0) }))
                Toggle(
                    L10n.prefItemLoadGravatarIconsTitle,
                    isOn: boolBinding({ s.gravatar }, { securityModel.setGravatar($0) }))
            } header: {
                Text(L10n.settingsPrivacyHeaderTitle)
            }
            Section(L10n.password) {
                Button(L10n.prefItemChangeMasterPasswordAction) { changingPassword = true }
                    .settingsSearchTarget(.changePassword)
                masterKdfRow
                    .settingsSearchTarget(.masterKdf)
            }
        }
        .navigationTitle(item.title)
        .observing(
            start: { securityModel.startSecuritySettingsObservation() },
            stop: { securityModel.stopSecuritySettingsObservation() }
        )
        .sheet(isPresented: $changingPassword) {
            ChangePasswordSheet(makeSession: sessions.makeChangePasswordSession)
        }
        .sheet(isPresented: $changingKdf) {
            ChangeKdfSheet(makeSession: sessions.makeChangeKdfSession)
        }
        .confirmationDialog(
            L10n.yubikeySlotPickerTitle,
            isPresented: $choosingYubiKeySlot,
            titleVisibility: .visible
        ) {
            Button(L10n.yubikeySlotLabel(1)) { beginYubiKeyEnroll(slot: 1) }
            Button(L10n.yubikeySlotLabel(2)) { beginYubiKeyEnroll(slot: 2) }
            Button(L10n.cancel, role: .cancel) {}
        } message: {
            Text(L10n.yubikeySlotPickerNote(SecuritySettingsModel.defaultYubiKeySlot))
        }
        .confirmationDialog(
            confirmationTitle,
            isPresented: Binding(
                get: { enrollment.confirmation != nil },
                set: { if !$0 { enrollment.confirmation = nil } }
            ),
            titleVisibility: .visible,
            presenting: enrollment.confirmation
        ) { choice in
            if choice.configured {
                Button(L10n.yubikeySlotUseExistingAction) {
                    setYubiKeyUnlock(true, slot: choice.slot)
                }
                Button(L10n.yubikeySlotOverwriteAction, role: .destructive) {
                    setYubiKeyUnlock(true, slot: choice.slot, provision: true, overwrite: true)
                }
            } else {
                Button(L10n.prefItemYubikeyUnlockProvisionSlotTitle) {
                    setYubiKeyUnlock(true, slot: choice.slot, provision: true)
                }
            }
            Button(L10n.cancel, role: .cancel) {}
        } message: { choice in
            let note =
                choice.configured
                ? L10n.yubikeySlotOverwriteWarning
                : L10n.prefItemYubikeyUnlockConfirmMessageEmpty(String(choice.slot))
            Text("\(note)\n\n\(L10n.yubikeyProvisionWarning)")
        }
        .alert(
            enrollment.error?.title ?? "",
            isPresented: Binding(
                get: { enrollment.error != nil },
                set: { if !$0 { enrollment.error = nil } }
            ),
            presenting: enrollment.error
        ) { error in
            Button(L10n.retry) {
                if error.retryWithExistingSlot {
                    setYubiKeyUnlock(true, slot: Int(error.slot))
                } else {
                    beginYubiKeyEnroll(slot: Int(error.slot))
                }
            }
            Button(L10n.yubikeyCopyDetails) { securityModel.copyYubiKeyErrorDetails(error) }
            Button(L10n.close, role: .cancel) {}
        } message: { error in
            Text("\(L10n.yubikeySlotLabel(Int(error.slot)))\n\(error.text)")
        }
        .onDisappear {
            choosingYubiKeySlot = false
            enrollment.stop()
        }
    }

    private var confirmationTitle: String {
        guard let choice = enrollment.confirmation, choice.configured else {
            return L10n.prefItemYubikeyUnlockConfirmTitle
        }
        return L10n.yubikeySlotConfiguredWarning(choice.slot)
    }

    /// Opens the key derivation editor; the summary names the current key derivation.
    private var masterKdfRow: some View {
        SheetEditRow(title: L10n.masterkdfTitle, action: { changingKdf = true }) {
            if let summary = s.masterKdfSummary {
                Text(summary)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
        .accessibilityValue(s.masterKdfSummary ?? "")
    }

    private func beginYubiKeyEnroll(slot: Int) {
        enrollment.inspect(slot: slot) { complete in
            BridgeObservation(securityModel.inspectYubiKeySlot(slot, onResult: complete))
        }
    }

    private func setYubiKeyUnlock(
        _ enabled: Bool, slot: Int = SecuritySettingsModel.defaultYubiKeySlot,
        provision: Bool = false, overwrite: Bool = false
    ) {
        enrollment.update { complete in
            BridgeObservation(
                securityModel.setYubiKeyUnlock(
                    enabled, slot: slot, provision: provision, overwrite: overwrite, onResult: complete)
            )
        }
    }
}

struct DeveloperSettingsView: View {
    @Environment(SshAgentModel.self) private var sshAgentModel
    #if os(macOS)
    @Environment(GpgAgentModel.self) private var gpgAgentModel
    @Environment(LaunchAtLoginModel.self) private var launchAtLoginModel
    @Environment(SessionFactory.self) private var sessions
    @State private var cli = FormPresentation<CliModel>(stop: { $0.close() })
    #endif
    let item: SettingsItemSnapshot

    private enum Dialog: String, Identifiable {
        case clientSetup, filters, history
        var id: String { rawValue }
    }

    @State private var dialog: Dialog?

    private var s: SshAgentSettingsSnapshot { sshAgentModel.sshAgentSettings }
    private var status: SshAgentStatusSnapshot { sshAgentModel.sshAgentStatus }

    private var searchReady: Bool {
        #if os(macOS)
        s.loaded && gpgAgentModel.gpgAgentSettings.loaded && cli.model?.snapshot != nil
        #else
        s.loaded
        #endif
    }

    private var searchAliases: [SettingsSearchTarget: SettingsSearchTarget] {
        // The MCP page opens from the Environments page.
        var aliases: [SettingsSearchTarget: SettingsSearchTarget] = [.mcpHistory: .envHistory]
        if !(status.running && status.sshAuthSock != nil) {
            aliases[.sshSocket] = .sshEnable
        }
        return aliases
    }

    var body: some View {
        SettingsForm(ready: searchReady, aliases: searchAliases) {
            #if os(macOS)
            sshAgentSection
            approvalsSection
            keysSection
            GpgAgentSettingsSections()
            // Builds that serve no command of the CLI have no CLI path.
            if cli.model?.snapshot?.path != nil {
                Section(L10n.cliTitle) {
                    // Search reveals the row that opens the page with the request log.
                    NavigationLink(L10n.cliTitle) { CliScreen().reservesNavigationOverflowBarSpace() }
                        .settingsSearchTarget(.cliHistory)
                    Text(L10n.cliNote).foregroundStyle(.secondary)
                }
            }
            Section(L10n.environmentsTitle) {
                NavigationLink(L10n.environmentsTitle) { EnvironmentsScreen().reservesNavigationOverflowBarSpace() }
                    .settingsSearchTarget(.envHistory)
                Text(L10n.environmentsDescription).foregroundStyle(.secondary)
            }
            Section {
                optionPicker(
                    L10n.prefItemAgentHistoryRetentionTitle,
                    options: s.historyRetentionOptions,
                    currentTitle: s.historyRetentionTitle,
                    set: { sshAgentModel.setAgentHistoryRetention(optionId: $0) }
                )
                .settingsSearchTarget(.agentHistoryRetention)
            } header: {
                Text(L10n.prefItemAgentHistoryTitle)
            } footer: {
                Text(L10n.prefItemAgentHistoryRetentionNote)
            }
            #else
            Section(L10n.agentTitle(L10n.protocolSsh)) {
                Label(L10n.agentBinaryUnavailableText, systemImage: "xmark.circle")
                    .foregroundStyle(.secondary)
            }
            #endif
        }
        .navigationTitle(item.title)
        #if os(macOS)
        .observing(
            start: {
                sshAgentModel.startSshAgentSettingsObservation()
                sshAgentModel.startSshAgentObservation()
                gpgAgentModel.startGpgAgentObservation()
                gpgAgentModel.startGpgAgentSettingsObservation()
                launchAtLoginModel.startLaunchAtLoginObservation()
                cli.start(makeModel: sessions.makeCliModel)
            },
            stop: {
                sshAgentModel.stopSshAgentSettingsObservation()
                gpgAgentModel.stopGpgAgentSettingsObservation()
                launchAtLoginModel.stopLaunchAtLoginObservation()
                cli.close()
            }
        )
        .sheet(item: $dialog) { dialog in
            switch dialog {
            case .clientSetup:
                ModalSheet(title: L10n.agentSetupTitle(L10n.protocolSsh)) {
                    SshAgentSetupView()
                }
            case .filters:
                AgentFiltersView(
                    title: L10n.agentFiltersTitle(L10n.protocolSsh),
                    lockedText: L10n.sshAgentFiltersLockedText,
                    makeSession: sshAgentModel.makeFiltersSession
                )
            case .history:
                ModalSheet(title: L10n.agentHistoryHeaderTitle(L10n.protocolSsh)) {
                    SshAgentHistoryScreen(makeSession: sshAgentModel.makeHistorySession)
                }
            }
        }
        #endif
    }

    @ViewBuilder
    private var sshAgentSection: some View {
        Section {
            Toggle(
                L10n.prefItemSshAgentEnableTitle,
                isOn: Binding(
                    get: { s.enabled },
                    set: { sshAgentModel.setSshAgentEnabled($0) }
                )
            )
            // Allow switching OFF even when the binary is missing, so the
            // preference can't get stuck enabled on an unsupported build.
            .disabled(status.state == SshAgentRunState.unsupported && !s.enabled)
            .settingsSearchTarget(.sshEnable)
            statusRow
                .settingsSearchTarget(.sshStatus)
            if let sock = status.sshAuthSock, status.running {
                VStack(alignment: .leading, spacing: 4) {
                    Text(L10n.sshAgentSetupClientSocketNote)
                        .font(.callout)
                        .foregroundStyle(.secondary)
                    Text("export SSH_AUTH_SOCK=\(sock)")
                        .font(.callout.monospaced())
                        .textSelection(.enabled)
                }
                .settingsSearchTarget(.sshSocket)
            }
            Button(L10n.agentSetupTitle(L10n.protocolSsh)) { dialog = .clientSetup }
                .settingsSearchTarget(.sshSetup)
        } header: {
            Text(L10n.agentTitle(L10n.protocolSsh))
        } footer: {
            Text(L10n.prefItemSshAgentDescription)
        }
    }

    @ViewBuilder
    private var statusRow: some View {
        switch status.state {
        case SshAgentRunState.ready:
            Label(L10n.statusRunning, systemImage: "checkmark.circle.fill")
                .foregroundStyle(.green)
        case SshAgentRunState.starting:
            HStack(spacing: 8) {
                ProgressView().controlSize(.small)
                Text(L10n.statusStarting).foregroundStyle(.secondary)
            }
        case SshAgentRunState.failed:
            Label(L10n.statusFailedToStart, systemImage: "exclamationmark.triangle.fill")
                .foregroundStyle(.orange)
        case SshAgentRunState.unsupported:
            Label(L10n.agentBinaryUnavailableText, systemImage: "xmark.circle")
                .foregroundStyle(.secondary)
        default:
            Label(L10n.prefItemAgentStatusStopped, systemImage: "stop.circle")
                .foregroundStyle(.secondary)
        }
    }

    @ViewBuilder
    private var approvalsSection: some View {
        Section {
            optionPicker(
                L10n.prefItemAgentApprovalWindowTitle,
                options: s.approvalWindowOptions,
                currentTitle: s.approvalWindowTitle,
                set: { sshAgentModel.setSshAgentApprovalWindow(optionId: $0) }
            )
            .settingsSearchTarget(.sshApproval)
            optionPicker(
                L10n.prefItemAgentApprovalTimeoutTitle,
                options: s.approvalTimeoutOptions,
                currentTitle: s.approvalTimeoutTitle,
                set: { sshAgentModel.setSshAgentApprovalTimeout(optionId: $0) }
            )
            .settingsSearchTarget(.sshApprovalTimeout)
        } header: {
            Text(L10n.agentApprovalsHeaderTitle)
        } footer: {
            Text(L10n.prefItemSshAgentApprovalRememberNote)
        }
    }

    #if os(macOS)
    @ViewBuilder
    private var keysSection: some View {
        // Display-key-names toggle in its own section so its explanation renders as
        // the native inset footnote instead of a full-width gray row.
        Section {
            Toggle(
                L10n.prefItemAgentDisplayKeyNamesTitle,
                isOn: Binding(
                    get: { s.displayKeyNames },
                    set: { sshAgentModel.setSshAgentDisplayKeyNames($0) }
                )
            )
            .settingsSearchTarget(.sshNames)
        } header: {
            Text(L10n.agentKeysHeaderTitle)
        } footer: {
            Text(L10n.prefItemAgentDisplayKeyNamesNote)
        }
        Section {
            Button {
                dialog = .filters
            } label: {
                HStack {
                    Label(L10n.agentFiltersTitle(L10n.protocolSsh), systemImage: "line.3.horizontal.decrease.circle")
                    Spacer()
                    Text(
                        s.filterActive
                            ? L10n.prefItemAgentFiltersSummaryActive : L10n.prefItemAgentFiltersSummaryAll
                    )
                    .font(.callout)
                    .foregroundStyle(.secondary)
                }
            }
            .settingsSearchTarget(.sshFilters)
        }
        LaunchAtLoginSection()
        Section {
            Button {
                dialog = .history
            } label: {
                Label(L10n.prefItemAgentHistoryTitle, systemImage: "clock.arrow.circlepath")
            }
            .settingsSearchTarget(.sshHistory)
        }
    }
    #endif
}

struct WatchtowerSettingsView: View {
    @Environment(WatchtowerModel.self) private var watchtowerModel
    let item: SettingsItemSnapshot

    @State private var editingToken = false

    private var s: WatchtowerSettingsSnapshot { watchtowerModel.watchtowerSettings }

    private func boolBinding(
        _ get: @escaping @MainActor @Sendable () -> Bool,
        _ set: @escaping @MainActor @Sendable (Bool) -> Void
    ) -> Binding<Bool> {
        Binding(
            get: { get() },
            set: { value in set(value) }
        )
    }

    var body: some View {
        SettingsForm(ready: s.loaded) {
            Section {
                Toggle(
                    L10n.prefItemCheckPinPasswordsTitle,
                    isOn: boolBinding({ s.checkPinPasswords }, { watchtowerModel.setCheckPinPasswords($0) })
                )
                .settingsSearchTarget(.pinPasswords)
            } footer: {
                Text(L10n.prefItemCheckPinPasswordsText(Int(KeyguardConstants.shared.PIN_CODE_MAX_LENGTH)))
            }
            Section {
                Toggle(
                    L10n.prefItemCheckPwnedPasswordsTitle,
                    isOn: boolBinding({ s.checkPwnedPasswords }, { watchtowerModel.setCheckPwnedPasswords($0) })
                )
                .settingsSearchTarget(.pwnedPasswords)
                Toggle(
                    L10n.prefItemCheckPwnedServicesTitle,
                    isOn: boolBinding({ s.checkPwnedServices }, { watchtowerModel.setCheckPwnedServices($0) })
                )
                .settingsSearchTarget(.pwnedServices)
                hibpTokenRow
                    .settingsSearchTarget(.hibpToken)
            } header: {
                Text(L10n.prefItemHibpHeaderTitle)
            } footer: {
                poweredByFooter("haveibeenpwned.com", url: KeyguardUrls.shared.HAVE_I_BEEN_PWNED)
            }
            Section {
                Toggle(
                    L10n.prefItemCheckInactive2faTitle,
                    isOn: boolBinding({ s.checkTwoFa }, { watchtowerModel.setCheckTwoFa($0) })
                )
                .settingsSearchTarget(.twoFa)
            } header: {
                Text(L10n.tfaDirectoryTitle)
            } footer: {
                poweredByFooter("2fa.directory", url: KeyguardUrls.shared.TWO_FA_DIRECTORY)
            }
            Section {
                Toggle(
                    L10n.prefItemCheckInactivePasskeysTitle,
                    isOn: boolBinding({ s.checkPasskeys }, { watchtowerModel.setCheckPasskeys($0) })
                )
                .settingsSearchTarget(.passkeys)
            } header: {
                Text(L10n.passkeysDirectoryTitle)
            } footer: {
                poweredByFooter("passkeys.directory", url: KeyguardUrls.shared.PASSKEYS_DIRECTORY)
            }
        }
        .navigationTitle(item.title)
        .observing(
            start: { watchtowerModel.startWatchtowerSettingsObservation() },
            stop: { watchtowerModel.stopWatchtowerSettingsObservation() }
        )
        .sheet(isPresented: $editingToken) {
            HibpTokenEditor(
                currentToken: s.hibpApiToken ?? "",
                isValidToken: watchtowerModel.isValidHibpApiToken
            ) { newToken in
                _ = watchtowerModel.setHibpApiToken(newToken)
            }
        }
    }

    private var hibpTokenRow: some View {
        SheetEditRow(title: L10n.apiKey, action: { editingToken = true }) {
            if let token = s.hibpApiToken, !token.isEmpty {
                HStack(spacing: 6) {
                    Text(Self.maskedToken(token))
                        .font(.caption.monospaced())
                        .foregroundStyle(.secondary)
                    hibpStatusBadge
                }
            } else {
                Text(L10n.prefItemHibpApiTokenNote)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
        .accessibilityHint(L10n.prefItemHibpApiTokenNote)
    }

    @ViewBuilder
    private var hibpStatusBadge: some View {
        switch s.hibpCheckState {
        case "checking":
            HStack(spacing: 4) {
                ProgressView().controlSize(.mini)
                Text(L10n.prefItemHibpApiTokenStatusChecking).font(.caption2)
            }
            .foregroundStyle(.secondary)
        case "verified":
            Label(L10n.prefItemHibpApiTokenStatusVerified, systemImage: "checkmark.circle.fill")
                .font(.caption2).labelStyle(.titleAndIcon).foregroundStyle(.green)
        case "rejected":
            Label(L10n.prefItemHibpApiTokenStatusRejected, systemImage: "xmark.circle.fill")
                .font(.caption2).labelStyle(.titleAndIcon).foregroundStyle(.red)
        case "failed":
            Label(L10n.prefItemHibpApiTokenCheckFailed, systemImage: "exclamationmark.triangle.fill")
                .font(.caption2).labelStyle(.titleAndIcon).foregroundStyle(.orange)
        default:
            EmptyView()
        }
    }

    private static func maskedToken(_ token: String) -> String {
        guard token.count > 4 else { return String(repeating: "•", count: token.count) }
        return token.prefix(4) + String(repeating: "•", count: max(0, token.count - 4))
    }
}

/// An empty token clears the key.
private struct HibpTokenEditor: View {
    let currentToken: String
    let isValidToken: @MainActor (String) -> Bool
    let onSave: (String) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var token: String = ""

    private var trimmed: String { token.trimmingCharacters(in: .whitespacesAndNewlines) }

    private var isValid: Bool { isValidToken(trimmed) }

    var body: some View {
        ModalSheet(
            title: L10n.prefItemHibpApiTokenTitle,
            width: 460,
            height: 300,
            // Full-height on iOS so the text field clears the software keyboard; a
            // .medium-only detent can't expand to fit it (no-op on macOS).
            detents: [.large],
            dismissLabel: L10n.cancel
        ) {
            Form {
                Section {
                    TextField(L10n.prefItemHibpApiTokenFieldLabel, text: $token)
                        .font(.body.monospaced())
                        #if os(iOS)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                        #endif
                } footer: {
                    VStack(alignment: .leading, spacing: 8) {
                        Text(L10n.prefItemHibpApiTokenInputNote)
                        if !trimmed.isEmpty && !isValid {
                            Label(
                                L10n.prefItemHibpApiTokenErrorPlural(
                                    Int(KeyguardConstants.shared.HIBP_API_TOKEN_LENGTH)),
                                systemImage: "exclamationmark.triangle"
                            )
                            .foregroundStyle(.red)
                        }
                    }
                }
            }
            .formStyle(.grouped)
        } actions: {
            Button(L10n.save) {
                onSave(trimmed)
                dismiss()
            }
            .keyboardShortcut(.defaultAction)
            .disabled(!isValid)
        }
        .onAppear { token = currentToken }
    }
}

struct DisplaySettingsView: View {
    @Environment(AppPreferencesModel.self) private var preferencesModel
    @Environment(SecuritySettingsModel.self) private var securityModel
    let item: SettingsItemSnapshot

    private var s: AppearanceSettingsSnapshot { preferencesModel.appearanceSettings }

    private func boolBinding(
        _ get: @escaping @MainActor @Sendable () -> Bool,
        _ set: @escaping @MainActor @Sendable (Bool) -> Void
    ) -> Binding<Bool> {
        Binding(
            get: { get() },
            set: { value in set(value) }
        )
    }

    var body: some View {
        SettingsForm(ready: s.loaded) {
            Section {
                optionPicker(L10n.prefItemLocaleTitle, options: s.localeOptions, currentTitle: s.localeTitle) {
                    preferencesModel.setLocale($0)
                }
                .settingsSearchTarget(.locale)
            } header: {
                Text(L10n.prefItemLocaleTitle)
            } footer: {
                Text(L10n.prefItemAppearanceRestartNote)
            }
            Section(L10n.prefItemColorSchemeSelectionTitle) {
                optionPicker(L10n.prefItemColorSchemeTitle, options: s.themeOptions, currentTitle: s.themeTitle) {
                    preferencesModel.setTheme($0)
                }
                .settingsSearchTarget(.theme)
                optionPicker(L10n.prefItemColorAccentTitle, options: s.accentOptions, currentTitle: s.accentTitle) {
                    preferencesModel.setColors($0)
                }
                .settingsSearchTarget(.accent)
            }
            Section(L10n.settingsNavigationHeaderTitle) {
                NavigationLink {
                    NavigationItemsSettingsView()
                        .reservesNavigationOverflowBarSpace()
                } label: {
                    Label(L10n.settingsNavigationItemsHeaderTitle, systemImage: "list.bullet.rectangle")
                }
                .settingsSearchTarget(.navigation)
                Toggle(
                    L10n.prefItemNavLabelShortTitle,
                    isOn: boolBinding({ s.navLabel }, { preferencesModel.setNavLabel($0) })
                )
                .settingsSearchTarget(.navigationLabels)
                Toggle(
                    L10n.prefItemRenderMarkdownTitle,
                    isOn: boolBinding({ s.markdown }, { preferencesModel.setMarkdown($0) })
                )
                .settingsSearchTarget(.markdown)
            }
            Section(L10n.settingsIconsHeaderTitle) {
                Toggle(
                    L10n.prefItemLoadWebsiteIconsTitle,
                    isOn: boolBinding({ s.websiteIcons }, { securityModel.setWebsiteIcons($0) })
                )
                .settingsSearchTarget(.websiteIcons)
                Toggle(
                    L10n.prefItemLoadGravatarIconsTitle,
                    isOn: boolBinding({ s.gravatar }, { securityModel.setGravatar($0) })
                )
                .settingsSearchTarget(.gravatar)
            }
        }
        .navigationTitle(item.title)
        .observing(
            start: { preferencesModel.startAppearanceSettingsObservation() },
            stop: { preferencesModel.stopAppearanceSettingsObservation() }
        )
    }
}

/// Forwards the chosen opaque option id; falls back to a static row until the options have loaded.
///
/// A stored value that is none of the options shows as an extra `currentTitle` row,
/// so it does not show as the first option. Picking that row does nothing.
/// With an empty `currentTitle` the picker shows the first option instead.
@MainActor
@ViewBuilder
func optionPicker(
    _ title: String,
    options: [SettingOptionSnapshot],
    currentTitle: String,
    set: @escaping (String) -> Void
) -> some View {
    if options.isEmpty {
        HStack {
            Text(title)
            Spacer()
            Text(currentTitle).foregroundStyle(.secondary)
        }
    } else {
        let selectedId = options.first(where: { $0.selected })?.id
        let showsCurrent = selectedId == nil && !currentTitle.isEmpty
        // The `nil` tag is the extra row of the current value.
        Picker(
            title,
            selection: Binding<String?>(
                get: { selectedId ?? (showsCurrent ? nil : options.first?.id) },
                set: { id in
                    if let id { set(id) }
                }
            )
        ) {
            if showsCurrent {
                Text(currentTitle).tag(String?.none)
            }
            ForEach(options, id: \.id) { option in
                Text(option.title).tag(String?.some(option.id))
            }
        }
    }
}

/// Shared empty-state body for a not-yet-implemented settings sub-route.
struct SettingsPlaceholder: View {
    let item: SettingsItemSnapshot

    var body: some View {
        ContentUnavailableView {
            Label(item.title, systemImage: SettingsIcon.symbol(for: item.id))
        } description: {
            if let text = item.text, !text.isEmpty {
                Text(text)
            }
        }
        .navigationTitle(item.title)
    }
}
