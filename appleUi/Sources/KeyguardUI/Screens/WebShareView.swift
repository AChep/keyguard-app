#if os(iOS)
import SwiftUI
import KeyguardShared

extension L10n {
    static var isolatedWebShareAddress: String { "\u{2066}\(webShareAddress)\u{2069}" }
}

private extension WebShareSummary {
    var countsText: String {
        L10n.webShareSelectionSummary(
            L10n.webShareFieldsCountPlural(Int(fields)), L10n.webShareAttachmentsCountPlural(Int(files)))
    }

    var limitsText: String {
        L10n.webShareLimitsNote(
            L10n.webShareFieldsCountPlural(Int(maxFields)), L10n.webShareAttachmentsCountPlural(Int(maxFiles)),
            sizeLimit)
    }
}

struct WebShareView: View {
    let itemId: String?
    var initial: VaultQrResult? = nil
    @Environment(SessionFactory.self) private var sessions
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @State private var session: WebShareSession?
    @State private var snapshot: WebShareSnapshot?
    @State private var scanning = false
    @State private var leaving = false
    @State private var clock = WebShareClock()

    var body: some View {
        NavigationStack {
            Group {
                if let session, let state = snapshot {
                    content(state, session)
                } else {
                    LoadingIndicator()
                }
            }
            .navigationTitle(L10n.webShareTitle)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if let state = snapshot, state.canGoBack {
                    ToolbarItem(placement: .topBarLeading) {
                        Button {
                            session?.back(revision: state.revision)
                        } label: {
                            Label(L10n.additemKeyGeneratorBackTitle, systemImage: "chevron.backward")
                        }
                    }
                }
                if let state = snapshot, !state.finished && state.stage != "CONFIRM" {
                    ToolbarItem(placement: .topBarTrailing) {
                        Button(L10n.cancel, role: .cancel) {
                            if state.connected {
                                leaving = true
                            } else {
                                session?.cancel()
                            }
                        }
                    }
                }
            }
            .alert(L10n.webShareEndTitle, isPresented: $leaving) {
                Button(L10n.webShareEndButton, role: .destructive) { session?.cancel() }
                Button(L10n.cancel, role: .cancel) {}
            } message: {
                Text(L10n.webShareEndText)
            }
            .sheet(isPresented: $scanning) {
                QRScannerView { value in
                    if let snapshot, snapshot.stage == "SCAN" {
                        session?.submit(revision: snapshot.revision, value: value, selection: [])
                    }
                }
            }
        }
        .localElevatedAccessHost(.vaultShare, isEnabled: snapshot?.finished != true)
        .interactiveDismissDisabled(snapshot?.finished == false)
        .onAppear {
            guard session == nil else { return }
            let owner = sessions.makeWebShareSession(itemId: itemId)
            session = owner
            _ = owner.observe(
                onChange: {
                    if $0.finished { leaving = false }
                    snapshot = $0
                },
                onSeconds: { clock.seconds = $0.intValue },
                onClose: { dismiss() }
            )
        }
        .onChange(of: phase) { _, next in
            if snapshot?.stage != "SCAN" && next.endsVaultShare(verifying: snapshot?.stage == "UNLOCK") {
                session?.cancel()
            }
        }
        .onDisappear {
            session?.cancel()
            session?.close()
            session = nil
            snapshot = nil
        }
    }

    @ViewBuilder
    private func content(_ state: WebShareSnapshot, _ session: WebShareSession) -> some View {
        switch state.stage {
        case "SCAN":
            WebShareIntro(item: state.account == nil ? nil : state, scanned: initial != nil) {
                if let initial {
                    if let code = initial.take() {
                        session.submit(revision: state.revision, value: code, selection: [])
                    }
                } else {
                    scanning = true
                }
            }
        case "CODE", "CONFIRM":
            ShareVerification(
                title: state.stage == "CODE"
                    ? L10n.webShareCodeTitle(L10n.isolatedWebShareAddress)
                    : L10n.webShareConfirmTitle(L10n.isolatedWebShareAddress),
                digits: state.title,
                confirm: state.stage == "CONFIRM"
                    ? { session.submit(revision: state.revision, value: "", selection: []) } : nil,
                cancel: { session.cancel() })
        case "PICK", "UNLOCK", "SELECT", "REVIEW":
            WebShareWizard(state: state, session: session, clock: clock)
        case "PREPARING", "SENDING":
            WebTransferProgress(progress: state.stage == "SENDING" ? Int(state.progress) : nil)
                .keepScreenAwake(requiresPreference: false)
        case "RECEIVED":
            BrowserShareResult(title: L10n.webShareReceivedTitle, outcome: .received, receipt: state.receipt)
        case "CANCELED":
            BrowserShareResult(title: L10n.webShareCanceledTitle)
        case "FAILED":
            BrowserShareResult(title: L10n.webShareFailedTitle, detail: L10n.webShareFailedText, outcome: .failed)
        case "UNCERTAIN":
            BrowserShareResult(
                title: L10n.webShareUncertainTitle, detail: L10n.webShareUncertainText, outcome: .uncertain)
        default:
            LoadingIndicator().accessibilityLabel(L10n.loading)
        }
    }
}

@MainActor
@Observable
private final class WebShareClock {
    var seconds = 0
}

private struct WebShareWizard: View {
    let state: WebShareSnapshot
    let session: WebShareSession
    let clock: WebShareClock
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var search = WebPickerSearch()
    @State private var previousStep: Int32?
    @Environment(\.compactShareLayout) private var compact

    var body: some View {
        VStack(spacing: 0) {
            if !compact || state.stage == "PICK" {
                WebStepProgress(state: state, clock: clock)
                    .padding(.horizontal, 20)
                    .padding(.vertical, 8)
            }
            Group {
                if state.stage == "PICK" {
                    WebItemPicker(rows: state.rows, search: search) { row, position in
                        search = position
                        session.submit(revision: state.revision, value: "", selection: [row])
                    }
                } else {
                    WebContents(state: state, session: session, compactClock: compact ? clock : nil)
                }
            }
            .id(state.revision)
            .transition(
                reduceMotion ? .opacity : .push(from: state.step < (previousStep ?? state.step) ? .leading : .trailing))
        }
        .animation(reduceMotion ? nil : .default, value: state.step)
        .onChange(of: state.step, initial: true) { _, step in previousStep = step }
    }
}

private struct WebStepProgress: View {
    let state: WebShareSnapshot
    let clock: WebShareClock

    var body: some View {
        WizardProgress(step: Int(state.step), stepCount: Int(state.steps)) {
            if state.connected { ShareCountdown(seconds: clock.seconds) }
        }
    }
}

private struct WebPickerSearch {
    var query = ""
    var anchor: String?
}

private struct WebItemPicker: View {
    let rows: [WebShareRow]
    let choose: (String, WebPickerSearch) -> Void
    private let anchor: String?
    @State private var query: String
    @State private var visible = Set<String>()
    @State private var headerVisible = true

    init(rows: [WebShareRow], search: WebPickerSearch, choose: @escaping (String, WebPickerSearch) -> Void) {
        self.rows = rows
        self.choose = choose
        anchor = search.anchor
        _query = State(initialValue: search.query)
    }

    private var matches: [WebShareRow] {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        return term.isEmpty
            ? rows
            : rows.filter {
                $0.label.localizedCaseInsensitiveContains(term) || $0.detail.localizedCaseInsensitiveContains(term)
            }
    }

    var body: some View {
        let items = matches
        ScrollViewReader { reader in
            List {
                WizardStepTitle(
                    title: L10n.cipherFieldPickerItemsTitle,
                    subtitle: L10n.webSharePickText,
                    systemImage: "list.bullet.rectangle"
                )
                .listRowBackground(Color.clear)
                .onScrollVisibilityChange { headerVisible = $0 }
                if items.isEmpty {
                    ContentUnavailableView.search(text: query)
                        .listRowBackground(Color.clear)
                } else {
                    Section {
                        ForEach(items, id: \.index) { row in
                            Button {
                                let top = headerVisible ? nil : items.first { visible.contains($0.index) }?.index
                                choose(row.index, WebPickerSearch(query: query, anchor: top))
                            } label: {
                                HStack {
                                    WebItemAvatar(icon: row.icon, type: row.typeIcon, size: 30)
                                    ShareRowLabel(title: row.label, detail: row.detail)
                                    if row.icon?.reprompt == true {
                                        Image(systemName: "lock.fill")
                                            .font(.caption)
                                            .foregroundStyle(.secondary)
                                            .accessibilityLabel(L10n.filterAuthRepromptItems)
                                    }
                                    Image(systemName: "chevron.forward").font(.footnote).foregroundStyle(.tertiary)
                                        .accessibilityHidden(true)
                                }
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .onScrollVisibilityChange { shown in
                                if shown { visible.insert(row.index) } else { visible.remove(row.index) }
                            }
                        }
                    }
                }
            }
            .onAppear {
                if let anchor { reader.scrollTo(anchor, anchor: .top) }
            }
            .listSearchable(text: $query, prompt: Text(L10n.webShareSearchPlaceholder))
        }
    }
}

private struct WebContents: View {
    let state: WebShareSnapshot
    let session: WebShareSession
    @State private var selection: Set<String>

    let compactClock: WebShareClock?

    init(state: WebShareSnapshot, session: WebShareSession, compactClock: WebShareClock?) {
        self.state = state
        self.session = session
        self.compactClock = compactClock
        _selection = State(initialValue: Set(state.selected))
    }

    private var compactFooter: Bool { compactClock != nil }
    private var selecting: Bool { state.stage == "SELECT" }
    private var unlocking: Bool { state.stage == "UNLOCK" }

    var body: some View {
        let rows = state.rows
        let summary = state.summary(indices: selecting ? Array(selection) : rows.map(\.index))
        List {
            if let compactClock {
                WebStepProgress(state: state, clock: compactClock)
                    .listRowBackground(Color.clear)
            }
            WizardStepTitle(
                title: unlocking
                    ? L10n.unlockButtonUnlock : selecting ? L10n.webShareSelectTitle : L10n.webShareReviewTitle,
                subtitle: unlocking ? L10n.webShareUnlockText : "",
                systemImage: unlocking ? "lock" : selecting ? "checklist" : "paperplane"
            )
            .listRowBackground(Color.clear)
            Section {
                WebItemIdentity(state: state)
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
            }
            parts(L10n.autofillKeyboardFields, rows.filter { $0.sizeLabel == nil })
            parts(L10n.attachments, rows.filter { $0.sizeLabel != nil })
            if selecting && compactFooter {
                counts(summary).listRowBackground(Color.clear)
            }
            if selecting && !summary.tooMany {
                ShareInfoNote(title: L10n.webShareLimitsTitle, text: summary.limitsText)
                    .listRowBackground(Color.clear)
            } else if !selecting && !unlocking {
                VStack(spacing: 12) {
                    counts(summary)
                    if compactFooter { Text(L10n.webShareCopyNote).font(.footnote).foregroundStyle(.secondary) }
                }
                .listRowBackground(Color.clear)
            }
        }
        .shareFooter {
            if !unlocking {
                VStack(spacing: 8) {
                    if selecting {
                        if !compactFooter { counts(summary) }
                        ShareButton(title: state.connected ? L10n.webShareReviewTitle : L10n.webShareConnectButton) {
                            session.submit(revision: state.revision, value: "", selection: Array(selection))
                        }
                        .disabled(!summary.canReview)
                    } else {
                        WebReviewWarning(compact: compactFooter)
                        ShareButton(title: L10n.webShareSendButton) {
                            session.submit(revision: state.revision, value: "", selection: [])
                        }
                    }
                }
            }
        }
    }

    @ViewBuilder
    private func parts(_ title: String, _ rows: [WebShareRow]) -> some View {
        if !rows.isEmpty {
            Section(title) {
                ForEach(rows, id: \.index) { row in
                    let detail = row.sizeLabel ?? row.detail
                    let symbol: String? = row.sizeLabel == nil ? nil : "paperclip"
                    if selecting {
                        let checked = selection.contains(row.index)
                        Button {
                            if checked { selection.remove(row.index) } else { selection.insert(row.index) }
                        } label: {
                            ShareRowLabel(title: row.label, detail: detail, systemImage: symbol, selected: checked)
                        }
                        .buttonStyle(.plain)
                        .accessibilityAddTraits(checked ? .isSelected : [])
                    } else {
                        ShareRowLabel(title: row.label, detail: detail, systemImage: symbol)
                    }
                }
            }
        }
    }

    private func counts(_ summary: WebShareSummary) -> some View {
        VStack(spacing: 4) {
            if summary.tooMany {
                ShareWarning(text: summary.limitsText)
            } else if summary.canReview {
                Text(summary.countsText)
                if summary.files > 0 { Text(L10n.webShareSizeEstimate(summary.size)) }
                if summary.overEstimate { ShareWarning(text: L10n.webShareSizeWarning(summary.sizeLimit)) }
            } else {
                Text(L10n.webShareEmptyNote)
            }
        }
        .font(.footnote)
        .foregroundStyle(.secondary)
        .frame(maxWidth: .infinity)
    }
}

private struct WebTransferProgress: View {
    let progress: Int?

    var body: some View {
        if let progress {
            // As the pairing shows its transfer: the percentage the browser acknowledged,
            // then a wait for its receipt. Only the receipt tells that the item arrived.
            SharePage(centered: true) {
                PairingStageView(phase: .transferring)
                VStack(spacing: 16) {
                    if progress >= 100 {
                        ShareHeading(title: L10n.webShareWaitingForReceipt)
                    } else {
                        let percent = (Double(progress) / 100).formatted(.percent)
                        Text(L10n.webShareSendingTitle(percent))
                            .font(.title2.bold().monospacedDigit())
                            .accessibilityAddTraits(.isHeader)
                    }
                    ProgressView(value: Double(min(progress, 100)), total: 100)
                    Text(L10n.webShareKeepOpenNote)
                        .font(.callout)
                        .foregroundStyle(.secondary)
                }
            }
        } else {
            ShareStatus(systemImage: nil, title: L10n.webSharePreparingTitle, detail: L10n.webShareKeepOpenNote)
        }
    }
}

#Preview("Awaiting receipt") {
    WebTransferProgress(progress: 100)
}
#endif
