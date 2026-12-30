import SwiftUI
import KeyguardShared

struct CipherDetailView: View {
    #if os(iOS) && DEBUG
    @State private var sendingToWeb = false
    #endif
    let detail: VaultDetailSnapshot
    var showsNavigationTitle = false
    let invoke: (String) -> Void
    let toggleFavorite: () -> Void
    let totpProvider: @MainActor @Sendable (String) -> TotpFieldSnapshot?

    var body: some View {
        #if os(macOS)
        if showsNavigationTitle {
            detailContent
                .navigationTitle(detail.title.isEmpty ? L10n.untitled : detail.title)
        } else {
            detailContent
        }
        #else
        detailContent
            .navigationTitle("")
            .navigationBarTitleDisplayMode(.inline)
            #if DEBUG
        .sheet(isPresented: $sendingToWeb) { WebShareView(itemId: detail.cipherId) }
            #endif
        #endif
    }

    private var detailContent: some View {
        Group {
            if detail.notFound {
                ContentUnavailableView {
                    Label(L10n.itemNotFound, systemImage: "questionmark.folder")
                }
            } else if detail.isLoading {
                LoadingIndicator()
            } else {
                content
            }
        }
        .keepScreenAwake()
    }

    private var content: some View {
        DetailForm(items: detail.items, invoke: invoke) {
            DetailIdentityHeader(title: detail.title) { size in
                FaviconView(
                    iconKey: detail.iconKey,
                    placeholder: detail.iconPlaceholder,
                    fallbackSymbol: vaultItemTypeSymbol(detail.typeIcon),
                    size: size
                )
            }
        }
        .environment(\.detailTotpProvider, totpProvider)
        .toolbar { detailToolbar }
    }

    private var actionPlacement: ToolbarItemPlacement {
        #if os(macOS)
        .primaryAction
        #else
        .topBarTrailing
        #endif
    }

    @ToolbarContentBuilder
    private var detailToolbar: some ToolbarContent {
        #if os(macOS)
        if #available(macOS 26.0, *) {
            ToolbarSpacer(.fixed, placement: .primaryAction)
        }
        #endif
        ToolbarItem(id: "vault.item.favorite", placement: actionPlacement) {
            Button(
                favoriteTitle,
                systemImage: detail.favorite ? "star.fill" : "star",
                action: toggleFavorite
            )
            .disabled(!detail.canToggleFavorite)
            .help(favoriteTitle)
            .accessibilityAddTraits(detail.favorite ? .isSelected : [])
        }
        if let editActionId = detail.editActionId {
            ToolbarItem(id: "vault.item.edit", placement: actionPlacement) {
                Button(L10n.edit, systemImage: "pencil") {
                    invoke(editActionId)
                }
                .labelStyle(.iconOnly)
                .help(L10n.edit)
            }
        }
        if !detail.actions.isEmpty {
            ToolbarItem(id: "vault.item.more", placement: actionPlacement) {
                Menu(L10n.moreActions, systemImage: "ellipsis") {
                    #if os(iOS) && DEBUG
                    Button(L10n.itemShareTitle, systemImage: "paperplane") { sendingToWeb = true }
                    #endif
                    listActionMenuItems(actions: detail.actions) { invoke($0) }
                }
                .help(L10n.moreActions)
            }
        }
    }

    private var favoriteTitle: String {
        detail.favorite ? L10n.ciphersActionRemoveFromFavoritesTitle : L10n.ciphersActionAddToFavoritesTitle
    }
}

func vaultItemTypeSymbol(_ icon: String) -> String {
    switch icon {
    case "Login": return "person.badge.key"
    case "Card": return "creditcard"
    case "Identity": return "person.text.rectangle"
    case "SecureNote": return "note.text"
    case "SshKey": return "terminal"
    case "BankAccount": return "building.columns"
    case "DriversLicense": return "car"
    case "Passport": return "globe"
    case "GpgKey": return "key.horizontal"
    case "Environment": return "terminal"
    default: return "key"
    }
}
