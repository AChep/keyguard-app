import SwiftUI
import KeyguardShared

struct AccountDetailView: View {
    let detail: AccountDetailSnapshot
    let invoke: (String) -> Void

    var body: some View {
        Group {
            if detail.notFound {
                ContentUnavailableView {
                    Label(L10n.accountNotFoundTitle, systemImage: "person.crop.circle.badge.questionmark")
                }
            } else if !detail.loaded {
                LoadingIndicator()
            } else {
                accountForm
            }
        }
        #if os(iOS)
        .navigationTitle("")
        .navigationBarTitleDisplayMode(.inline)
        #else
        .navigationTitle(accountTitle)
        #endif
        .keepScreenAwake()
    }

    private var accountSymbol: String {
        switch detail.accountType {
        case "BITWARDEN": "cloud"
        case "KEEPASS": "doc.badge.ellipsis"
        case "NATIVE": "laptopcomputer.and.iphone"
        default: "person.crop.circle"
        }
    }

    private var accountTitle: String {
        detail.title.isEmpty ? L10n.account : detail.title
    }

    private var accountSubtitle: String? {
        detail.host == accountTitle ? nil : detail.host
    }

    @ViewBuilder
    private var accountForm: some View {
        #if os(iOS)
        DetailForm(items: detail.items, invoke: invoke) {
            VStack(spacing: 0) {
                DetailIdentityHeader(
                    title: accountTitle,
                    subtitle: accountSubtitle
                ) { size in
                    Image(systemName: accountSymbol)
                        .resizable()
                        .scaledToFit()
                        .foregroundStyle(.tint)
                        .frame(width: size, height: size)
                        .accessibilityHidden(true)
                }
                syncStatus
                    .padding(.bottom, 12)
            }
            .animation(.default, value: detail.syncing)
        }
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                headerActions
            }
        }
        #else
        DetailScaffold(
            title: accountTitle,
            subtitle: accountSubtitle,
            items: detail.items,
            invoke: invoke
        ) {
            DetailHeaderSymbol(systemName: accountSymbol)
        } actions: {
            syncStatus
            headerActions
        }
        #endif
    }

    @ViewBuilder
    private var syncStatus: some View {
        if detail.syncing {
            HStack(spacing: 6) {
                ProgressView().controlSize(.small)
                Text(L10n.syncstatusStatusSyncing)
                    .font(.subheadline)
            }
            .accessibilityElement(children: .combine)
        } else if let action = detail.primaryAction {
            Button(action.title) {
                invoke(action.id)
            }
            .buttonStyle(.borderedProminent)
        }
    }

    @ViewBuilder
    private var headerActions: some View {
        // The web vault is for a Bitwarden account; the local vault reveals a
        // KeePass account's database file.
        if let actionId = detail.openWebVaultActionId {
            Button {
                invoke(actionId)
            } label: {
                Label(L10n.webVault, systemImage: "safari")
            }
            .help(L10n.launchWebVault)
        }
        if let actionId = detail.openLocalVaultActionId {
            Button {
                invoke(actionId)
            } label: {
                Label(L10n.localVault, systemImage: "folder")
            }
            .help(L10n.localVault)
        }
        if !detail.actions.isEmpty {
            Menu {
                listActionMenuItems(actions: detail.actions) {
                    invoke($0)
                }
            } label: {
                Image(systemName: "ellipsis.circle")
                    .touchTarget()
            }
            .menuStyle(.borderlessButton)
            .fixedSize()
            .accessibilityLabel(L10n.accountActionsTitle)
            .help(L10n.accountActionsTitle)
        }
    }
}
