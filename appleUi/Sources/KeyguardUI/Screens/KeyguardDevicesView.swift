import SwiftUI
import KeyguardShared

/// The other devices of a sync group, and what adds one: a menu asks which of the two
/// devices shows the code.
struct KeyguardDevicesListSection: View {
    let title: String
    let model: KeyguardDevicesModel
    let showDetails: ((String) -> Void)?
    /// Adds a device, scanning its code if `true`, or showing one; `nil` hides the row.
    let addDevice: (@MainActor (_ scan: Bool) -> Void)?

    private var snapshot: KeyguardDevicesSnapshot { model.snapshot }

    var body: some View {
        let devices = snapshot.devices.filter { !$0.isThisDevice }
        if devices.isEmpty, let addDevice {
            Section {
                KeyguardPairMenuRow(
                    title: L10n.appLinkLinkDeviceTitle,
                    text: L10n.appLinkLinkDeviceText,
                    systemImage: "link.badge.plus",
                    pair: addDevice
                )
            }
        } else if !devices.isEmpty {
            Section(title) {
                if let addDevice {
                    Menu {
                        KeyguardPairMethodButtons(pair: addDevice)
                    } label: {
                        Label(snapshot.addDeviceTitle, systemImage: "plus")
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .touchTarget()
                            .contentShape(Rectangle())
                    }
                    .menuStyle(.borderlessButton)
                    .menuIndicator(.hidden)
                }
                ForEach(devices, id: \.id) { device in
                    KeyguardDeviceRow(
                        device: device,
                        showDetails: showDetails,
                        remove: { model.remove(id: device.id) }
                    )
                }
            }
        }
    }
}

/// Warns that this device was removed from the group.
struct KeyguardDevicesRemovedRow: View {
    let snapshot: KeyguardDevicesSnapshot

    var body: some View {
        Label {
            Text(
                snapshot.removedByRemoved
                    ? L10n.appLinkAlertRemovedThisByFormerText : L10n.appLinkRemovedRelinkText
            )
            .fixedSize(horizontal: false, vertical: true)
        } icon: {
            Image(systemName: "exclamationmark.triangle.fill")
                .foregroundStyle(.red)
        }
    }
}

/// Leaves the sync group.
struct KeyguardDevicesLeaveSection: View {
    let model: KeyguardDevicesModel

    private var snapshot: KeyguardDevicesSnapshot { model.snapshot }

    var body: some View {
        if snapshot.canLeave {
            Section {
                Button(role: .destructive, action: model.leave) {
                    Label {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(snapshot.leaveTitle)
                                .foregroundStyle(.red)
                            Text(snapshot.leaveText)
                                .font(.subheadline)
                                .foregroundStyle(.secondary)
                        }
                        .fixedSize(horizontal: false, vertical: true)
                    } icon: {
                        Image(systemName: "rectangle.portrait.and.arrow.right")
                            .foregroundStyle(.red)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .touchTarget()
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
        }
    }
}

struct KeyguardDevicesHeaderRow: View {
    let header: KeyguardDevicesSnapshot.Header

    var body: some View {
        let count = header.upToDateText ?? L10n.nativeDevicesAloneTitle
        let failed = header.status == .error
        VStack(spacing: 4) {
            Text(failed ? header.relayText : count)
                .font(.title2.weight(.semibold))
                .foregroundStyle(failed ? Color.red : Color.primary)
            Text(failed ? count : header.relayText)
                .font(.callout)
                .foregroundStyle(.secondary)
            if let storageText = header.storageText {
                Text(storageText)
                    .font(.callout)
                    .foregroundStyle(.secondary)
            }
        }
        .multilineTextAlignment(.center)
        .fixedSize(horizontal: false, vertical: true)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isHeader)
    }
}

private struct KeyguardDeviceRow: View {
    let device: KeyguardDevicesSnapshot.Device
    let showDetails: ((String) -> Void)?
    let remove: () -> Void

    @Environment(\.locale) private var locale

    var body: some View {
        HStack(spacing: 12) {
            if let showDetails {
                Button {
                    showDetails(device.id)
                } label: {
                    deviceLabel
                }
                .buttonStyle(.plain)
                .accessibilityHint(L10n.nativeDeviceDetails)
            } else {
                deviceLabel
            }
            if device.canRemove {
                Menu {
                    actions
                } label: {
                    Image(systemName: "ellipsis.circle")
                        .touchTarget()
                }
                .menuStyle(.borderlessButton)
                .menuIndicator(.hidden)
                .fixedSize()
                .accessibilityLabel(L10n.moreActions)
                .accessibilityValue(device.label)
            }
        }
        .contextMenu {
            actions
        }
    }

    private var deviceLabel: some View {
        HStack(spacing: 12) {
            Image(systemName: platformSymbol)
                .font(.title3)
                .foregroundStyle(.tint)
                .frame(width: 28)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(device.label)
                    .font(.body.weight(.medium))
                    .fixedSize(horizontal: false, vertical: true)
                Text(device.fingerprint)
                    .font(.footnote.monospaced())
                    .foregroundStyle(.secondary)
                TimelineView(.periodic(from: .now, by: 60)) { context in
                    if let text = device.statusLine(now: context.date, locale: locale) {
                        Text(text)
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    }
                }
            }
            Spacer(minLength: 8)
            if let status = device.status {
                KeyguardStatusDot(status: status)
            }
        }
        .touchTarget()
        .contentShape(Rectangle())
    }

    private var actions: some View {
        KeyguardDeviceActions(device: device, remove: remove)
    }

    private var platformSymbol: String { keyguardPlatformSymbol(device.platform) }
}

/// What a device offers in its menus: removing it, if this device may.
struct KeyguardDeviceActions: View {
    let device: KeyguardDevicesSnapshot.Device
    let remove: () -> Void

    var body: some View {
        if device.canRemove {
            Button(role: .destructive, action: remove) {
                Label(L10n.remove, systemImage: "trash")
            }
        }
    }
}

extension KeyguardDevicesSnapshot.Device {
    /// How the device is connected, and "Last seen 5 min. ago via relay" while it has no session.
    func statusLine(now: Date, locale: Locale) -> String? {
        guard let lastSeenAtMs = lastSeenAtMs?.int64Value else {
            return statusText
        }
        let lastSeenAt = Date(timeIntervalSince1970: TimeInterval(lastSeenAtMs) / 1000)
        let formatter = RelativeDateTimeFormatter()
        formatter.locale = locale
        formatter.unitsStyle = .abbreviated
        let time = formatter.localizedString(for: lastSeenAt, relativeTo: now)
        let seen = lastTransportText.map { L10n.appLinkDeviceLastSeen(time, $0) } ?? L10n.appLinkDeviceLastSeenAt(time)
        return [statusText, seen].compactMap { $0 }.joined(separator: "\n")
    }
}

/// The SF Symbol of the platform a device record names.
func keyguardPlatformSymbol(_ platform: String) -> String {
    switch platform {
    case "android": "smartphone"
    case "ios": "iphone"
    case "wear": "applewatch"
    case "macos": "laptopcomputer"
    case "windows": "pc"
    case "linux", "desktop": "desktopcomputer"
    default: "laptopcomputer.and.iphone"
    }
}

/// The color of a sync status: up to date, behind, failing, or offline.
struct KeyguardStatusDot: View {
    let status: KeyguardDevicesSnapshot.Status

    var body: some View {
        Circle()
            .fill(color)
            .frame(width: 10, height: 10)
            .accessibilityHidden(true)
    }

    private var color: Color { status.color }
}

extension KeyguardDevicesSnapshot.Status {
    /// The color of the status: up to date, behind, failing, or offline.
    var color: Color {
        switch self {
        case .ok: .green
        case .warning: .orange
        case .error: .red
        default: .secondary
        }
    }
}
