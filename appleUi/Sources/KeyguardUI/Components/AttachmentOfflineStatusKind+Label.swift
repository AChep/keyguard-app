import KeyguardShared
import SwiftUI

extension AttachmentOfflineStatusKind {
    /// The status of the attachment's offline copy.
    var title: String {
        switch self {
        case AttachmentOfflineStatusKind.saving: L10n.fileStatusSavingOffline
        case AttachmentOfflineStatusKind.waiting: L10n.fileStatusWaitingForUnmeteredNetwork
        case AttachmentOfflineStatusKind.available: L10n.fileStatusAvailableOffline
        case AttachmentOfflineStatusKind.failed: L10n.fileStatusSavingOfflineFailed
        default: ""
        }
    }

    /// The SF Symbol of the status, `nil` while the copy is being saved.
    var systemImage: String? {
        switch self {
        case AttachmentOfflineStatusKind.waiting: "clock"
        case AttachmentOfflineStatusKind.available: "pin.circle"
        case AttachmentOfflineStatusKind.failed: "exclamationmark.triangle.fill"
        default: nil
        }
    }

    /// The tint of the status label.
    var tint: Color {
        switch self {
        case AttachmentOfflineStatusKind.failed: Color.red
        // Waiting is no failure and no copy yet.
        case AttachmentOfflineStatusKind.waiting: Color.secondary
        default: Color.green
        }
    }
}
