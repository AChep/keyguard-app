#if os(iOS)
import SwiftUI
import KeyguardShared

struct PhoneShareView: View {
    var initial: VaultQrResult? = nil
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @Environment(SessionFactory.self) private var sessions
    @State private var session: PhoneShareSession?
    @State private var snapshot: PhoneShareSnapshot?
    @State private var scanning = false
    @State private var clock = ShareClock()

    private var live: Bool {
        guard let stage = snapshot?.stage else { return false }
        return !["SCAN", "ENDED", "FAILED", "EMPTY"].contains(stage)
    }

    var body: some View {
        NavigationStack {
            Group {
                if let state = snapshot, let session {
                    content(state, session)
                } else {
                    LoadingIndicator()
                }
            }
            .navigationTitle(snapshot?.stage == "REVIEW" ? L10n.phoneShareFill : L10n.phoneShareTitle)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    switch snapshot?.stage {
                    case "SCAN", nil:
                        Button(L10n.close) { dismiss() }
                    case "CONNECTING", "CODE":
                        Button(L10n.cancel) { session?.end() }
                    case "CHECKING", "REVIEW":
                        Button(L10n.phoneShareEndAccessButton, role: .destructive) { session?.end() }
                    default:
                        EmptyView()
                    }
                }
            }
            .sheet(isPresented: $scanning) {
                QRScannerView { value in session?.scan(value: value) }
            }
        }
        .localElevatedAccessHost(.vaultShare, isEnabled: live)
        .interactiveDismissDisabled(live)
        .onAppear {
            guard session == nil else { return }
            let owner = sessions.makePhoneShareSession()
            session = owner
            _ = owner.observe(
                onChange: { snapshot = $0 },
                onSeconds: { clock.seconds = $0.intValue },
                onClose: { dismiss() }
            )
        }
        .onChange(of: phase) { _, next in
            if live && next.endsVaultShare(verifying: snapshot?.stage == "CHECKING") { session?.end() }
        }
        .onDisappear {
            session?.close()
            session = nil
            snapshot = nil
        }
    }

    @ViewBuilder
    private func content(_ state: PhoneShareSnapshot, _ session: PhoneShareSession) -> some View {
        switch state.stage {
        case "SCAN":
            PhoneShareIntro(scanned: initial != nil) {
                if let initial {
                    if let code = initial.take() { session.scan(value: code) }
                } else {
                    scanning = true
                }
            }
        case "CODE", "CONFIRM":
            ShareVerification(
                title: state.stage == "CODE" ? L10n.phoneShareCodeTitle : L10n.phoneShareConfirmTitle,
                digits: state.digits, seconds: clock.seconds,
                confirm: state.stage == "CONFIRM" ? { session.confirm() } : nil,
                cancel: { session.end() })
        case "READY":
            ShareStatus(
                systemImage: "macwindow",
                title: L10n.phoneShareReadyTitle,
                detail: L10n.phoneShareReadyText
            ) {
                LiveShareCountdown(clock: clock)
            }
            .wizardFooter {
                Button(role: .destructive) {
                    session.end()
                } label: {
                    Label(L10n.phoneShareEndAccessButton, systemImage: ShareOutcome.ended.symbol)
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.bordered)
                .controlSize(.large)
            }
        case "REVIEW":
            PhoneShareReview(session: session, state: state, clock: clock)
                .id(state.request)
        case "ENDED":
            ShareResult(title: L10n.phoneShareEndedTitle, outcome: .ended)
        case "FAILED":
            ShareResult(title: L10n.phoneShareFailedTitle, detail: L10n.phoneShareFailedText, outcome: .failed)
        case "EMPTY":
            ShareResult(title: L10n.autofillNoMatchingLogins, detail: L10n.phoneShareEmptyText, outcome: .empty)
        case "CHECKING":
            ShareStatus(systemImage: nil, title: L10n.phoneShareCheckingTitle)
        default:
            ShareStatus(
                systemImage: nil, title: L10n.passkeyHybridConnecting, detail: L10n.passkeyHybridConnectingText)
        }
    }
}

struct PhoneShareIntro: View {
    let scanned: Bool
    let scan: () -> Void

    var body: some View {
        ShareIntro(
            steps: [
                (
                    "puzzlepiece.extension", scanned ? L10n.phoneShareCheckStepTitle : L10n.phoneShareScanStepTitle,
                    scanned
                        ? L10n.scanqrConfirmBrowserText
                        : L10n.phoneShareScanText(
                            L10n.browserExtensionPhoneUseButton, L10n.browserExtensionPhoneShowQrButton)
                ),
                (
                    "checkmark.shield", L10n.vaultShareVerifyStepTitle,
                    scanned ? L10n.phoneShareScannedVerifyStepText : L10n.phoneShareVerifyStepText
                ),
                ("key", L10n.phoneShareFill, L10n.phoneShareFillStepText),
            ],
            infoText: L10n.phoneShareEncryptionText,
            warning: L10n.phoneShareScanWarning, scanned: scanned, scan: scan
        ) {
            ShareIntroHeader(title: L10n.phoneShareScanTitle, detail: L10n.phoneShareIntroText)
        }
    }
}

private struct PhoneShareReview: View {
    let session: PhoneShareSession
    let state: PhoneShareSnapshot
    let clock: ShareClock
    @Environment(\.locale) private var locale
    @Environment(\.compactWizardLayout) private var compact
    @State private var selected: PhoneShareLogin?
    @State private var timed = false
    @State private var selection: Set<String> = []
    @State private var accounts: [PhoneScopeLogin.Key: [PhoneScopeLogin]] = [:]

    private var scopeKey: PhoneScopeLogin.Key? {
        guard timed, let selected else { return nil }
        return PhoneScopeLogin.Key(accountId: selected.accountId, locale: locale)
    }

    var body: some View {
        ShareReviewList {
            // The website that asks, as the access requests show where a request comes
            // from: the full address left to right, wrapped rather than cut, with a
            // plain globe instead of an icon from the web.
            Section {
                HStack(alignment: .firstTextBaseline, spacing: 12) {
                    if !compact {
                        Image(systemName: "globe")
                            .font(.title3)
                            .foregroundStyle(.tint)
                            .frame(width: 28)
                            .accessibilityHidden(true)
                    }
                    VStack(alignment: .leading, spacing: 2) {
                        Text(verbatim: state.origin)
                            .typesettingLanguage(.nonLinguistic)
                            .font(.headline)
                            .environment(\.layoutDirection, .leftToRight)
                            .fixedSize(horizontal: false, vertical: true)
                            .textSelection(.enabled)
                        Text(
                            [state.username ? L10n.username : nil, state.password ? L10n.password : nil]
                                .compactMap { $0 }.formatted(.list(type: .and))
                        )
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .accessibilityElement(children: .combine)
                .padding(.vertical, 4)
                if compact { LiveShareCountdown(clock: clock) }
                if let url = state.url, url != state.origin + "/" {
                    DisclosureGroup(L10n.phoneShareFullAddressLabel) {
                        Text(verbatim: url)
                            .typesettingLanguage(.nonLinguistic)
                            .font(.footnote)
                            .environment(\.layoutDirection, .leftToRight)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                if compact { Text(L10n.phoneShareOriginNote).font(.subheadline).foregroundStyle(.secondary) }
            }

            loginChoices(state.matches, title: L10n.phoneShareChooseLoginTitle)
            loginChoices(state.suggestions, title: L10n.autofillSuggested)
            if let selected {
                if state.canExtend {
                    Section {
                        duration(false, selected)
                        duration(true, selected)
                    } header: {
                        Text(L10n.phoneShareDurationTitle)
                    } footer: {
                        if timed { Text(L10n.phoneShareScopeNote) }
                    }
                    if let scopeKey {
                        if let account = accounts[scopeKey] {
                            scope(selected, account)
                        } else {
                            ProgressView(L10n.loading)
                        }
                    }
                }
                if state.password {
                    Section {
                        Text(L10n.phoneSharePasswordRetentionWarning).font(.subheadline).foregroundStyle(.secondary)
                    }
                }
            }
        } actions: {
            PhoneReviewActions(
                compact: compact, count: timed ? selection.count : nil,
                approve: state.canExtend && !timed ? L10n.phoneShareDurationOnce : L10n.phoneShareApproveButton,
                onApprove: approve,
                onDecline: {
                    session.decide(request: state.request, login: nil, selection: [])
                })
        }
        .safeAreaInset(edge: .top, spacing: 0) {
            if !compact {
                LiveShareCountdown(clock: clock)
                    .padding(.horizontal, 20)
                    .padding(.vertical, 8)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(.bar)
            }
        }
        .task(id: scopeKey) {
            guard let scopeKey, accounts[scopeKey] == nil else { return }
            let rows = state.scope(accountId: scopeKey.accountId).map(PhoneScopeLogin.init)
            guard let ordered = try? await PhoneScopeLogin.sorted(rows, locale: scopeKey.locale),
                !Task.isCancelled
            else { return }
            accounts[scopeKey] = ordered
        }
    }

    private var approve: (() -> Void)? {
        guard let selected else { return nil }
        if let scopeKey, accounts[scopeKey] == nil { return nil }
        return {
            session.decide(
                request: state.request, login: selected.id,
                selection: timed ? Array(selection) : [])
        }
    }

    private func duration(_ extend: Bool, _ login: PhoneShareLogin) -> some View {
        WizardChoiceRow(
            title: extend ? L10n.phoneShareDurationTimedPlural(Int(state.grantMinutes)) : L10n.phoneShareDurationOnce,
            systemImage: extend ? "clock" : "1.circle",
            selected: timed == extend
        ) {
            guard extend != timed else { return }
            timed = extend
            selection = [login.id]
        }
    }

    @ViewBuilder
    private func loginChoices(_ logins: [PhoneShareLogin], title: String) -> some View {
        if !logins.isEmpty {
            Section(title) {
                ForEach(logins, id: \.id) { login in
                    WizardChoiceRow(
                        title: login.title, detail: login.account, systemImage: "key",
                        selected: selected?.id == login.id
                    ) {
                        guard selected?.id != login.id else { return }
                        selected = login
                        timed = false
                        selection = [login.id]
                    }
                    if login.suggested && selected?.id == login.id {
                        ShareWarning(text: L10n.browserExtensionApprovalUnmatchedNote(state.origin))
                    }
                }
            }
        }
    }

    private func scope(_ selected: PhoneShareLogin, _ account: [PhoneScopeLogin]) -> some View {
        Section {
            if account.count > 1 {
                Toggle(
                    L10n.phoneShareSelectAllLogins,
                    isOn: Binding(
                        get: { selection.count == account.count },
                        set: {
                            selection = $0 ? Set(account.map(\.id)) : [selected.id]
                        }
                    ))
            }
            ForEach(account, id: \.id) { login in
                if login.id == selected.id {
                    HStack {
                        ShareRowLabel(title: login.title, detail: L10n.phoneShareRequiredLoginNote, systemImage: "key")
                        Image(systemName: "lock").accessibilityHidden(true)
                    }
                    .accessibilityElement(children: .combine)
                    .accessibilityAddTraits(.isSelected)
                } else {
                    let included = selection.contains(login.id)
                    Button {
                        if included { selection.remove(login.id) } else { selection.insert(login.id) }
                    } label: {
                        ShareRowLabel(title: login.title, detail: "", systemImage: "key", selected: included)
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(included ? .isSelected : [])
                }
            }
        } header: {
            Text(verbatim: L10n.phoneShareScopeTitle(selected.account))
            if compact { Text(L10n.phoneShareSelectedLoginsPlural(selection.count)) }
        }
    }
}

struct PhoneReviewActions: View {
    let compact: Bool
    let count: Int?
    let approve: String
    let onApprove: (() -> Void)?
    let onDecline: () -> Void

    var body: some View {
        VStack(spacing: 8) {
            ShareWarning(text: compact ? L10n.phoneShareAddressWarning : L10n.phoneShareOriginWarning)
            if !compact, let count {
                Text(L10n.phoneShareSelectedLoginsPlural(count))
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
            ShareDecision(
                decline: L10n.ipcApprovalDeny, onDecline: onDecline,
                approve: approve, onApprove: onApprove)
        }
    }
}

#Preview("Share with a browser") {
    PhoneShareIntro(scanned: false, scan: {})
}
#endif
