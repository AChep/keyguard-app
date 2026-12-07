import SwiftUI
import KeyguardShared

struct NavStackContainer<Content: View>: View {
    @Environment(SessionFactory.self) private var sessions
    @Environment(AccountsModel.self) private var accountsModel
    @Environment(SshAgentModel.self) private var sshAgentModel
    @Environment(VaultActionsModel.self) private var vaultActionsModel
    @Environment(NavigationModel.self) private var navigationModel
    /// The section/tab scope this container renders ("vault", "watchtower", …). Each
    /// section observes its own stack, so drill-down survives section/tab switches.
    let scope: String
    /// An enclosing scaffold can keep observation alive across detail pushes.
    var observesScope = true
    /// Disable when this stack already occupies a split view's detail column.
    var allowsPanels = true
    var rootList: NavigationListKind? = nil
    var rootVaultList: VaultListSessionModel? = nil
    @ViewBuilder var content: () -> Content

    @State private var listSessions = NavigationListSessions()

    private var usesPanels: Bool { allowsPanels && ListDetailNavigation.usesPanels }

    private var projection: ListDetailNavigation {
        ListDetailNavigation(
            root: rootList,
            entries: entries.map { .init(id: $0.instanceId, isVaultList: $0.kind == .vaultList) })
    }

    private var entries: [ScreenEntrySnapshot] { navigationModel.navStack(scope) }

    private var navPath: Binding<[Int64]> {
        Binding(
            get: { entries.map { $0.instanceId } },
            set: { newPath in
                guard newPath.count < entries.count else { return }
                navigationModel.popToScreen(scope: scope, instanceId: newPath.last)
            }
        )
    }

    var body: some View {
        ZStack {
            platformBody
        }
        .observing(
            enabled: observesScope,
            start: { navigationModel.startNavScopeObservation(scope) },
            stop: { navigationModel.stopNavScopeObservation(scope) }
        )
        .onAppear { updateListSessions() }
        // Gated so only iPad containers observe their stack here.
        .onChange(of: usesPanels ? entries.map(\.instanceId) : []) { _, _ in updateListSessions() }
        .onDisappear { listSessions.stop() }
        .background { selectionWatcher }
    }

    @ViewBuilder
    private var selectionWatcher: some View {
        if usesPanels, projection.kind == .vault, let model = activeVaultList {
            VaultBrowseSelectionWatcher(model: model, context: listContext(for: projection.listEntryId))
                .id(projection.listEntryId)
        }
    }

    private var activeVaultList: VaultListSessionModel? {
        if let id = projection.listEntryId { return listSessions.models[id] }
        return rootVaultList
    }

    @ViewBuilder
    private var platformBody: some View {
        #if os(iOS)
        if usesPanels, projection.kind != nil {
            splitBody
        } else {
            stackBody
        }
        #else
        stackBody
        #endif
    }

    private var stackBody: some View {
        NavigationStack(path: navPath) {
            content()
                .reservesNavigationOverflowBarSpace()
                .navigationDestination(for: Int64.self) { id in
                    screenView(for: id)
                }
        }
    }

    private func updateListSessions() {
        if usesPanels { listSessions.update(entries: entries, scope: scope) }
    }

    private func listContext(for id: Int64?) -> NavigationListContext {
        let start = id.flatMap { id in entries.firstIndex { $0.instanceId == id }.map { $0 + 1 } } ?? 0
        return NavigationListContext(
            scope: scope, listEntryId: id,
            detail: entries.indices.contains(start) ? NavigationListContext.Detail(entries[start]) : nil,
            isActive: projection.listEntryId == id)
    }

    #if os(iOS)
    private var splitBody: some View {
        ListDetailNavigationView(
            projection: projection,
            popTo: { navigationModel.popToScreen(scope: scope, instanceId: $0) },
            clearDetail: { navigationModel.clearListDetail(listContext(for: projection.listEntryId)) },
            sidebar: {
                content()
                    .reservesNavigationOverflowBarSpace()
                    .environment(\.navigationListContext, listContext(for: nil))
            },
            sidebarDestination: { id in
                screenView(for: id).environment(\.navigationListContext, listContext(for: id))
            },
            detailDestination: { id in screenView(for: id) }
        )
    }
    #endif

    /// Renders a pushed navigation-stack entry by its instance id. Each entry reads
    /// its own inline snapshot and routes input by its instance id, so a folder-
    /// filtered list (or a second cipher detail) is fully independent of the root.
    @ViewBuilder
    private func screenView(for id: Int64) -> some View {
        if let entry = entries.first(where: { $0.instanceId == id }) {
            entryView(for: id)
                .remoteSettingsSheets(for: entry)
                .reservesNavigationOverflowBarSpace()
        }
    }

    @ViewBuilder
    private func entryView(for id: Int64) -> some View {
        if let entry = entries.first(where: { $0.instanceId == id }) {
            if entry.kind == ScreenEntryKind.environments {
                EnvironmentsScreen(environmentId: entry.environmentId, create: entry.createEnvironment)
                    .id(entry.instanceId)
            } else if entry.kind == ScreenEntryKind.cipherDetail {
                StackCipherDetailView(navigationModel: navigationModel, entry: entry)
            } else if entry.kind == ScreenEntryKind.vaultList {
                if usesPanels {
                    StackVaultListContent(model: listSessions.models[id])
                        .navigationTitle(entry.title.isEmpty ? L10n.homeVaultLabel : entry.title)
                } else {
                    StackVaultListView(entry: entry)
                }
            } else if entry.kind == ScreenEntryKind.serviceDirectoryList {
                StackServiceDirectoryView(entry: entry)
            } else if entry.kind == ScreenEntryKind.serviceDirectoryDetail {
                ServiceDirectoryDetailView(entry: entry)
            } else if entry.kind == ScreenEntryKind.watchtower {
                WatchtowerView(entry: entry)
            } else if entry.kind == ScreenEntryKind.watchtowerAlerts {
                WatchtowerAlertsView(entry: entry)
            } else if entry.kind == ScreenEntryKind.generatorHistory {
                GeneratorHistoryScreen(makeSession: sessions.makeGeneratorHistorySession)
            } else if entry.kind == ScreenEntryKind.emailRelayList {
                EmailForwardersView(navigationModel: navigationModel, entry: entry)
            } else if entry.kind == ScreenEntryKind.wordlistList {
                WordlistsView(navigationModel: navigationModel, entry: entry)
            } else if entry.kind == ScreenEntryKind.wordlistDetail {
                WordlistDetailView(navigationModel: navigationModel, entry: entry)
            } else if entry.kind == ScreenEntryKind.passwordHistory {
                PasswordHistoryScreen(
                    itemId: entry.passwordHistoryItemId ?? "", makeSession: vaultActionsModel.makePasswordHistorySession
                )
                .id(entry.instanceId)
            } else if entry.kind == ScreenEntryKind.sshAgentHistory {
                SshAgentHistoryScreen(
                    cipherId: entry.sshAgentHistoryCipherId, makeSession: sshAgentModel.makeHistorySession
                )
                .id(entry.instanceId)
                .navigationTitle(L10n.agentHistoryHeaderTitle(L10n.protocolSsh))
            } else if entry.kind == ScreenEntryKind.cliAgentHistory {
                CliAgentHistoryScreen(
                    client: entry.cliAgentHistoryClient, cipherId: entry.cliAgentHistoryCipherId,
                    makeSession: sessions.makeCliAgentHistorySession, clear: sessions.clearCliAgentHistory
                )
                .id(entry.instanceId)
                .navigationTitle(L10n.prefItemAgentHistoryTitle)
            } else if entry.kind == ScreenEntryKind.sendDetail {
                SendDetailScreen(
                    target: ItemDetailTarget(itemId: entry.sendId ?? "", accountId: entry.sendAccountId ?? ""),
                    showsNavigationTitle: true,
                    makeSession: sessions.makeSendDetailSession
                )
                .id(entry.instanceId)
            } else if entry.kind == ScreenEntryKind.sendList {
                SendListScreen(stackedTitle: entry.title) {
                    sessions.makeEntrySendListSession(instanceId: entry.instanceId)
                }
                .id(entry.instanceId)
            } else if entry.kind == ScreenEntryKind.organizationsList {
                OrganizationsListView(entry: entry)
            } else if entry.kind == ScreenEntryKind.collectionsList {
                CollectionsListView(entry: entry)
            } else if entry.kind == ScreenEntryKind.foldersList {
                FoldersListView(entry: entry)
            } else if entry.kind == ScreenEntryKind.accountClientCertificate {
                AccountClientCertificateScreen(
                    accountId: entry.accountDetailId ?? "", makeModel: accountsModel.makeClientCertificateModel
                )
                .id(entry.instanceId)
            } else if entry.kind == ScreenEntryKind.accountDetail {
                AccountDetailScreen(
                    accountId: entry.accountDetailId ?? "", makeSession: accountsModel.makeDetailSession
                )
                .id(entry.instanceId)
            } else if entry.kind == ScreenEntryKind.authRequests {
                AuthRequestsScreen(
                    accountId: entry.accountDetailId ?? "", makeModel: accountsModel.makeAuthRequestsModel
                )
                .id(entry.instanceId)
            } else if entry.kind == ScreenEntryKind.authRequest {
                AuthRequestScreen(
                    accountId: entry.accountDetailId ?? "", requestId: entry.authRequestId ?? "",
                    makeModel: accountsModel.makeAuthRequestModel
                )
                .id(entry.instanceId)
            } else if entry.kind == ScreenEntryKind.equivalentDomains {
                EquivalentDomainsView(entry: entry)
            } else if entry.kind == ScreenEntryKind.duplicates {
                DuplicatesView(entry: entry)
            } else if entry.kind == ScreenEntryKind.downloads {
                DownloadsView(entry: entry)
            } else if entry.kind == ScreenEntryKind.cipherFiltersList {
                StackCipherFiltersView(entry: entry)
            } else if entry.kind == ScreenEntryKind.cipherFilterDetail {
                CipherFilterDetailView(entry: entry)
            } else if entry.kind == ScreenEntryKind.export_ {
                ExportView(entry: entry)
            } else if entry.kind == ScreenEntryKind.import {
                ImportView(entry: entry)
                    .id(entry.instanceId)
            } else if entry.kind == ScreenEntryKind.feedback {
                FeedbackView(entry: entry)
            } else if entry.kind == ScreenEntryKind.subscriptions {
                SubscriptionsSettingsView()
            }
        }
    }
}
