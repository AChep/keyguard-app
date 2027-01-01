import SwiftUI
import KeyguardShared

struct AppLinkDeviceDetailsView: View {
    @State private var model: DetailSessionModel<String, AppLinkDeviceDetailsSnapshot, AppLinkDeviceDetailsSession>
    let deviceId: String

    init(deviceId: String, makeSession: @escaping (String) -> AppLinkDeviceDetailsSession) {
        self.deviceId = deviceId
        _model = State(
            wrappedValue: DetailSessionModel(
                makeSession: makeSession,
                subscribe: { BridgeObservation($0.observe(onChange: $1)) }
            ))
    }

    var body: some View {
        DetailSessionContent(model: model, target: deviceId) { snapshot, perform in
            if !snapshot.loaded {
                LoadingIndicator()
            } else if snapshot.failed {
                ContentUnavailableView {
                    Label(L10n.nativeDeviceDetailsFailed, systemImage: "exclamationmark.triangle")
                } actions: {
                    Button(L10n.retry) { perform { $0.retry() } }
                }
            } else if let device = snapshot.device {
                details(device, perform: perform)
            } else {
                ContentUnavailableView(L10n.appLinkDeviceUnavailable, systemImage: "questionmark.circle")
            }
        }
        .navigationTitle(L10n.nativeDeviceDetails)
    }

    private func details(
        _ device: AppLinkDeviceDetailsSnapshot.Device,
        perform: SessionActions<AppLinkDeviceDetailsSession>
    ) -> some View {
        SettingsForm {
            Section {
                Label {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(device.name)
                            .font(.title2.weight(.semibold))
                        Text(device.platformLabel)
                            .foregroundStyle(.secondary)
                        HStack {
                            KeyguardStatusDot(status: device.health)
                            Text(device.status)
                                .font(.subheadline.weight(.medium))
                        }
                    }
                    .fixedSize(horizontal: false, vertical: true)
                } icon: {
                    Image(systemName: keyguardPlatformSymbol(device.platform))
                }
                .accessibilityElement(children: .combine)
                .accessibilityAddTraits(.isHeader)
            }
            Section(L10n.nativeSyncActivityTitle) {
                if let contact = device.lastContact {
                    activity(L10n.nativeDeviceLastContact, value: contact, symbol: "clock")
                }
                activity(device.linkedTitle, value: device.linkedAt, symbol: "calendar")
            }
            Section {
                identifier(L10n.appLinkDeviceFingerprint, value: device.fingerprint, hint: L10n.copyFingerprint) {
                    perform { $0.doCopyFingerprint() }
                }
                identifier(L10n.nativeDeviceId, value: device.id, hint: L10n.copyId) {
                    perform { $0.doCopyId() }
                }
            }
        }
    }

    private func activity(_ title: String, value: String, symbol: String) -> some View {
        Label {
            VStack(alignment: .leading, spacing: 4) {
                Text(title)
                Text(value)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
            }
            .fixedSize(horizontal: false, vertical: true)
        } icon: {
            Image(systemName: symbol)
        }
        .accessibilityElement(children: .combine)
    }

    private func identifier(_ title: String, value: String, hint: String, copy: @escaping () -> Void) -> some View {
        Button(action: copy) {
            HStack {
                VStack(alignment: .leading, spacing: 4) {
                    Text(title)
                    Text(verbatim: "\u{2066}\(value)\u{2069}")
                        .font(.footnote.monospaced())
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 8)
                Image(systemName: "doc.on.doc")
                    .foregroundStyle(.secondary)
                    .accessibilityHidden(true)
            }
            .touchTarget()
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityHint(hint)
    }
}
