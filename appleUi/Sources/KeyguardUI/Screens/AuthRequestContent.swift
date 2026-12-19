import SwiftUI
import KeyguardShared

/// The body of both access request screens: the pending requests of an account, or one
/// request to answer. Mirrors the shared `AuthRequestContent`.
struct AuthRequestContent: View {
    let model: AuthRequestModel
    /// Shown when the loaded screen has no rows.
    var emptyText: String? = nil

    @Environment(\.scenePhase) private var scenePhase
    @State private var isVisible = false

    private var snapshot: AuthRequestScreenSnapshot { model.snapshot }

    var body: some View {
        Group {
            if snapshot.loaded {
                form
            } else {
                LoadingIndicator()
            }
        }
        .toolbar { reloadToolbar }
        .onAppear { isVisible = true }
        .onDisappear { isVisible = false }
        // The notifications hub is off while the app is in the background.
        .onChange(of: scenePhase) { previous, phase in
            if isVisible, phase == .active, previous != .active { model.reload() }
        }
    }

    private var form: some View {
        Form {
            ForEach(authRequestSections(snapshot.rows)) { section in
                Section {
                    ForEach(section.rows, id: \.id) { row in
                        AuthRequestRow(row: row, invoke: { model.invokeAction($0) })
                    }
                } footer: {
                    if !section.hints.isEmpty {
                        VStack(alignment: .leading, spacing: 8) {
                            ForEach(section.hints, id: \.id) { hint in
                                Text(hint.text ?? "")
                            }
                        }
                    }
                }
            }
        }
        .formStyle(.grouped)
        .overlay {
            if snapshot.rows.isEmpty, let emptyText {
                ContentUnavailableView {
                    Label(emptyText, systemImage: "lock.iphone")
                }
            }
        }
        #if os(iOS)
        .refreshable { model.reload() }
        #endif
    }

    @ToolbarContentBuilder
    private var reloadToolbar: some ToolbarContent {
        #if os(macOS)
        if snapshot.reloadActionId != nil {
            ToolbarItem(placement: .primaryAction) {
                if snapshot.reloading {
                    ProgressView()
                        .controlSize(.small)
                } else {
                    Button(L10n.sync, systemImage: "arrow.clockwise") { model.reload() }
                        .help(L10n.sync)
                        .keyboardShortcut("r", modifiers: .command)
                }
            }
        }
        #else
        if snapshot.reloading {
            ToolbarItem(placement: .primaryAction) {
                ProgressView()
            }
        }
        #endif
    }
}

// MARK: - Rows

// Kotlin enums bridge to Swift as classes, so dispatch on `kind` with equality.
private struct AuthRequestRow: View {
    let row: AuthRequestRowSnapshot
    let invoke: (String) -> Void

    var body: some View {
        let kind = row.kind
        if kind == .request {
            AuthRequestRequestRow(row: row, invoke: invoke)
        } else if kind == .field {
            AuthRequestFieldRow(row: row)
        } else if kind == .note, let severity = row.severity {
            DetailNoteRow(text: row.text ?? "", severity: severity)
        } else if kind == .actions {
            AuthRequestActionsRow(row: row, invoke: invoke)
        } else if kind == .vaultItem, let item = row.vaultItem {
            if item.kind == .value || item.kind == .totp {
                DetailRow(item: item, invoke: invoke)
                    .compactControlRowInsets(4)
            } else {
                DetailRow(item: item, invoke: invoke)
            }
        }
    }
}

/// A pending request: the device, the fingerprint phrase to compare, and where and when it came from.
private struct AuthRequestRequestRow: View {
    let row: AuthRequestRowSnapshot
    let invoke: (String) -> Void

    private var creationDate: Date {
        Date(timeIntervalSince1970: TimeInterval(row.creationDateMs) / 1000)
    }

    var body: some View {
        Button {
            if let id = row.clickActionId { invoke(id) }
        } label: {
            HStack(spacing: 12) {
                Image(systemName: authRequestDeviceSymbol(row.deviceKind))
                    .font(.title3)
                    .foregroundStyle(.tint)
                    .frame(width: 28)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(row.title ?? "")
                    PasswordText(row.fingerprint ?? "")
                        .font(.subheadline.monospaced())
                        .foregroundStyle(.secondary)
                    // Ticks when the whole minutes since the request change.
                    TimelineView(.periodic(from: creationDate, by: 60)) { context in
                        Text(
                            authRequestSubtitle(
                                ipAddress: row.ipAddress, creationDate: creationDate, now: context.date)
                        )
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                    }
                }
                .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 8)
                Image(systemName: "chevron.forward")
                    .font(.footnote)
                    .foregroundStyle(.tertiary)
                    .accessibilityHidden(true)
            }
            .touchTarget()
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(row.clickActionId == nil)
    }
}

/// The account a request asks for.
private struct AuthRequestFieldRow: View {
    let row: AuthRequestRowSnapshot

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: "person.crop.circle")
                .font(.title3)
                .foregroundStyle(.tint)
                .frame(width: 28)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(row.title ?? "")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                Text(row.text ?? "")
                if let subtitle = row.subtitle, !subtitle.isEmpty {
                    Text(subtitle)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
            }
            .fixedSize(horizontal: false, vertical: true)
            .textSelection(.enabled)
            Spacer(minLength: 0)
        }
        .accessibilityElement(children: .combine)
    }
}

/// Deny, then confirm with the time left to answer. Neither is the default action: confirming
/// must be a deliberate choice.
private struct AuthRequestActionsRow: View {
    let row: AuthRequestRowSnapshot
    let invoke: (String) -> Void

    private var expirationDate: Date {
        Date(timeIntervalSince1970: TimeInterval(row.expirationDateMs) / 1000)
    }

    var body: some View {
        buttons
            .disabled(row.denying || row.confirming)
            #if os(iOS)
        .listRowBackground(Color.clear)
        .listRowInsets(EdgeInsets())
            #endif
    }

    @ViewBuilder
    private var buttons: some View {
        #if os(iOS)
        VStack(spacing: 12) {
            deny
            confirm
        }
        .controlSize(.large)
        #else
        HStack(spacing: 8) {
            Spacer(minLength: 0)
            deny
            confirm
        }
        #endif
    }

    private var deny: some View {
        Button {
            if let id = row.denyActionId { invoke(id) }
        } label: {
            AuthRequestButtonLabel(text: row.denyText ?? "", busy: row.denying)
        }
        .buttonStyle(.bordered)
    }

    private var confirm: some View {
        Button {
            if let id = row.confirmActionId { invoke(id) }
        } label: {
            TimelineView(.periodic(from: .now, by: 1)) { context in
                AuthRequestButtonLabel(
                    text: row.confirmText ?? "",
                    countdown: authRequestCountdownText(until: expirationDate, now: context.date),
                    busy: row.confirming
                )
            }
        }
        .buttonStyle(.borderedProminent)
    }
}

private struct AuthRequestButtonLabel: View {
    let text: String
    var countdown: String? = nil
    /// The answer of this button is being sent.
    let busy: Bool

    var body: some View {
        HStack(spacing: 6) {
            if busy {
                ProgressView()
                    .controlSize(.small)
            }
            Text(text)
            if let countdown {
                Text(verbatim: "(\(countdown))")
                    .monospacedDigit()
                    .foregroundStyle(.secondary)
            }
        }
        .lineLimit(1)
        #if os(iOS)
        .frame(maxWidth: .infinity)
        #endif
    }
}

// MARK: - Presentation

/// One card of an access request screen, with the hints under it.
struct AuthRequestSection: Identifiable {
    let id: String
    let rows: [AuthRequestRowSnapshot]
    let hints: [AuthRequestRowSnapshot]
}

/// Splits the rows into cards at each section break. A hint goes under its card, as a form
/// footer does, and the buttons get a card of their own.
func authRequestSections(_ rows: [AuthRequestRowSnapshot]) -> [AuthRequestSection] {
    var sections: [AuthRequestSection] = []
    var current: [AuthRequestRowSnapshot] = []
    var hints: [AuthRequestRowSnapshot] = []

    func flush() {
        if let first = current.first ?? hints.first {
            sections.append(AuthRequestSection(id: first.id, rows: current, hints: hints))
        }
        current = []
        hints = []
    }

    for row in rows {
        if row.kind == .section {
            flush()
        } else if row.kind == .hint {
            hints.append(row)
        } else {
            // A row after a hint continues in a new card.
            if row.kind == .actions || !hints.isEmpty { flush() }
            current.append(row)
            if row.kind == .actions { flush() }
        }
    }
    flush()
    return sections
}

/// The SF Symbol of the device that sent a request.
func authRequestDeviceSymbol(_ kind: CommonAuthRequestDeviceKind?) -> String {
    if kind == .cli { return "terminal" }
    if kind == .extension { return "puzzlepiece.extension" }
    if kind == .browser { return "globe" }
    if kind == .android { return keyguardPlatformSymbol("android") }
    if kind == .ios { return keyguardPlatformSymbol("ios") }
    if kind == .macos { return keyguardPlatformSymbol("macos") }
    if kind == .windows { return keyguardPlatformSymbol("windows") }
    if kind == .linux { return keyguardPlatformSymbol("linux") }
    return keyguardPlatformSymbol("")
}

/// Where and when a request came from, such as "203.0.113.5 · 5m ago", in the words of the
/// shared screens.
func authRequestSubtitle(ipAddress: String?, creationDate: Date, now: Date) -> String {
    let time = relativeTimeShort(since: creationDate, now: now)
    return [ipAddress, time]
        .compactMap { $0 }
        .filter { !$0.isEmpty }
        .joined(separator: " · ")
}

/// The time since [date] in whole units, as the shared `rememberLocalizedRelativeTime` counts
/// it: "now" under a minute.
private func relativeTimeShort(since date: Date, now: Date) -> String {
    let minutes = Int(max(0, now.timeIntervalSince(date)) / 60)
    let hours = minutes / 60
    let days = hours / 24
    if days >= 7 { return L10n.relativeTimeWeekShort(String(days / 7)) }
    if days > 0 { return L10n.relativeTimeDayShort(String(days)) }
    if hours > 0 { return L10n.relativeTimeHourShort(String(hours)) }
    if minutes > 0 { return L10n.relativeTimeMinuteShort(String(minutes)) }
    return L10n.relativeTimeJustNowShort
}

/// The time left to answer a request, as the shared screens count it down: seconds under a
/// minute, otherwise minutes and seconds.
func authRequestCountdownText(until expiration: Date, now: Date) -> String {
    let seconds = max(0, Int(expiration.timeIntervalSince(now).rounded(.down)))
    let minutes = seconds / 60
    return minutes == 0 ? String(seconds) : String(format: "%d:%02d", minutes, seconds % 60)
}
