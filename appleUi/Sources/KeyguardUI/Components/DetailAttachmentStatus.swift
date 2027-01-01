import SwiftUI
import KeyguardShared

/// Byte progress changes this row without replacing the detail or its actions.
struct DetailAttachmentStatus: View {
    let attachment: AttachmentFieldSnapshot

    @State private var observation: BridgeObservation?
    @State private var progress: AttachmentFieldSnapshot?

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            attachmentStatus(progress ?? attachment)
        }
        .onAppear { observe(attachment.updates) }
        .onChange(of: attachment.updates) { _, updates in observe(updates) }
        .onDisappear(perform: stop)
    }

    private func observe(_ updates: AttachmentProgressSource?) {
        stop()
        if let updates {
            observation = BridgeObservation(
                updates.observe { value in
                    progress = value
                })
        }
    }

    private func stop() {
        observation?.cancel()
        observation = nil
        progress = nil
    }

    @ViewBuilder
    private func attachmentStatus(_ status: AttachmentFieldSnapshot) -> some View {
        if status.status == AttachmentStatusKind.loading {
            HStack(spacing: 6) {
                attachmentProgress(status.progress)
                if let downloaded = status.downloadedText {
                    Text(downloaded)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
        } else if status.status == AttachmentStatusKind.failed {
            Label(
                status.autoResume ? L10n.fileStatusDownloadFailedAutoResuming : L10n.fileStatusDownloadingFailed,
                systemImage: "exclamationmark.triangle.fill"
            )
            .font(.caption)
            .foregroundStyle(.red)
        } else if status.status == AttachmentStatusKind.downloaded {
            Label(L10n.fileStatusDownloaded, systemImage: "checkmark.circle")
                .font(.caption)
                .foregroundStyle(.green)
        } else if status.status == AttachmentStatusKind.pendingUpload {
            Text(L10n.fileStatusPendingUpload)
                .font(.caption)
                .foregroundStyle(.secondary)
        }
        if let offline = status.offline {
            attachmentOfflineStatus(offline)
        }
    }

    @ViewBuilder
    private func attachmentOfflineStatus(_ offline: AttachmentOfflineSnapshot) -> some View {
        let kind = offline.status
        if kind == AttachmentOfflineStatusKind.saving {
            HStack(spacing: 6) {
                attachmentProgress(offline.progress)
                Text(kind.title)
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        } else if let systemImage = kind.systemImage {
            Label(kind.title, systemImage: systemImage)
                .font(.caption)
                .foregroundStyle(kind.tint)
        }
    }

    /// A bar for a known fraction, or a small spinner when the size is unknown.
    @ViewBuilder
    private func attachmentProgress(_ progress: Float) -> some View {
        if progress >= 0 {
            ProgressView(value: Double(progress))
                .frame(width: 120)
        } else {
            ProgressView()
                .controlSize(.small)
        }
    }
}
