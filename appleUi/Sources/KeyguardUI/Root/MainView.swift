import SwiftUI
import KeyguardShared

public struct MainView: View {
    public init() {}

    @Environment(AccountsModel.self) private var accountsModel
    @Environment(AppPreferencesModel.self) private var preferencesModel

    public var body: some View {
        UnlockedNavigation { sections, selection, currentSection in
            NavigationSplitView {
                List(
                    selection: Binding<String?>(
                        get: { selection.wrappedValue },
                        set: { selection.wrappedValue = UnlockedNavigationSelection.section(for: $0, in: sections).key }
                    )
                ) {
                    ForEach(sections) { section in
                        navigationLabel(section)
                            .accessibilityLabel(section.title)
                            .help(section.title)
                            .tag(section.key)
                    }
                }
                .navigationTitle("Keyguard")
                // Sync status pinned below the section list; an inset (rather than
                // a trailing List row) keeps the rows from scrolling under it.
                .safeAreaInset(edge: .bottom, spacing: 0) {
                    SyncStatusFooterButton()
                }
            } detail: {
                navSectionDetail(currentSection)
            }
            #if os(macOS)
            // Keep the window's customizable toolbar alive across both section
            // changes and pushes. A destination must not replace the NSToolbar
            // while AppKit is still laying out the outgoing screen's items.
            .toolbar(id: KeyguardToolbar.sharedId) {
                // EmptyView's toolbar conformance requires macOS 27. A nil item
                // keeps the persistent toolbar empty on earlier systems too.
                Optional<ToolbarItem<String, EmptyView>>.none
            }
            #endif
        }
    }

    @ViewBuilder
    private func navigationLabel(_ section: NavSection) -> some View {
        if preferencesModel.appPreferences.navLabel {
            Label(section.title, systemImage: section.systemImage)
                .labelStyle(.titleAndIcon)
        } else {
            Label(section.title, systemImage: section.systemImage)
                .labelStyle(.iconOnly)
        }
    }
}

/// The sync status at the bottom of the sidebar. Opens the sync status as a
/// popover on macOS and as a sheet on iPhone. Also tells about a newer release.
struct SyncStatusFooterButton: View {
    @Environment(AccountsModel.self) private var accountsModel
    @Environment(AppInformationModel.self) private var appInformationModel
    @Environment(NavigationModel.self) private var navigationModel

    @State private var presented = false

    /// The sheet grows out of the button on iPhone.
    @Namespace private var zoomNamespace
    private static let zoomId = "syncStatus"

    var body: some View {
        Button {
            presented = true
        } label: {
            SyncStatusFooter(
                status: accountsModel.syncStatus,
                update: appInformationModel.appUpdate
            )
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(L10n.syncstatusHeaderTitle)
        .onAppear { appInformationModel.startAppUpdateObservation() }
        .onDisappear { appInformationModel.stopAppUpdateObservation() }
        .syncStatusZoomSource(id: Self.zoomId, in: zoomNamespace)
        #if os(macOS)
        .popover(isPresented: $presented, arrowEdge: .trailing) {
            content
            .frame(width: 360)
            .frame(minHeight: 200, idealHeight: 420, maxHeight: 560)
        }
        #else
        .sheet(isPresented: $presented) {
            NavigationStack {
                content
                .navigationTitle(L10n.syncstatusHeaderTitle)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button(L10n.close) { presented = false }
                    }
                }
            }
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
            .syncStatusZoomDestination(id: Self.zoomId, in: zoomNamespace)
        }
        #endif
    }

    private var content: some View {
        SyncStatusView(
            status: accountsModel.syncStatus,
            update: appInformationModel.appUpdate,
            onSyncAll: {
                let status = accountsModel.syncStatus
                guard status.canSyncAll else { return }
                if status.manualSyncAccountIds.count == status.accounts.count {
                    accountsModel.syncVault()
                } else {
                    for id in status.manualSyncAccountIds {
                        accountsModel.syncAccount(id: id)
                    }
                }
            },
            onSyncAccount: { accountsModel.syncAccount(id: $0) },
            onOpenAccount: { accountId in
                presented = false
                navigationModel.pushAccountDetail(accountId: accountId)
            },
            onOpenFailedSends: { accountId in
                presented = false
                navigationModel.pushFailedSends(accountId: accountId)
            }
        )
    }
}

struct SyncStatusFooter: View {
    let status: SyncStatusSnapshot
    /// A newer release; shown while nothing else needs the user.
    var update: AppUpdateSnapshot?

    var body: some View {
        if status.loaded {
            HStack(spacing: 8) {
                SyncStatusSymbol(status: status)
                    .frame(width: 16, height: 16)
                VStack(alignment: .leading, spacing: 1) {
                    Text(SyncStatusText.title(status))
                    if status.failed {
                        Text(L10n.syncstatusProblemsPlural(Int(status.errorCount)))
                            .font(.caption2)
                            .foregroundStyle(.tertiary)
                    } else if !status.syncing, status.waitingAccountCount > 0 || status.affectedDeviceCount > 0 {
                        Text(SyncStatusText.subtitle(status))
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                    } else if status.upToDate, update != nil {
                        Text(L10n.updateAvailableTitle)
                            .font(.caption2)
                            .foregroundStyle(.tint)
                    } else if status.upToDate, let date = SyncStatusText.date(status.lastSyncTimestampMs) {
                        Text(date, style: .relative)
                            .font(.caption2)
                            .foregroundStyle(.tertiary)
                    }
                }
                Spacer(minLength: 0)
            }
            .font(.caption)
            .foregroundStyle(.secondary)
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
        }
    }
}

extension View {
    /// The view a sheet zooms out of. Only iOS 26 sheets keep their detents
    /// while they zoom, so earlier systems and macOS leave the view as it is.
    @ViewBuilder
    fileprivate func syncStatusZoomSource(id: String, in namespace: Namespace.ID) -> some View {
        #if os(iOS)
        if #available(iOS 26, *) {
            matchedTransitionSource(id: id, in: namespace)
        } else {
            self
        }
        #else
        self
        #endif
    }

    @ViewBuilder
    fileprivate func syncStatusZoomDestination(id: String, in namespace: Namespace.ID) -> some View {
        #if os(iOS)
        if #available(iOS 26, *) {
            navigationTransition(.zoom(sourceID: id, in: namespace))
        } else {
            self
        }
        #else
        self
        #endif
    }
}
