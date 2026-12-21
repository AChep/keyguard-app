#if os(iOS)
import SwiftUI
import KeyguardShared

struct ScannedAuthenticatorView: View {
    let result: VaultQrResult
    @Environment(SessionFactory.self) private var sessions
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @State private var session: VaultAuthenticatorSession?
    @State private var snapshot: VaultAuthenticatorSnapshot?
    @State private var query = ""
    @State private var password = ""

    var body: some View {
        NavigationStack {
            Group {
                if let snapshot, let session {
                    content(snapshot, session: session)
                        .id(snapshot.revision)
                } else {
                    ProgressView()
                }
            }
            .navigationTitle(L10n.scanqrAuthenticatorTitle)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if snapshot?.step != "SAVED" && snapshot?.step != "FAILED" {
                    ToolbarItem(placement: .cancellationAction) {
                        Button(L10n.cancel, role: .cancel) { dismiss() }
                    }
                }
            }
        }
        .onAppear {
            guard session == nil else { return }
            let owner = sessions.makeVaultAuthenticatorSession(result)
            session = owner
            _ = owner.observe(
                onChange: {
                    password = ""
                    query = ""
                    snapshot = $0
                },
                onClose: { dismiss() })
        }
        .onChange(of: phase) { _, newPhase in
            if newPhase != .active { password = "" }
        }
        .onDisappear {
            session?.close()
            session = nil
            snapshot = nil
            password = ""
        }
    }

    @ViewBuilder
    private func content(_ state: VaultAuthenticatorSnapshot, session: VaultAuthenticatorSession) -> some View {
        switch state.step {
        case "KEYS", "TARGET":
            picker(state, session: session)
        case "CONFIRM":
            if let row = state.rows.first {
                Form {
                    Section(state.title) {
                        if !state.detail.isEmpty && state.detail != state.title { Text(verbatim: state.detail) }
                        ShareRowLabel(
                            title: row.title, detail: row.detail,
                            systemImage: row.create ? "plus" : "key"
                        )
                        if row.create { Text(L10n.otpMigrationTargetNew).foregroundStyle(.secondary) }
                    }
                    if row.replaces {
                        Section {
                            DetailNoteRow(text: L10n.scanqrAuthenticatorReplaceWarning, severity: .warning)
                        }
                    }
                    if row.reprompt {
                        Section { SecureField(L10n.appPassword, text: $password) }
                    }
                }
                .wizardFooter {
                    ShareDecision(
                        decline: L10n.otpMigrationPickerTitle,
                        onDecline: { session.submit(revision: state.revision, index: -1, password: "") },
                        approve: row.replaces ? L10n.scanqrAuthenticatorReplaceButton : L10n.save,
                        onApprove: row.reprompt && password.isEmpty
                            ? nil
                            : {
                                session.submit(revision: state.revision, index: 0, password: password)
                                password = ""
                            })
                }
            }
        case "SAVED":
            ShareResult(title: L10n.scanqrAuthenticatorSavedTitle, outcome: .received)
        case "FAILED":
            ShareResult(title: L10n.scanqrAuthenticatorError, outcome: .failed)
        default:
            ProgressView()
        }
    }

    private func picker(_ state: VaultAuthenticatorSnapshot, session: VaultAuthenticatorSession) -> some View {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        let matches = state.rows.filter {
            term.isEmpty || $0.title.localizedCaseInsensitiveContains(term)
                || $0.detail.localizedCaseInsensitiveContains(term)
        }
        return List {
            if state.step == "KEYS" {
                if state.partial {
                    DetailNoteRow(text: L10n.scanqrAuthenticatorPartialWarning, severity: .warning)
                }
                section(L10n.otpMigrationPickAccountTitle, matches, state, session)
            } else {
                ShareRowLabel(
                    title: state.title, detail: state.detail == state.title ? "" : state.detail, systemImage: "timer")
                section(L10n.scanqrAuthenticatorSuggestedLogins, matches.filter(\.suggested), state, session)
                section(L10n.otpMigrationTargetNew, matches.filter(\.create), state, session)
                section(L10n.autofillOtherLogins, matches.filter { !$0.create && !$0.suggested }, state, session)
            }
            if matches.isEmpty { ContentUnavailableView.search(text: term) }
        }
        .listSearchable(text: $query, prompt: Text(L10n.vaultMainSearchPlaceholder))
    }

    @ViewBuilder
    private func section(
        _ title: String, _ rows: [VaultAuthenticatorRow],
        _ state: VaultAuthenticatorSnapshot, _ session: VaultAuthenticatorSession
    ) -> some View {
        if !rows.isEmpty {
            Section(title) {
                ForEach(rows, id: \.index) { row in
                    Button {
                        session.submit(revision: state.revision, index: row.index, password: "")
                    } label: {
                        ShareRowLabel(
                            title: row.title, detail: row.detail, systemImage: row.create ? "plus" : "key")
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }
}
#endif
