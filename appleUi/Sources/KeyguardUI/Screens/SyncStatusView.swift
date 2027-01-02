import SwiftUI
import KeyguardShared

#if os(macOS)
private let compactControlSize: ControlSize = .small
#else
private let compactControlSize: ControlSize = .regular
#endif

/// The sync status popup: the state of the vault, the problems with their fixes,
/// a newer release of the app, and the state of each account. A popover on macOS,
/// a sheet on iPhone.
struct SyncStatusView: View {
    let status: SyncStatusSnapshot
    let update: AppUpdateSnapshot?
    let onSyncAll: () -> Void
    let onSyncAccount: (String) -> Void
    let onOpenAccount: (String) -> Void
    let onOpenFailedSends: (String) -> Void

    var body: some View {
        List {
            Section {
                SyncStatusHeader(status: status, onSyncAll: onSyncAll)
            }
            if !status.issues.isEmpty || update != nil {
                Section(L10n.syncstatusNeedsAttention) {
                    ForEach(status.issues, id: \.key) { issue in
                        SyncStatusIssueRow(
                            issue: issue,
                            onSyncAccount: onSyncAccount,
                            onOpenAccount: onOpenAccount,
                            onOpenFailedSends: onOpenFailedSends
                        )
                    }
                    // A suggestion, so it comes after the problems.
                    if let update {
                        SyncStatusUpdateRow(update: update)
                    }
                }
            }
            if !status.accounts.isEmpty {
                Section(L10n.accounts) {
                    ForEach(status.accounts, id: \.id) { account in
                        Button {
                            onOpenAccount(account.id)
                        } label: {
                            SyncStatusAccountRow(account: account)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }
        #if os(macOS)
        .listStyle(.inset)
        .scrollContentBackground(.hidden)
        #else
        .listStyle(.insetGrouped)
        #endif
        .animation(.snappy, value: animationKey)
    }

    /// Changes whenever a row comes, goes or changes its state, so the list animates it.
    private var animationKey: String {
        let issues = status.issues.map(\.key).joined(separator: ",")
        let accounts = status.accounts.map { "\($0.id)=\($0.status)" }.joined(separator: ",")
        let update = update?.version ?? ""
        return "\(status.syncing)|\(status.failed)|\(issues)|\(update)|\(accounts)"
    }
}

private struct SyncStatusHeader: View {
    let status: SyncStatusSnapshot
    let onSyncAll: () -> Void

    var body: some View {
        HStack(spacing: 12) {
            SyncStatusSymbol(status: status)
                .font(.system(size: 30))
                .frame(width: 36, height: 36)
            VStack(alignment: .leading, spacing: 2) {
                Text(SyncStatusText.title(status))
                    .font(.headline)
                    .contentTransition(.opacity)
                Text(SyncStatusText.subtitle(status))
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .contentTransition(.numericText())
                // Only the upload has a known size; a download shows the spinner alone.
                if status.syncing && status.pendingTotal > 0 {
                    let total = Int(status.pendingTotal)
                    let uploaded = max(0, total - Int(status.pendingCount))
                    ProgressView(value: Double(uploaded), total: Double(total)) {
                        EmptyView()
                    } currentValueLabel: {
                        Text(L10n.syncstatusUploadProgress(uploaded, total))
                            .contentTransition(.numericText())
                    }
                    .padding(.top, 4)
                    .animation(.smooth, value: uploaded)
                }
            }
            Spacer(minLength: 8)
            // The sync runs on its own; this is only a shortcut.
            if status.canSyncAll {
                Button(status.failed ? L10n.retry : L10n.syncstatusSyncNow, action: onSyncAll)
                    .buttonStyle(.bordered)
                    .controlSize(compactControlSize)
            }
        }
        .padding(.vertical, 4)
        .sensoryFeedback(.success, trigger: status.syncing) { old, new in old && !new && status.upToDate }
        .sensoryFeedback(.error, trigger: status.failed) { _, new in new }
    }
}

/// The sync state, including a neutral clock while changes are pending or unknown.
struct SyncStatusSymbol: View {
    let status: SyncStatusSnapshot

    var body: some View {
        if status.loaded && status.syncing {
            ProgressView()
                .controlSize(compactControlSize)
        } else if status.failed {
            Image(systemName: "exclamationmark.circle.fill")
                .foregroundStyle(.red)
                .symbolEffect(.bounce, value: status.failed)
        } else if !status.upToDate {
            let attention =
                status.loaded && status.affectedDeviceCount > 0
                && status.waitingAccountCount == 0 && !status.checkingChanges && !status.changesUnavailable
            Image(systemName: attention ? "exclamationmark.circle" : "clock")
                .foregroundStyle(.secondary)
                .accessibilityHidden(true)
        } else {
            Image(systemName: "checkmark.circle.fill")
                .foregroundStyle(.green)
                .symbolEffect(.bounce, value: status.syncing)
        }
    }
}

private struct SyncStatusIssueRow: View {
    let issue: SyncStatusIssueSnapshot
    let onSyncAccount: (String) -> Void
    let onOpenAccount: (String) -> Void
    let onOpenFailedSends: (String) -> Void

    var body: some View {
        SyncStatusRowLayout(symbol: symbol, tint: .red, title: title, text: text) {
            if issue.action != nil {
                Button(actionTitle, action: action)
            }
        }
    }

    private var symbol: String {
        switch issue.kind {
        case SyncStatusIssueSnapshot.companion.KIND_SIGN_IN: return "person.badge.key"
        case SyncStatusIssueSnapshot.companion.KIND_FAILED_ITEMS: return "key"
        case SyncStatusIssueSnapshot.companion.KIND_FAILED_SENDS: return "paperplane"
        case SyncStatusIssueSnapshot.companion.KIND_FAILED_FOLDERS: return "folder"
        default: return "exclamationmark.triangle"
        }
    }

    private var title: String {
        switch issue.kind {
        case SyncStatusIssueSnapshot.companion.KIND_SIGN_IN:
            return L10n.syncstatusIssueSignInTitle(issue.accountTitle)
        case SyncStatusIssueSnapshot.companion.KIND_FAILED_ITEMS:
            return L10n.syncstatusIssueFailedItemsPlural(Int(issue.count))
        case SyncStatusIssueSnapshot.companion.KIND_FAILED_SENDS:
            return L10n.syncstatusIssueFailedSendsPlural(Int(issue.count))
        case SyncStatusIssueSnapshot.companion.KIND_FAILED_FOLDERS:
            return L10n.syncstatusIssueFailedFoldersPlural(Int(issue.count))
        default:
            return L10n.syncstatusIssueSyncFailedTitle(issue.accountTitle)
        }
    }

    private var text: String {
        switch issue.kind {
        case SyncStatusIssueSnapshot.companion.KIND_SIGN_IN:
            return L10n.syncstatusIssueSignInRequiredText
        case SyncStatusIssueSnapshot.companion.KIND_SYNC_FAILED:
            return issue.reason ?? L10n.syncstatusIssueRetryText
        default:
            return issue.accountTitle
        }
    }

    private var actionTitle: String {
        switch issue.kind {
        case SyncStatusIssueSnapshot.companion.KIND_SIGN_IN:
            // Opens a form that asks for more input first.
            #if os(macOS)
            return L10n.accountActionSignInTitle + "…"
            #else
            return L10n.accountActionSignInTitle
            #endif
        case SyncStatusIssueSnapshot.companion.KIND_SYNC_FAILED:
            if issue.action == SyncStatusIssueSnapshot.companion.ACTION_SYNC { return L10n.retry }
            return L10n.syncstatusActionReview
        default:
            return L10n.syncstatusActionReview
        }
    }

    private func action() {
        switch issue.action {
        case SyncStatusIssueSnapshot.companion.ACTION_SYNC:
            onSyncAccount(issue.accountId)
        case SyncStatusIssueSnapshot.companion.ACTION_ACCOUNT:
            onOpenAccount(issue.accountId)
        case SyncStatusIssueSnapshot.companion.ACTION_SENDS:
            onOpenFailedSends(issue.accountId)
        default:
            break
        }
    }
}

/// A newer release of the app. The button opens the release page or the store
/// listing; without a link to open, the row has no button.
private struct SyncStatusUpdateRow: View {
    let update: AppUpdateSnapshot

    var body: some View {
        SyncStatusRowLayout(
            symbol: "arrow.down.circle",
            tint: .secondary,
            title: L10n.updateAvailableTitle,
            text: L10n.updateAvailableVersionText(update.version)
        ) {
            if let url = update.link {
                Link(L10n.syncstatusActionUpdate, destination: url)
            }
        }
    }
}

/// An entry of "Needs attention": a symbol, a title over a text, and its action.
private struct SyncStatusRowLayout<Action: View>: View {
    let symbol: String
    let tint: Color
    let title: String
    let text: String
    @ViewBuilder let action: () -> Action

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 12) {
            Image(systemName: symbol)
                .foregroundStyle(tint)
                .frame(width: 22)
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                Text(text)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
            }
            Spacer(minLength: 8)
            action()
                .buttonStyle(.borderless)
                .controlSize(compactControlSize)
        }
    }
}

private struct SyncStatusAccountRow: View {
    let account: SyncStatusAccountSnapshot

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: account.local ? "doc" : "cloud")
                .foregroundStyle(.secondary)
                .frame(width: 22)
            VStack(alignment: .leading, spacing: 2) {
                Text(account.title)
                    .lineLimit(1)
                Text(SyncStatusText.subtitle(account))
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            Spacer(minLength: 8)
            trailing
                .font(.subheadline)
        }
        .contentShape(Rectangle())
    }

    @ViewBuilder
    private var trailing: some View {
        switch account.status {
        case SyncStatusAccountSnapshot.companion.STATUS_DEVICE_ATTENTION:
            Image(systemName: "exclamationmark.circle")
                .foregroundStyle(.secondary)
                .accessibilityHidden(true)
        case SyncStatusAccountSnapshot.companion.STATUS_SYNCING:
            ProgressView()
                .controlSize(.small)
        case SyncStatusAccountSnapshot.companion.STATUS_SIGNED_OUT:
            Text(L10n.syncstatusStatusSignedOut)
                .foregroundStyle(.red)
        case SyncStatusAccountSnapshot.companion.STATUS_FAILED:
            Text(L10n.syncstatusStatusFailed)
                .foregroundStyle(.red)
        default:
            if let date = SyncStatusText.date(account.lastSyncTimestampMs) {
                Text(date, style: .relative)
                    .foregroundStyle(.secondary)
            }
        }
    }
}

enum SyncStatusText {
    static func date(_ ms: KotlinLong?) -> Date? {
        guard let ms = ms?.int64Value else { return nil }
        return Date(timeIntervalSince1970: Double(ms) / 1000.0)
    }

    static func title(_ status: SyncStatusSnapshot) -> String {
        if status.syncing { return L10n.syncstatusStatusSyncing }
        if status.failed { return L10n.syncstatusStatusFailed }
        if status.waitingAccountCount > 0 { return L10n.nativeWaitingHeadline }
        if status.changesUnavailable { return L10n.nativeWaitingFailed }
        if !status.loaded || status.checkingChanges { return L10n.nativeWaitingChecking }
        if status.affectedDeviceCount > 0 { return L10n.syncstatusNeedsAttention }
        return L10n.syncstatusStatusUpToDate
    }

    static func subtitle(_ account: SyncStatusAccountSnapshot) -> String {
        switch account.status {
        case SyncStatusAccountSnapshot.companion.STATUS_DEVICE_ATTENTION:
            return L10n.nativeSyncDevicesAttentionPlural(Int(account.affectedDeviceCount))
        case SyncStatusAccountSnapshot.companion.STATUS_WAITING:
            return account.waitingItemCount > 0
                ? L10n.nativeWaitingCountPlural(Int(account.waitingItemCount)) : L10n.nativeWaitingOther
        case SyncStatusAccountSnapshot.companion.STATUS_CHECKING: return L10n.nativeWaitingChecking
        case SyncStatusAccountSnapshot.companion.STATUS_UNAVAILABLE: return L10n.nativeWaitingFailed
        default: return account.host
        }
    }

    static func subtitle(_ status: SyncStatusSnapshot) -> String {
        if status.syncing {
            if status.syncingAccountCount > 0 {
                return L10n.syncstatusSyncingAccountsPlural(Int(status.syncingAccountCount))
            }
            return L10n.syncstatusPendingChangesPlural(Int(status.pendingCount))
        }
        if status.failed {
            return L10n.syncstatusProblemsPlural(Int(status.errorCount))
        }
        if status.waitingAccountCount > 0 {
            return L10n.nativeWaitingAccountsPlural(Int(status.waitingAccountCount))
        }
        if status.changesUnavailable { return L10n.nativeWaitingFailedText }
        if !status.loaded || status.checkingChanges { return "" }
        if status.affectedDeviceCount > 0 {
            return L10n.nativeDevicesCountPlural(Int(status.affectedDeviceCount))
        }
        if let date = date(status.lastSyncTimestampMs) {
            let relative = date.formatted(.relative(presentation: .named))
            return L10n.syncstatusLastSynced(relative)
        }
        return L10n.syncstatusNeverSynced
    }
}
