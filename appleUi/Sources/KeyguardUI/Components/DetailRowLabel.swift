import SwiftUI
import KeyguardShared

/// The same leading icon, text hierarchy, and disclosure treatment for detail links.
struct DetailRowLabel: View {
    var systemImage: String? = nil
    let title: String
    var subtitle: String? = nil
    var disclosure: String? = nil
    var favicon: FaviconView? = nil
    var colorizeTitle = false
    var attachmentDrag: AttachmentDragSnapshot? = nil
    /// A count of what waits for the user, such as pending access requests; hidden unless positive.
    var badgeCount: Int? = nil

    var body: some View {
        HStack(spacing: 12) {
            if let favicon {
                favicon
            } else if let systemImage {
                Image(systemName: systemImage)
                    .foregroundStyle(.secondary)
                    .frame(width: 20)
                    .accessibilityHidden(true)
                    #if os(iOS)
                .modifier(DetailAttachmentDrag(drag: attachmentDrag))
                    #endif
            }
            VStack(alignment: .leading, spacing: 4) {
                PasswordText(title, colorize: colorizeTitle)
                if let subtitle, !subtitle.isEmpty {
                    Text(subtitle)
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
            }
            .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
            if let badgeCount, badgeCount > 0 {
                DetailCountBadge(count: badgeCount)
            }
            if let disclosure {
                Image(systemName: disclosure)
                    .font(.footnote)
                    .foregroundStyle(.tertiary)
                    .accessibilityHidden(true)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// A red count capsule, like the badge of an app icon.
struct DetailCountBadge: View {
    let count: Int

    var body: some View {
        Text(count, format: .number)
            .font(.caption.weight(.semibold))
            .monospacedDigit()
            .foregroundStyle(.white)
            .padding(.horizontal, 7)
            .padding(.vertical, 2)
            .background(.red, in: Capsule())
            .fixedSize()
    }
}
