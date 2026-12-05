import Foundation
import Observation
import KeyguardShared

@MainActor
@Observable
final class DialogsModel: SnapshotObserving {
    private(set) var attachmentArchiveExport: AttachmentArchiveExportFile?
    @ObservationIgnored private var attachmentArchiveExportTask: Task<Void, Never>?
    private let core: KeyguardCore
    private let formDialogs: any FormDialogsSource

    init(core: KeyguardCore, formDialogs: (any FormDialogsSource)? = nil) {
        self.core = core
        self.formDialogs = formDialogs ?? core.dialogs
    }

    /// Starts all app-level dialog channels. Editors use `startFormDialogs()`
    /// with their own source and present those dialogs above the owning form.
    func start() {
        startObservation(
            \.passwordMemorySubscription, into: \.passwordMemory, observe: core.dialogs.observePasswordMemory)
        startObservation(\.largeTypeSubscription, into: \.largeType, observe: core.dialogs.observeLargeType)
        startObservation(\.barcodeSubscription, into: \.barcode, observe: core.dialogs.observeBarcode)
        startObservation(
            \.passkeyCredentialSubscription, into: \.passkeyCredential, observe: core.dialogs.observePasskeyCredential)
        startObservation(
            \.attachmentPreviewSubscription, into: \.attachmentPreview, observe: core.dialogs.observeAttachmentPreview)
        startObservation(
            \.elevatedAccessSubscription, into: \.elevatedAccess, observe: core.dialogs.observeElevatedAccess)
        // The cipher detail's inactive-TOTP / inactive-passkey info dialog.
        startObservation(\.serviceInfoSubscription, into: \.serviceInfo, observe: core.dialogs.observeServiceInfo)
        // The HIBP breach dialogs (email / username, password, website).
        startObservation(\.emailLeakSubscription, into: \.emailLeak, observe: core.dialogs.observeEmailLeak)
        startObservation(\.passwordLeakSubscription, into: \.passwordLeak, observe: core.dialogs.observePasswordLeak)
        startObservation(\.websiteLeakSubscription, into: \.websiteLeak, observe: core.dialogs.observeWebsiteLeak)
        // The account "Change color" picker.
        startObservation(\.colorPickerSubscription, into: \.colorPicker, observe: core.dialogs.observeColorPicker)
        // The environment editor's drill-down picker of a field of another item.
        startObservation(
            \.cipherFieldPickerSubscription, into: \.cipherFieldPicker, observe: core.dialogs.observeCipherFieldPicker)
        // The collection / organization read-only "info" dialog.
        startObservation(\.infoDialogSubscription, into: \.infoDialog, observe: core.dialogs.observeInfoDialog)
        startFormDialogs()
    }

    func startFormDialogs() {
        startObservation(\.confirmationSubscription, into: \.confirmation, observe: formDialogs.observeConfirmation)
        startObservation(
            \.cipherLinkPickerSubscription, into: \.cipherLinkPicker, observe: formDialogs.observeCipherLinkPicker)
        startObservation(\.accountPickerSubscription, into: \.accountPicker, observe: formDialogs.observeAccountPicker)
    }

    func stopFormDialogs() {
        stopObservation(\.confirmationSubscription, resetting: \.confirmation, to: nil)
        stopObservation(\.cipherLinkPickerSubscription, resetting: \.cipherLinkPicker, to: nil)
        stopObservation(\.accountPickerSubscription, resetting: \.accountPicker, to: nil)
    }

    private(set) var passwordMemory: PasswordMemorySnapshot?

    private(set) var largeType: LargeTypeSnapshot?

    private(set) var barcode: BarcodeSnapshot?

    private(set) var passkeyCredential: PasskeyCredentialSnapshot?

    private(set) var attachmentPreview: AttachmentPreviewSnapshot? {
        didSet {
            if attachmentPreview == nil { cancelAttachmentArchiveExport() }
        }
    }

    private(set) var confirmation: ConfirmationSnapshot?

    /// The master-password re-prompt.
    private(set) var elevatedAccess: ElevatedAccessSnapshot?

    // Auxiliary windows and Recents present authentication in their own sheet
    // hierarchy. Only one host may present the shared request at a time.
    var elevatedAccessLocalHosts: Set<ElevatedAccessLocalHost> = []

    var elevatedAccessLocalHost: ElevatedAccessLocalHost? {
        elevatedAccessLocalHosts.max(by: { $0.rawValue < $1.rawValue })
    }

    private(set) var serviceInfo: ServiceDirectoryDetailSnapshot?

    private(set) var emailLeak: EmailLeakSnapshot?

    private(set) var passwordLeak: PasswordLeakSnapshot?

    private(set) var websiteLeak: WebsiteLeakSnapshot?

    private(set) var colorPicker: ColorPickerSnapshot?

    private(set) var infoDialog: InfoDialogSnapshot?

    private(set) var accountPicker: AccountPickerSnapshot?

    private(set) var cipherLinkPicker: CipherLinkPickerSnapshot?

    private(set) var cipherFieldPicker: CipherFieldPickerSnapshot?

    @ObservationIgnored private var passwordMemorySubscription: BridgeObservation?

    @ObservationIgnored private var largeTypeSubscription: BridgeObservation?

    @ObservationIgnored private var barcodeSubscription: BridgeObservation?

    @ObservationIgnored private var passkeyCredentialSubscription: BridgeObservation?

    @ObservationIgnored private var attachmentPreviewSubscription: BridgeObservation?

    @ObservationIgnored private var confirmationSubscription: BridgeObservation?

    @ObservationIgnored private var elevatedAccessSubscription: BridgeObservation?

    @ObservationIgnored private var serviceInfoSubscription: BridgeObservation?

    @ObservationIgnored private var emailLeakSubscription: BridgeObservation?

    @ObservationIgnored private var passwordLeakSubscription: BridgeObservation?

    @ObservationIgnored private var websiteLeakSubscription: BridgeObservation?

    @ObservationIgnored private var colorPickerSubscription: BridgeObservation?

    @ObservationIgnored private var infoDialogSubscription: BridgeObservation?

    @ObservationIgnored private var accountPickerSubscription: BridgeObservation?

    @ObservationIgnored private var cipherLinkPickerSubscription: BridgeObservation?

    @ObservationIgnored private var cipherFieldPickerSubscription: BridgeObservation?

    /// Highlights every Large Type tile up to (and including) `index`.
    func selectLargeTypeSymbol(index: Int) {
        core.dialogs.selectLargeTypeSymbol(index: Int32(index))
    }

    func setPasswordMemoryText(_ text: String) { core.dialogs.setPasswordMemoryText(text: text) }

    func verifyPasswordMemory() { core.dialogs.verifyPasswordMemory() }

    func closePasswordMemory() { core.dialogs.closePasswordMemory() }

    func closeLargeType() {
        core.dialogs.closeLargeType()
    }

    func selectBarcodeFormat(id: String) {
        core.dialogs.selectBarcodeFormat(id: id)
    }

    func closeBarcode() {
        core.dialogs.closeBarcode()
    }

    /// Only available when the producer exposes the use action (pick-passkey app mode).
    func usePasskeyCredential() {
        core.dialogs.usePasskeyCredential()
    }

    func closePasskeyCredential() {
        core.dialogs.closePasskeyCredential()
    }

    /// Copies the previewed attachment's text content through the shared
    /// CopyText, so clipboard auto-clear and copy events keep working.
    func copyAttachmentPreviewText() {
        core.dialogs.invokeAttachmentPreviewCopy()
    }

    /// Copies the full value of a JSON tree node: an object or an array as JSON.
    func copyAttachmentPreviewJsonNode(_ id: String) {
        core.dialogs.invokeAttachmentPreviewJsonCopy(id: id)
    }

    func backInAttachmentArchive() { core.dialogs.attachmentPreviewBack() }
    func openAttachmentArchiveBreadcrumb(_ index: Int) {
        core.dialogs.attachmentPreviewOpenBreadcrumb(index: Int32(index))
    }
    func saveAttachmentArchiveEntry() { core.dialogs.attachmentPreviewSave() }
    func openAttachmentArchiveEntry(_ id: String, save: Bool) {
        core.dialogs.attachmentPreviewOpenEntry(id: id, save: save)
    }
    func submitAttachmentArchivePassword(_ password: String) {
        core.dialogs.attachmentPreviewPassword(password: password)
    }
    func cancelAttachmentArchiveOperation() { core.dialogs.attachmentPreviewCancel() }

    func prepareAttachmentArchiveExport() {
        guard attachmentPreview?.exportId != nil, attachmentArchiveExport == nil else { return }
        let core = core
        core.dialogs.prepareAttachmentPreviewExport { [weak self] snapshot in
            Task { @MainActor in
                guard let snapshot else { return }
                guard let url = URL(string: snapshot.uri) else {
                    core.dialogs.finishAttachmentPreviewExport(id: snapshot.id, outcome: .failed)
                    return
                }
                guard let self, self.attachmentPreview?.exportId == snapshot.requestId else {
                    core.dialogs.finishAttachmentPreviewExport(id: snapshot.id, outcome: .cancelled)
                    return
                }
                let request = AttachmentArchiveExportFile(
                    id: snapshot.id, url: url, name: snapshot.name,
                    lease: GpgToolsExportLease {
                        core.dialogs.finishAttachmentPreviewExport(id: snapshot.id, outcome: .cancelled)
                    }
                )
                self.attachmentArchiveExport = request
                #if os(macOS)
                self.attachmentArchiveExportTask = Task { [weak self] in
                    do {
                        let saved = try await GpgToolsFileSupport.exportFile(request.url, suggestedName: request.name)
                        self?.finishAttachmentArchiveExport(request, outcome: saved ? .saved : .cancelled)
                    } catch is CancellationError {
                        self?.finishAttachmentArchiveExport(request, outcome: .cancelled)
                    } catch {
                        self?.finishAttachmentArchiveExport(request, outcome: .failed)
                    }
                }
                #endif
            }
        }
    }

    func finishAttachmentArchiveExport(
        _ request: AttachmentArchiveExportFile, outcome: AttachmentArchiveExportOutcomeSnapshot
    ) {
        core.dialogs.finishAttachmentPreviewExport(id: request.id, outcome: outcome)
        request.lease.release()
        if attachmentArchiveExport?.id == request.id { attachmentArchiveExport = nil }
        attachmentArchiveExportTask = nil
    }

    func closeAttachmentPreview() {
        cancelAttachmentArchiveExport()
        core.dialogs.closeAttachmentPreview()
    }

    private func cancelAttachmentArchiveExport() {
        attachmentArchiveExportTask?.cancel()
        attachmentArchiveExportTask = nil
        attachmentArchiveExport = nil
    }

    func setConfirmationItemBoolean(key: String, value: Bool) {
        formDialogs.setConfirmationItemBoolean(key: key, value: value)
    }

    func setConfirmationItemString(key: String, text: String) {
        formDialogs.setConfirmationItemString(key: key, text: text)
    }

    /// Selects an option of a confirmation CHOICE item identified by `key`.
    func selectConfirmationItemEnum(key: String, optionKey: String) {
        formDialogs.selectConfirmationItemEnum(key: key, optionKey: optionKey)
    }

    /// Adds a row to a list confirmation (Change tags).
    func addConfirmationItem() { formDialogs.addConfirmationItem() }

    func removeConfirmationItem(key: String) { formDialogs.removeConfirmationItem(key: key) }

    /// Opens the native file picker for a confirmation FILE item identified by `key`.
    func selectConfirmationItemFile(key: String) {
        formDialogs.selectConfirmationItemFile(key: key)
    }

    /// Opens the "Learn more" link of the selected option of confirmation CHOICE item `key`.
    func openConfirmationItemDoc(key: String) {
        formDialogs.openConfirmationItemDoc(key: key)
    }

    func clearConfirmationItemFile(key: String) {
        formDialogs.clearConfirmationItemFile(key: key)
    }

    /// Only enabled while every item validates; the shared producer runs the action,
    /// then the dialog dismisses.
    func confirmConfirmation() {
        formDialogs.confirmConfirmation()
    }

    func closeConfirmation() {
        formDialogs.closeConfirmation()
    }

    func setElevatedAccessPassword(text: String) {
        core.dialogs.setElevatedAccessPassword(text: text)
    }

    func triggerElevatedAccessBiometric() {
        core.dialogs.triggerElevatedAccessBiometric()
    }

    func triggerElevatedAccessYubiKey() {
        core.dialogs.triggerElevatedAccessYubiKey()
    }

    /// Confirms the re-prompt with the typed master password; on success the shared
    /// producer grants access and the original copy / reveal / edit action runs.
    func confirmElevatedAccess() {
        core.dialogs.confirmElevatedAccess()
    }

    func closeElevatedAccess() {
        core.dialogs.closeElevatedAccess()
    }

    func closeServiceInfo() {
        core.dialogs.closeServiceInfo()
    }

    func closeEmailLeak() {
        core.dialogs.closeEmailLeak()
    }

    func closePasswordLeak() {
        core.dialogs.closePasswordLeak()
    }

    func closeWebsiteLeak() {
        core.dialogs.closeWebsiteLeak()
    }

    func selectColorPickerSwatch(id: String) {
        core.dialogs.selectColorPickerSwatch(id: id)
    }

    /// The shared producer persists the chosen account color, then the dialog dismisses.
    func confirmColorPicker() {
        core.dialogs.confirmColorPicker()
    }

    func closeColorPicker() {
        core.dialogs.closeColorPicker()
    }

    func setCipherFieldPickerQuery(_ text: String) {
        core.dialogs.setCipherFieldPickerQuery(text: text)
    }

    func selectCipherFieldPickerItem(id: String) {
        core.dialogs.selectCipherFieldPickerItem(id: id)
    }

    func selectCipherFieldPickerField(id: String) {
        core.dialogs.selectCipherFieldPickerField(id: id)
    }

    func backCipherFieldPicker() {
        core.dialogs.backCipherFieldPicker()
    }

    func closeCipherFieldPicker() {
        core.dialogs.closeCipherFieldPicker()
    }

    func closeInfoDialog() {
        core.dialogs.closeInfoDialog()
    }

    func setCipherLinkPickerQuery(_ text: String) {
        formDialogs.setCipherLinkPickerQuery(text: text)
    }

    func selectCipherLinkPickerItem(id: String) {
        formDialogs.selectCipherLinkPickerItem(id: id)
    }

    func closeCipherLinkPicker() {
        formDialogs.closeCipherLinkPicker()
    }

    func setAccountPickerNewFolderName(_ text: String) {
        formDialogs.setAccountPickerNewFolderName(text: text)
    }

    func selectAccountPickerItem(key: String) {
        formDialogs.selectAccountPickerItem(key: key)
    }

    /// The shared producer sends the chosen ownership back into the create form,
    /// then the dialog dismisses.
    func confirmAccountPicker() {
        formDialogs.confirmAccountPicker()
    }

    func closeAccountPicker() {
        formDialogs.closeAccountPicker()
    }
}
