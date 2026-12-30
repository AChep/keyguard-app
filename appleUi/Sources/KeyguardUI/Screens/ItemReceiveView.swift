import CoreTransferable
import KeyguardShared
import SwiftUI
import UniformTypeIdentifiers
#if os(macOS)
import AppKit
#endif

/// A full-screen document picker or editor may cover the sheet without dismissing it.
@MainActor
@Observable
final class ItemReceivePresentation {
    private(set) var session: ItemReceiveSession?
    private(set) var snapshot: ItemReceiveSnapshot?
    private(set) var seconds = 0
    private(set) var maskGeneration = 0
    var export: ReceivedFileExport?
    let addForm = AddFormPresentation()
    var review: Review?
    @ObservationIgnored private var observation: BridgeObservation?

    struct Review: Identifiable {
        let id = UUID()
        let owner: ItemReceiveSession
    }

    func start(makeSession: () -> ItemReceiveSession, onClose: @escaping () -> Void) {
        guard session == nil else { return }
        let owner = makeSession()
        session = owner
        observation = BridgeObservation(
            owner.observe(
                onChange: { [weak self] snapshot in
                    self?.snapshot = snapshot
                    if snapshot.stage != "RECEIVED" {
                        self?.retireResult()
                    }
                },
                onSeconds: { [weak self] in self?.seconds = $0.intValue },
                onClose: { [weak self] in
                    self?.close()
                    onClose()
                }
            ))
    }

    func mask() {
        session?.mask()
        maskGeneration += 1
    }

    func retireResult() {
        export = nil
        review = nil
        addForm.close()
    }

    func close() {
        retireResult()
        session?.close()
        observation = nil
        session = nil
        snapshot = nil
        seconds = 0
    }
}

struct ItemReceiveView: View {
    @Environment(SessionFactory.self) private var sessions
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @Bindable var presentation: ItemReceivePresentation
    @State private var saveFailed = false
    private var snapshot: ItemReceiveSnapshot? { presentation.snapshot }
    private var seconds: Int { presentation.seconds }

    var body: some View {
        NavigationStack {
            Group {
                if let snapshot, let session = presentation.session {
                    if received || finished {
                        content(snapshot, session)
                    } else {
                        content(snapshot, session).keepScreenAwake(requiresPreference: false)
                    }
                } else {
                    ProgressView()
                }
            }
            .navigationTitle(received ? L10n.itemReceiveResultTitle : L10n.itemReceiveTitle)
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                if !received && snapshot?.stage != "CLEARED" {
                    ToolbarItem(placement: .cancellationAction) {
                        Button(finished ? L10n.done : L10n.cancel, action: close)
                    }
                }
            }
        }
        #if os(macOS)
        .frame(minWidth: 420, idealWidth: 480, minHeight: 500, idealHeight: 580)
        .onReceive(NotificationCenter.default.publisher(for: NSWindow.didResignKeyNotification)) { _ in
            presentation.mask()
        }
        #endif
        .privacySensitive()
        .appToastOverlay()
        .fileExporter(
            isPresented: Binding(get: { presentation.export != nil }, set: { _ in }),
            item: presentation.export,
            defaultFilename: presentation.export?.name,
            onCompletion: { outcome in
                if case .failure = outcome, presentation.export != nil { saveFailed = true }
                presentation.export = nil
            },
            onCancellation: { presentation.export = nil }
        )
        .alert(L10n.attachmentArchiveErrorExport, isPresented: $saveFailed) {
            Button(L10n.ok, role: .cancel) {}
        }
        .sheet(item: $presentation.review, onDismiss: presentation.addForm.close) { review in
            AddItemSheet(presentation: presentation.addForm, mode: .cipher, receiver: review.owner)
                .environment(\.addFieldMaskGeneration, presentation.maskGeneration)
                .privacySensitive()
                #if os(iOS)
            .presentationCompactAdaptation(.sheet)
                #endif
        }
        .onAppear(perform: start)
        .onChange(of: phase) { _, next in
            presentation.mask()
            if next == .background && !received && !finished {
                close()
            }
        }
        .onDisappear { presentation.mask() }
    }

    private func start() {
        presentation.start(makeSession: sessions.makeItemReceiveSession) { [dismiss] in dismiss() }
    }

    private var received: Bool { snapshot?.stage == "RECEIVED" }

    private var finished: Bool {
        snapshot?.stage == "FAILED" || snapshot?.stage == "CLEARED"
    }

    private func close() {
        presentation.close()
        dismiss()
    }

    @ViewBuilder
    private func content(_ state: ItemReceiveSnapshot, _ owner: ItemReceiveSession) -> some View {
        switch state.stage {
        case "SCAN":
            ReceiveInvitation(invitation: state.invitation, seconds: seconds)
        case "CODE":
            ReceiveVerification(seconds: seconds) { owner.verify(digits: $0) }
        case "RECEIVED":
            ReceivedSelection(state: state, owner: owner, export: $presentation.export, clear: close) {
                owner.mask()
                presentation.review = .init(owner: owner)
            }
        case "CLEARED":
            ShareStatus(
                systemImage: ShareOutcome.cleared.symbol, color: ShareOutcome.cleared.color,
                title: L10n.itemReceiveClearedTitle
            )
            .wizardFooter { ShareButton(title: L10n.done, action: close) }
        case "FAILED":
            ShareStatus(
                systemImage: ShareOutcome.failed.symbol, color: ShareOutcome.failed.color,
                title: L10n.itemReceiveFailedTitle,
                detail: L10n.itemReceiveFailedText
            )
            .wizardFooter {
                ShareButton(title: L10n.retry) {
                    presentation.close()
                    start()
                }
            }
        case "RECEIVING" where state.progress >= 0:
            ShareTransfer(progress: Int(state.progress), sending: false, seconds: seconds)
        default:
            ShareStatus(
                systemImage: nil, title: progressTitle(state.stage),
                detail: progressDetail(state.stage)
            ) {
                ShareCountdown(seconds: seconds)
            }
        }
    }

    private func progressDetail(_ stage: String) -> String? {
        switch stage {
        case "READY": L10n.itemReceiveWaitingText
        case "PREPARING", "RECEIVING": L10n.webShareKeepOpenNote
        default: nil
        }
    }

    private func progressTitle(_ stage: String) -> String {
        switch stage {
        case "CONFIRM": L10n.itemReceiveConfirmTitle
        case "READY": L10n.itemReceiveWaitingTitle
        case "PREPARING": L10n.itemReceivePreparingTitle
        case "RECEIVING": L10n.itemReceiveReceivingTitle
        default: L10n.nativeSyncConnecting
        }
    }
}

struct ReceiveInvitation: View {
    let invitation: String?
    let seconds: Int
    @State private var initialSeconds = 0

    var body: some View {
        GeometryReader { geometry in
            let area = geometry.size
            let side = min(232, max(1, area.width - 96), max(1, area.height - 80))
            if area.height < 420 && area.width >= 480 {
                HStack(spacing: 16) {
                    code(size: min(side, area.width * 0.4))
                    ScrollView {
                        VStack(spacing: 16) {
                            WizardHeading(title: L10n.itemReceiveScanTitle)
                            guidance
                        }
                        .multilineTextAlignment(.center)
                        .padding(.vertical, 12)
                    }
                }
                .padding(.horizontal, 16)
                .frame(maxWidth: 768, maxHeight: .infinity)
                .frame(maxWidth: .infinity)
            } else {
                SharePage(centered: true) {
                    if area.height >= 420 { WizardHeading(title: L10n.itemReceiveScanTitle) }
                    code(size: side)
                    if area.height < 420 { WizardHeading(title: L10n.itemReceiveScanTitle) }
                    guidance
                }
            }
        }
        .onChange(of: seconds, initial: true) { _, left in
            if left > initialSeconds { initialSeconds = left }
        }
    }

    @ViewBuilder private func code(size: CGFloat) -> some View {
        if let invitation {
            PairingCodeCard(
                code: invitation, size: size,
                remaining: TimeInterval(seconds), total: TimeInterval(initialSeconds))
        }
    }

    @ViewBuilder private var guidance: some View {
        ShareCountdown(seconds: seconds)
        Text(L10n.itemReceiveScanText(L10n.scanqrTitle))
            .font(.footnote)
            .foregroundStyle(.secondary)
    }
}

struct ReceiveVerification: View {
    let seconds: Int
    let verify: (String) -> Void
    @State private var digits = ""
    @FocusState private var codeFocused: Bool

    static func accepts(_ digits: String) -> Bool {
        digits.utf8.count == 6 && digits.utf8.allSatisfy { (48...57).contains($0) }
    }

    var body: some View {
        SharePage(centered: true) {
            ShareVerificationHeader(prompt: L10n.itemReceiveCodeText)
            VStack(spacing: 6) {
                Text(L10n.verificationCode)
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(.wizardDetail)
                    .accessibilityHidden(true)
                TextField("", text: $digits)
                    .accessibilityLabel(L10n.verificationCode)
                    .textFieldStyle(.plain)
                    .font(.title2.monospacedDigit())
                    .multilineTextAlignment(.center)
                    .environment(\.layoutDirection, .leftToRight)
                    .autocorrectionDisabled()
                    #if os(iOS)
                .keyboardType(.asciiCapableNumberPad)
                .textInputAutocapitalization(.never)
                    #endif
                    .focused($codeFocused)
                    .onSubmit { if Self.accepts(digits) { verify(digits) } }
                    .padding(.horizontal, 12)
                    .frame(minHeight: 48)
                    .background(Color.primary.opacity(0.06), in: RoundedRectangle(cornerRadius: 12))
                    .overlay {
                        RoundedRectangle(cornerRadius: 12)
                            .strokeBorder(
                                codeFocused ? Color.accentColor : Color.primary.opacity(0.45),
                                lineWidth: codeFocused ? 2 : 1
                            )
                            .allowsHitTesting(false)
                    }
                    .contentShape(Rectangle())
                    .onTapGesture { codeFocused = true }
            }
            ShareCountdown(seconds: seconds)
        }
        .wizardFooter {
            ShareButton(title: L10n.verify) { verify(digits) }
                .disabled(!Self.accepts(digits))
                #if os(macOS)
            .keyboardShortcut(.defaultAction)
                #endif
        }
    }
}

private struct ReceivedSelection: View {
    let state: ItemReceiveSnapshot
    let owner: ItemReceiveSession
    @Binding var export: ReceivedFileExport?
    let clear: () -> Void
    let review: () -> Void

    var body: some View {
        Form {
            if !state.fields.isEmpty {
                Section {
                    ForEach(state.fields, id: \.index) { field in
                        ReceivedFieldRow(field: field, owner: owner)
                    }
                }
            }
            if !state.files.isEmpty {
                Section(L10n.attachments) {
                    ForEach(state.files, id: \.index) { file in
                        HStack(spacing: 12) {
                            Image(systemName: "paperclip")
                                .font(.title3)
                                .foregroundStyle(.tint)
                                .frame(width: 28)
                                .accessibilityHidden(true)
                            VStack(alignment: .leading, spacing: 4) {
                                Text(verbatim: file.name).typesettingLanguage(.nonLinguistic)
                                Text(verbatim: file.size).font(.subheadline).foregroundStyle(.secondary)
                            }
                            Spacer()
                            Button {
                                let index = file.index
                                let source = owner
                                export = ReceivedFileExport(name: file.name) { [weak source] in
                                    source?.attachment(index: index)
                                }
                            } label: {
                                Label(L10n.itemReceiveSaveFile(file.name), systemImage: "square.and.arrow.down")
                                    .iconTouchTarget()
                            }
                            .labelStyle(.iconOnly)
                            .buttonStyle(.borderless)
                            .disabled(export != nil)
                        }
                    }
                }
            }
        }
        .formStyle(.grouped)
        .wizardFooter {
            ReceiveResultActions(canSave: state.canSave, clear: clear, review: review)
                .disabled(export != nil)
        }
    }
}

struct ReceiveResultActions: View {
    let canSave: Bool
    let clear: () -> Void
    let review: () -> Void

    var body: some View {
        Group {
            if canSave {
                ShareDecision(
                    decline: L10n.itemReceiveClearButton, onDecline: clear,
                    approve: L10n.itemReceiveSaveButton, onApprove: review)
            } else {
                Button(action: clear) { Text(L10n.itemReceiveClearButton).frame(maxWidth: .infinity) }
                    .buttonStyle(.bordered)
                    .controlSize(.large)
            }
        }
    }
}

extension View {
    /// Gives an icon-only button label the minimum touch size.
    fileprivate func iconTouchTarget() -> some View {
        frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())
    }
}

private struct ReceivedFieldRow: View {
    let field: ItemReceiveField
    let owner: ItemReceiveSession
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        ShareFieldRow(index: Int(field.index), preview: field.labelPreview, name: { field.label }) { label in
            fieldContent(label)
        }
    }

    private func fieldContent(_ label: String) -> some View {
        let name = label.allSatisfy(\.isWhitespace) ? L10n.customField : label
        let layout =
            typeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading)) : AnyLayout(HStackLayout(alignment: .top))
        return layout {
            ShareFieldLabel(label: name) {
                ReceivedValue(value: field.revealed)
            }
            HStack {
                Button {
                    owner.toggle(index: field.index)
                } label: {
                    Label(
                        field.revealed == nil ? L10n.itemReceiveRevealField(name) : L10n.itemReceiveHideField(name),
                        systemImage: field.revealed == nil ? "eye" : "eye.slash"
                    )
                    .iconTouchTarget()
                }
                Button {
                    owner.doCopy(index: field.index)
                } label: {
                    Label(L10n.itemReceiveCopyField(name), systemImage: "doc.on.doc")
                        .iconTouchTarget()
                }
            }
            .buttonStyle(.borderless)
            .labelStyle(.iconOnly)
        }
        .padding(.vertical, 4)
    }
}

/// Keep the Hide and Copy buttons reachable even for a large note.
struct ReceivedValue: View {
    let value: String?

    var body: some View {
        if let value, Self.needsBlocks(value) {
            let blocks = Self.blocks(value)
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 0) {
                    ForEach(blocks.indices, id: \.self) { index in
                        let block = blocks[index]
                        // The next block already starts on a new line.
                        let dropBreak = index < blocks.count - 1 && block.last?.isNewline == true
                        Text(verbatim: String(dropBreak ? block.dropLast() : block))
                            .typesettingLanguage(.nonLinguistic)
                            .font(.body.monospaced())
                            .fixedSize(horizontal: false, vertical: true)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
            }
            .frame(height: 240)
        } else {
            let display = value?.isEmpty == true ? L10n.emptyValue : value
            let content = AnimatedConcealedText(text: display ?? "", masked: value == nil)
                .typesettingLanguage(.nonLinguistic)
                .accessibilityLabel(Text(verbatim: display ?? L10n.hidden))
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
            ViewThatFits(in: .vertical) {
                content
                ScrollView { content }
            }
            .frame(maxHeight: 240)
        }
    }

    static func needsBlocks(_ value: String) -> Bool {
        // Keep ordinary single-line tokens together. Very large text still needs lazy layout.
        let size = value.utf8.count
        return size > 4096 || (size > 1024 && value.contains(where: \.isNewline))
    }

    static func blocks(_ value: String) -> [Substring] {
        var remaining = value[...]
        var result: [Substring] = []
        while let limit = remaining.index(remaining.startIndex, offsetBy: 256, limitedBy: remaining.endIndex),
            limit < remaining.endIndex
        {
            let newline = remaining[..<limit].lastIndex(where: \.isNewline)
            let end = newline.map { remaining.index(after: $0) } ?? limit
            result.append(remaining[..<end])
            remaining = remaining[end...]
        }
        result.append(remaining)
        return result
    }
}

/// The exporter requests bytes lazily. A late request after clearing or locking returns no data.
struct ReceivedFileExport: Transferable {
    let name: String
    let load: @MainActor @Sendable () -> Data?

    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(exportedContentType: .data) { file in
            guard let bytes = await file.load() else { throw CancellationError() }
            return bytes
        }
        .suggestedFileName { $0.name }
    }
}
