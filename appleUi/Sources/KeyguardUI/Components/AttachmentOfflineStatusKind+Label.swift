import KeyguardShared

extension AttachmentOfflineStatusKind {
    /// The status of the attachment's offline copy.
    var title: String {
        switch self {
        case AttachmentOfflineStatusKind.saving: L10n.fileStatusSavingOffline
        case AttachmentOfflineStatusKind.available: L10n.fileStatusAvailableOffline
        case AttachmentOfflineStatusKind.failed: L10n.fileStatusSavingOfflineFailed
        default: ""
        }
    }

    /// The SF Symbol of the status, `nil` while the copy is being saved.
    var systemImage: String? {
        switch self {
        case AttachmentOfflineStatusKind.available: "pin.circle"
        case AttachmentOfflineStatusKind.failed: "exclamationmark.triangle.fill"
        default: nil
        }
    }
}
