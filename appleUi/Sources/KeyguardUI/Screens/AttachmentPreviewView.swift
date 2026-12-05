import SwiftUI
import KeyguardShared
#if canImport(AppKit)
import AppKit
#endif
#if canImport(UIKit)
import UIKit
#endif

struct AttachmentPreviewView: View {
    @Environment(DialogsModel.self) private var dialogsModel
    @Environment(\.dismiss) private var dismiss

    /// `0` renders the preview or JSON tree, `1` shows the raw source.
    @State private var textMode = 0
    @State private var archivePassword = ""
    @FocusState private var archivePasswordFocused: Bool
    @State private var archiveScrollTargets: [String: String] = [:]

    var body: some View {
        let export = dialogsModel.attachmentArchiveExport
        let snapshot = dialogsModel.attachmentPreview
        let busy = snapshot?.busy == true || snapshot?.exportId != nil
        // Inside an archive the dismiss button steps back, like an embedded editor step.
        ModalSheet(
            title: snapshot?.fileName ?? L10n.attachment,
            width: 640,
            height: 480,
            detents: [.large],
            dismissLabel: snapshot?.canGoBack == true ? L10n.attachmentArchiveBack : L10n.close,
            onDismiss: {
                if dialogsModel.attachmentPreview?.canGoBack == true {
                    dialogsModel.backInAttachmentArchive()
                } else {
                    dismiss()
                }
            }
        ) {
            if let snapshot {
                content(snapshot)
            } else {
                // Briefly nil mid-dismissal; render nothing.
                Color.clear
            }
        } actions: {
            if snapshot?.canSave == true {
                Button(L10n.attachmentArchiveSave, systemImage: "square.and.arrow.down") {
                    dialogsModel.saveAttachmentArchiveEntry()
                }
                .help(L10n.attachmentArchiveSave)
                .disabled(busy)
            }
            let showCopyAction =
                snapshot?.canCopy == true
                && (snapshot?.kind != AttachmentPreviewKindSnapshot.pem || textMode == 1)
            if showCopyAction {
                Button(L10n.copy, systemImage: "doc.on.doc") {
                    dialogsModel.copyAttachmentPreviewText()
                }
                .help(L10n.copy)
            }
        }
        .task(id: dialogsModel.attachmentPreview?.exportId) {
            if dialogsModel.attachmentPreview?.exportId != nil { dialogsModel.prepareAttachmentArchiveExport() }
        }
        .onChange(of: dialogsModel.attachmentPreview?.needsPassword) { _, needsPassword in
            if needsPassword != true { archivePassword = "" }
        }
        .onChange(of: dialogsModel.attachmentPreview?.jsonDocumentId) { _, document in
            if document != nil { textMode = 0 }
        }
        .onChange(of: dialogsModel.attachmentPreview?.kind) { _, _ in
            textMode = 0
        }
        .onChange(of: dialogsModel.attachmentPreview?.fileName) { _, _ in
            textMode = 0
        }
        #if os(iOS)
        .fileExporter(
            isPresented: Binding(get: { export != nil }, set: { _ in }),
            item: export,
            defaultFilename: export?.name,
            onCompletion: { result in
                guard let export else { return }
                switch result {
                case .success: dialogsModel.finishAttachmentArchiveExport(export, outcome: .saved)
                case .failure: dialogsModel.finishAttachmentArchiveExport(export, outcome: .failed)
                }
            },
            onCancellation: {
                guard let export else { return }
                dialogsModel.finishAttachmentArchiveExport(export, outcome: .cancelled)
            }
        )
        #endif
    }

    @ViewBuilder
    private func content(_ snapshot: AttachmentPreviewSnapshot) -> some View {
        VStack(alignment: .leading, spacing: 16) {
            if snapshot.busy {
                HStack {
                    ProgressView()
                    Button(L10n.cancel) { dialogsModel.cancelAttachmentArchiveOperation() }
                }
            }

            if snapshot.needsPassword {
                passwordPane(snapshot)
            } else {
                previewPane(snapshot)
            }
        }
        .padding(24)
    }

    @ViewBuilder
    private func previewPane(_ snapshot: AttachmentPreviewSnapshot) -> some View {
        VStack(alignment: .leading, spacing: 16) {
            if snapshot.kind == AttachmentPreviewKindSnapshot.json, snapshot.jsonTree != nil {
                Picker("", selection: $textMode) {
                    Text(L10n.attachmentPreviewActionSource).tag(1)
                    Text(L10n.attachmentPreviewActionTree).tag(0)
                }
                .pickerStyle(.segmented)
                .labelsHidden()
                .accessibilityLabel("\(L10n.attachmentPreviewActionSource) / \(L10n.attachmentPreviewActionTree)")
            } else if snapshot.kind == AttachmentPreviewKindSnapshot.markdown
                || snapshot.kind == AttachmentPreviewKindSnapshot.table
                || (isDetailsKind(snapshot.kind) && snapshot.text != nil)
            {
                Picker("", selection: $textMode) {
                    Text(L10n.fileActionPreviewTitle).tag(0)
                    Text(L10n.attachmentPreviewActionSource).tag(1)
                }
                .pickerStyle(.segmented)
                .labelsHidden()
                // The empty title + `.labelsHidden()` keeps the segmented layout but
                // leaves VoiceOver with no name for the control; describe that it
                // toggles the rendered preview vs. the raw source.
                .accessibilityLabel("\(L10n.fileActionPreviewTitle) / \(L10n.attachmentPreviewActionSource)")
            }

            Group {
                if snapshot.kind == AttachmentPreviewKindSnapshot.archive {
                    AttachmentArchiveView(
                        snapshot: snapshot,
                        savedScrollTarget: archiveScrollTargets[snapshot.archivePath],
                        onScroll: { target in
                            if let target { archiveScrollTargets[snapshot.archivePath] = target }
                        }
                    )
                    .id(snapshot.archivePath)
                } else if snapshot.kind == AttachmentPreviewKindSnapshot.loading {
                    loadingPane()
                } else if snapshot.kind == AttachmentPreviewKindSnapshot.image {
                    imagePane(snapshot)
                } else if snapshot.kind == AttachmentPreviewKindSnapshot.text {
                    textPane(snapshot)
                } else if snapshot.kind == AttachmentPreviewKindSnapshot.json {
                    AttachmentPreviewJsonView(
                        tree: snapshot.jsonTree,
                        errorMessage: snapshot.jsonErrorMessage,
                        showTree: textMode == 0,
                        copy: { dialogsModel.copyAttachmentPreviewJsonNode($0) }
                    ) {
                        textPane(snapshot)
                    }
                    .id(snapshot.jsonDocumentId)
                } else if snapshot.kind == AttachmentPreviewKindSnapshot.markdown {
                    markdownPane(snapshot)
                } else if snapshot.kind == AttachmentPreviewKindSnapshot.table {
                    tablePane(snapshot)
                } else if isDetailsKind(snapshot.kind) {
                    detailsPane(snapshot)
                } else {
                    errorPane(snapshot.errorMessage)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }

    @ViewBuilder
    private func passwordPane(_ snapshot: AttachmentPreviewSnapshot) -> some View {
        VStack(alignment: .leading, spacing: 16) {
            Text(L10n.attachmentArchivePassword).font(.headline)
            SecureField(L10n.password, text: $archivePassword)
                #if os(iOS)
            .textContentType(.password)
                #endif
                .focused($archivePasswordFocused)
                .onSubmit(submitArchivePassword)
            if snapshot.passwordIncorrect {
                Label(L10n.attachmentArchiveErrorPassword, systemImage: "exclamationmark.triangle")
                    .foregroundStyle(.red)
            }
            HStack {
                Spacer()
                Button(L10n.cancel, role: .cancel) {
                    archivePassword = ""
                    dialogsModel.cancelAttachmentArchiveOperation()
                }
                Button(L10n.confirm, action: submitArchivePassword)
                    .disabled(archivePassword.isEmpty)
                    .keyboardShortcut(.defaultAction)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .onAppear { archivePasswordFocused = true }
    }

    private func submitArchivePassword() {
        guard !archivePassword.isEmpty else { return }
        dialogsModel.submitAttachmentArchivePassword(archivePassword)
        archivePassword = ""
    }

    @ViewBuilder
    private func loadingPane() -> some View {
        AttachmentPreviewLoadingPane()
    }

    @ViewBuilder
    private func imagePane(_ snapshot: AttachmentPreviewSnapshot) -> some View {
        AttachmentPreviewImageView(
            // Data-to-NSData bridging can create a new object on every render;
            // the decode key compares its immutable bytes as well as identity.
            data: snapshot.imageData.map { $0 as NSData },
            decodeErrorMessage: snapshot.imageDecodeErrorMessage,
            accessibilityLabel: snapshot.fileName
        )
    }

    @ViewBuilder
    private func textPane(_ snapshot: AttachmentPreviewSnapshot) -> some View {
        ScrollView([.vertical, .horizontal]) {
            HighlightedTextView(
                text: snapshot.text ?? "",
                spans: snapshot.spans
            )
            .padding(12)
        }
        .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 8))
    }

    @ViewBuilder
    private func markdownPane(_ snapshot: AttachmentPreviewSnapshot) -> some View {
        if textMode == 0 {
            ScrollView {
                MarkdownTextView(text: snapshot.text ?? "")
                    .padding(12)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 8))
        } else {
            textPane(snapshot)
        }
    }

    @ViewBuilder
    private func tablePane(_ snapshot: AttachmentPreviewSnapshot) -> some View {
        if textMode == 0 {
            AttachmentPreviewTableView(
                rows: snapshot.tableRows,
                columnLengths: snapshot.tableColumnLengths
            )
            .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 8))
        } else {
            textPane(snapshot)
        }
    }

    /// GPG keys and PEM blocks show structured details, with an optional source.
    private func isDetailsKind(_ kind: AttachmentPreviewKindSnapshot) -> Bool {
        kind == AttachmentPreviewKindSnapshot.gpgKey || kind == AttachmentPreviewKindSnapshot.pem
    }

    @ViewBuilder
    private func detailsPane(_ snapshot: AttachmentPreviewSnapshot) -> some View {
        // Binary keys have no source to show.
        if textMode == 0 || snapshot.text == nil {
            // The structured details have no actions.
            DetailForm(items: snapshot.items, invoke: { _ in })
        } else {
            textPane(snapshot)
        }
    }

    @ViewBuilder
    private func errorPane(_ message: String?) -> some View {
        AttachmentPreviewErrorPane(message: message)
    }
}

private struct AttachmentPreviewTableView: View {
    /// The first row is the header. A row may have fewer cells than `columnLengths`.
    let rows: [[String]]
    let columnLengths: [KotlinInt]

    @ScaledMetric(relativeTo: .body) private var fontSize = PlatformFont.systemFontSize

    private static let cellPadding: CGFloat = 8

    var body: some View {
        let widths = columnWidths()
        let rowWidth = widths.reduce(0, +)
        ScrollView([.vertical, .horizontal]) {
            LazyVStack(alignment: .leading, spacing: 0, pinnedViews: [.sectionHeaders]) {
                Section {
                    ForEach(rows.indices.dropFirst(), id: \.self) { index in
                        if index > 1 {
                            Divider().frame(width: rowWidth)
                        }
                        row(rows[index], widths: widths)
                    }
                } header: {
                    VStack(alignment: .leading, spacing: 0) {
                        row(rows.first ?? [], widths: widths)
                            .bold()
                        Divider().frame(width: rowWidth)
                    }
                    .background(.bar)
                }
            }
        }
        .textSelection(.enabled)
    }

    private func row(_ cells: [String], widths: [CGFloat]) -> some View {
        HStack(spacing: 0) {
            ForEach(widths.indices, id: \.self) { index in
                Text(index < cells.count ? cells[index] : "")
                    .lineLimit(1)
                    .truncationMode(.tail)
                    .padding(.horizontal, Self.cellPadding)
                    .padding(.vertical, 6)
                    .frame(width: widths[index], alignment: .leading)
            }
        }
        .font(.system(size: fontSize, design: .monospaced))
    }

    /// Monospace glyphs share one width; the bold header's is the widest.
    private func columnWidths() -> [CGFloat] {
        let font = PlatformFont.monospacedSystemFont(ofSize: fontSize, weight: .bold)
        let charWidth = ("0" as NSString).size(withAttributes: [.font: font]).width
        return columnLengths.map { length in
            let chars = min(max(Int(truncating: length), 3), 40)
            return charWidth * CGFloat(chars) + Self.cellPadding * 2
        }
    }
}

private struct AttachmentPreviewLoadingPane: View {
    var body: some View {
        VStack(spacing: 12) {
            ProgressView()
            Text(L10n.loading)
                .font(.callout)
                .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

private struct AttachmentPreviewImageView: View {
    let data: NSData?
    let decodeErrorMessage: String?
    let accessibilityLabel: String

    @State private var decodedImage: DecodedImage?

    private var key: AttachmentImageDecodeKey {
        AttachmentImageDecodeKey(data: data, decodeErrorMessage: decodeErrorMessage)
    }

    var body: some View {
        Group {
            if let decodedImage, decodedImage.key == key {
                if let image = decodedImage.image {
                    #if os(iOS)
                    // Pinch / double-tap / pan, the Photos & QuickLook gesture set.
                    ZoomableImageView(image: image, accessibilityLabel: accessibilityLabel)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                    #else
                    // Pinch / scroll to magnify, drag to pan while zoomed, double-click to reset.
                    MacZoomableImageView(image: image, accessibilityLabel: accessibilityLabel)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                    #endif
                } else {
                    AttachmentPreviewErrorPane(message: decodeErrorMessage)
                }
            } else {
                AttachmentPreviewLoadingPane()
            }
        }
        .task(id: key) {
            await decodeImage(key: key, data: data)
        }
    }

    private func decodeImage(key: AttachmentImageDecodeKey, data: NSData?) async {
        do {
            try Task.checkCancellation()
            let image = data.flatMap { PlatformImage(data: $0 as Data) }
            try Task.checkCancellation()
            decodedImage = DecodedImage(key: key, image: image)
        } catch is CancellationError {
            // SwiftUI cancels this task when the view disappears or `key` changes.
        } catch {
            decodedImage = DecodedImage(key: key, image: nil)
        }
    }
}

private struct DecodedImage {
    let key: AttachmentImageDecodeKey
    let image: PlatformImage?
}

private struct AttachmentPreviewErrorPane: View {
    let message: String?

    var body: some View {
        VStack(spacing: 12) {
            Image(systemName: "exclamationmark.triangle")
                .font(.largeTitle)
                .foregroundStyle(.secondary)
            Text(message ?? L10n.errorFailedUnknown)
                .font(.callout)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

private struct HighlightedTextView: View {
    let text: String
    let spans: [AttachmentPreviewSpanSnapshot]

    @State private var highlightedText: HighlightedText?
    @ScaledMetric(relativeTo: .body) private var fontSize = PlatformFont.systemFontSize

    private var key: HighlightedTextKey {
        HighlightedTextKey(text: text, spans: spans, fontSize: fontSize)
    }

    var body: some View {
        Group {
            if let highlightedText, highlightedText.key == key {
                Text(highlightedText.value)
            } else {
                Text(text)
                    .font(.system(.body, design: .monospaced))
                    .foregroundStyle(.primary)
            }
        }
        .textSelection(.enabled)
        .frame(maxWidth: .infinity, alignment: .leading)
        .task(id: key) {
            await highlightText(key: key, text: text, spans: spans)
        }
    }

    private func highlightText(
        key: HighlightedTextKey,
        text: String,
        spans: [AttachmentPreviewSpanSnapshot]
    ) async {
        do {
            let attributedText = try makeAttributedText(text: text, spans: spans)
            try Task.checkCancellation()
            highlightedText = HighlightedText(key: key, value: attributedText)
        } catch is CancellationError {
            // SwiftUI cancels this task when the view disappears or `key` changes.
        } catch {
            highlightedText = HighlightedText(key: key, value: AttributedString(text))
        }
    }

    private func makeAttributedText(
        text: String,
        spans: [AttachmentPreviewSpanSnapshot]
    ) throws -> AttributedString {
        try Task.checkCancellation()
        let result = NSMutableAttributedString(string: text)
        let fullRange = NSRange(location: 0, length: result.length)
        result.addAttribute(
            .font,
            value: PlatformFont.monospacedSystemFont(ofSize: fontSize, weight: .regular),
            range: fullRange
        )
        result.addAttribute(.foregroundColor, value: PlatformColor.platformLabel, range: fullRange)

        for (index, span) in spans.enumerated() {
            if index.isMultiple(of: 64) {
                try Task.checkCancellation()
            }
            let location = Int(span.start)
            let length = Int(span.end) - location
            guard location >= 0, length > 0, location + length <= result.length else { continue }
            let range = NSRange(location: location, length: length)
            if span.colorArgb != 0 {
                result.addAttribute(.foregroundColor, value: platformColor(argb: span.colorArgb), range: range)
            }
            if span.bold {
                result.addAttribute(
                    .font,
                    value: PlatformFont.monospacedSystemFont(ofSize: fontSize, weight: .bold),
                    range: range
                )
            }
        }
        try Task.checkCancellation()
        return AttributedString(result)
    }

    private func platformColor(argb: Int64) -> PlatformColor {
        PlatformColor(
            red: CGFloat((argb >> 16) & 0xFF) / 255,
            green: CGFloat((argb >> 8) & 0xFF) / 255,
            blue: CGFloat(argb & 0xFF) / 255,
            alpha: CGFloat((argb >> 24) & 0xFF) / 255
        )
    }
}

private struct HighlightedText {
    let key: HighlightedTextKey
    let value: AttributedString
}

private struct HighlightedTextKey: Equatable {
    let text: String
    let spans: [HighlightedTextSpanKey]
    let fontSize: CGFloat

    init(text: String, spans: [AttachmentPreviewSpanSnapshot], fontSize: CGFloat) {
        self.text = text
        self.spans = spans.map { HighlightedTextSpanKey(span: $0) }
        self.fontSize = fontSize
    }
}

private struct HighlightedTextSpanKey: Equatable {
    let start: Int32
    let end: Int32
    let colorArgb: Int64
    let bold: Bool

    init(span: AttachmentPreviewSpanSnapshot) {
        self.start = span.start
        self.end = span.end
        self.colorArgb = span.colorArgb
        self.bold = span.bold
    }
}

#if os(iOS)
private struct ZoomableImageView: UIViewRepresentable {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let image: UIImage
    let accessibilityLabel: String

    func makeUIView(context: Context) -> AttachmentImageScrollView {
        let scrollView = AttachmentImageScrollView()
        scrollView.delegate = context.coordinator
        scrollView.minimumZoomScale = 1
        scrollView.maximumZoomScale = 6
        scrollView.bouncesZoom = true
        scrollView.showsVerticalScrollIndicator = false
        scrollView.showsHorizontalScrollIndicator = false
        scrollView.backgroundColor = .clear

        let imageView = UIImageView(image: image)
        imageView.contentMode = .scaleAspectFit
        imageView.isUserInteractionEnabled = true
        imageView.isAccessibilityElement = true
        imageView.accessibilityLabel = accessibilityLabel
        scrollView.addSubview(imageView)
        scrollView.imageView = imageView
        context.coordinator.imageView = imageView
        context.coordinator.reduceMotion = reduceMotion

        let doubleTap = UITapGestureRecognizer(
            target: context.coordinator,
            action: #selector(Coordinator.handleDoubleTap(_:))
        )
        doubleTap.numberOfTapsRequired = 2
        scrollView.addGestureRecognizer(doubleTap)

        return scrollView
    }

    func updateUIView(_ scrollView: AttachmentImageScrollView, context: Context) {
        context.coordinator.reduceMotion = reduceMotion
        let imageView = context.coordinator.imageView
        imageView?.accessibilityLabel = accessibilityLabel
        if imageView?.image !== image {
            scrollView.setZoomScale(scrollView.minimumZoomScale, animated: false)
            imageView?.image = image
        }
        scrollView.setNeedsLayout()
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    final class Coordinator: NSObject, UIScrollViewDelegate {
        var imageView: UIImageView?
        var reduceMotion = false

        func viewForZooming(in scrollView: UIScrollView) -> UIView? { imageView }

        // Keep the image centred when it's smaller than the viewport.
        func scrollViewDidZoom(_ scrollView: UIScrollView) {
            guard let imageView else { return }
            let offsetX = max((scrollView.bounds.width - scrollView.contentSize.width) * 0.5, 0)
            let offsetY = max((scrollView.bounds.height - scrollView.contentSize.height) * 0.5, 0)
            imageView.center = CGPoint(
                x: scrollView.contentSize.width * 0.5 + offsetX,
                y: scrollView.contentSize.height * 0.5 + offsetY
            )
        }

        @objc func handleDoubleTap(_ gesture: UITapGestureRecognizer) {
            guard let scrollView = gesture.view as? UIScrollView else { return }
            if scrollView.zoomScale > scrollView.minimumZoomScale {
                scrollView.setZoomScale(scrollView.minimumZoomScale, animated: !reduceMotion)
            } else {
                let point = gesture.location(in: imageView)
                let size = CGSize(
                    width: scrollView.bounds.width / 3,
                    height: scrollView.bounds.height / 3
                )
                let rect = CGRect(
                    origin: CGPoint(x: point.x - size.width / 2, y: point.y - size.height / 2),
                    size: size
                )
                scrollView.zoom(to: rect, animated: !reduceMotion)
            }
        }
    }
}
#endif

#if os(macOS)
private struct MacZoomableImageView: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let image: NSImage
    let accessibilityLabel: String

    @State private var scale: CGFloat = 1
    @State private var lastScale: CGFloat = 1
    @State private var offset: CGSize = .zero
    @State private var lastOffset: CGSize = .zero

    private let minScale: CGFloat = 1
    private let maxScale: CGFloat = 6

    var body: some View {
        let magnify = MagnificationGesture()
            .onChanged { value in
                scale = clampedScale(lastScale * value)
            }
            .onEnded { _ in
                lastScale = scale
                if scale <= minScale { resetPan() }
            }

        let pan = DragGesture()
            .onChanged { value in
                guard scale > minScale else { return }
                offset = CGSize(
                    width: lastOffset.width + value.translation.width,
                    height: lastOffset.height + value.translation.height
                )
            }
            .onEnded { _ in
                lastOffset = offset
            }

        return Image(platform: image)
            .resizable()
            .scaledToFit()
            .accessibilityLabel(accessibilityLabel)
            .scaleEffect(scale)
            .offset(offset)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .contentShape(Rectangle())
            // Pan is guarded internally (only moves while zoomed in), so it can be
            // attached unconditionally alongside the magnify gesture.
            .simultaneousGesture(pan)
            .gesture(magnify)
            .onTapGesture(count: 2) {
                withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.2)) {
                    if scale > minScale {
                        scale = minScale
                        lastScale = minScale
                        resetPan()
                    } else {
                        scale = 2
                        lastScale = 2
                    }
                }
            }
            .clipped()
    }

    private func clampedScale(_ value: CGFloat) -> CGFloat {
        min(max(value, minScale), maxScale)
    }

    private func resetPan() {
        offset = .zero
        lastOffset = .zero
    }
}
#endif
