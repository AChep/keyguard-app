import CoreTransferable
import SwiftUI
import UniformTypeIdentifiers
#if os(macOS)
import Vision
#endif
import XCTest
@testable import KeyguardUI

final class ItemReceivePresentationTests: XCTestCase {
    @MainActor
    func testClearingDismissesTheExporterAndFocusLossInvalidatesEditorReveals() {
        let receiver = ItemReceivePresentation()
        let revealedAt = receiver.maskGeneration
        receiver.export = ReceivedFileExport(name: "test.bin") {
            XCTFail("Unexpected file read")
            return nil
        }
        receiver.mask()
        XCTAssertNotEqual(receiver.maskGeneration, revealedAt)
        XCTAssertNotNil(receiver.export)
        receiver.retireResult()
        XCTAssertNil(receiver.export)
        receiver.export = ReceivedFileExport(name: "second.bin") { nil }
        receiver.close()
        XCTAssertNil(receiver.export)
    }

    @MainActor
    func testClosingReceiverRetiresTheCoveredEditorExactlyOnce() {
        let receiver = ItemReceivePresentation()
        let model = AddFormModel(coreProvider: { fatalError("Unexpected vault access") })
        var cancellations = 0
        receiver.addForm.start { model }
        model.startAddFormObservation { _, _ in BridgeObservation { cancellations += 1 } }
        XCTAssertTrue(model.isAddFormActive)
        receiver.close()
        receiver.close()
        XCTAssertFalse(model.isAddFormActive)
        XCTAssertNil(receiver.addForm.model)
        XCTAssertNil(receiver.snapshot)
        XCTAssertEqual(cancellations, 1)
    }

    @MainActor
    func testLargeNoteBlocksPreserveCharactersAndLineBreaks() {
        XCTAssertFalse(ReceivedValue.needsBlocks(String(repeating: "a", count: 2_000)))
        XCTAssertTrue(ReceivedValue.needsBlocks(String(repeating: "a", count: 256 * 1024)))
        XCTAssertTrue(ReceivedValue.needsBlocks(String(repeating: "a\n", count: 1_000)))
        let lines = String(repeating: "أب 👩🏽‍💻 e\u{301}\r\n\n", count: 200)
        for value in [lines, String(repeating: "👩🏽‍💻", count: 2_000), String(repeating: "x", count: 256 * 1024)] {
            let blocks = ReceivedValue.blocks(value)
            XCTAssertGreaterThan(blocks.count, 1)
            XCTAssertTrue(blocks.allSatisfy { !$0.isEmpty && $0.count <= 256 })
            XCTAssertEqual(blocks.joined(), value)
        }
    }

    @MainActor
    func testCollapsedFieldDoesNotReadItsFullName() {
        let content = ShareFieldRow(
            index: 1, preview: "مثال…",
            name: {
                XCTFail("A collapsed field should only display its preview")
                return ""
            }
        ) { label in
            Text(verbatim: label)
        }
        .environment(\.dynamicTypeSize, .accessibility2)
        .environment(\.layoutDirection, .rightToLeft)
        .frame(width: 240)
        #if os(iOS)
        let measured = UIHostingController(rootView: content).sizeThatFits(in: CGSize(width: 240, height: 1_200))
        #else
        let measured = NSHostingView(rootView: content).fittingSize
        #endif
        XCTAssertGreaterThan(measured.height, 0)
    }

    @MainActor
    func testLongValuesLeaveRoomForTheHideAndCopyButtons() {
        for value in [String(repeating: "x", count: 2_000), String(repeating: "Long line of text\n", count: 2_000)] {
            for size in [DynamicTypeSize.large, .accessibility2] {
                let content = ReceivedValue(value: value)
                    .environment(\.dynamicTypeSize, size)
                    .environment(\.layoutDirection, .rightToLeft)
                    .frame(width: 200)
                #if os(iOS)
                let measured = UIHostingController(rootView: content).sizeThatFits(
                    in: CGSize(width: 200, height: 1_200))
                #else
                let measured = NSHostingView(rootView: content).fittingSize
                #endif
                XCTAssertGreaterThan(measured.height, 50)
                XCTAssertLessThanOrEqual(measured.height, 240)
            }
        }
    }

    #if os(macOS)
    func testInvitationSurvivesNativeQRRendering() throws {
        let key = Data(repeating: 1, count: 32).base64EncodedString()
        let secret = Data(repeating: 2, count: 32).base64EncodedString()
        let invitation = "KGS1:W1:1900000120000:\(key):\(secret)"
        let image = try XCTUnwrap(BarcodeRenderer.image(data: invitation, format: "QR_CODE", displayScale: 2))
        let request = VNDetectBarcodesRequest()
        request.symbologies = [.qr]
        try VNImageRequestHandler(cgImage: image).perform([request])
        XCTAssertEqual(request.results?.compactMap(\.payloadStringValue), [invitation])
    }
    #endif

    @MainActor
    func testCodeAcceptsOnlySixAsciiDigits() {
        XCTAssertTrue(ReceiveVerification.accepts("003201"))
        for code in ["", "12345", "1234567", "a23456", "123 56", "１２３４５６", "١٢٣٤٥٦"] {
            XCTAssertFalse(ReceiveVerification.accepts(code))
        }
    }

    @MainActor
    func testFileExportReadsOnlyOnDemandAndRejectsALateSave() async throws {
        guard #available(macOS 15.2, *) else { throw XCTSkip("Requires Transferable.exported(as:)") }
        let source = FileSource()
        let export = ReceivedFileExport(name: "test.bin") { source.read() }
        XCTAssertEqual(export.suggestedFilename, "test.bin")
        XCTAssertEqual(source.reads, 0)
        let exported = try await export.exported(as: .data)
        XCTAssertEqual(exported, Data([0, 1, 255]))
        XCTAssertEqual(source.reads, 1)
        source.bytes = nil
        do {
            _ = try await export.exported(as: .data)
            XCTFail("A cleared selection must not export any data")
        } catch {
            XCTAssertEqual(source.reads, 2)
        }
    }

    @MainActor
    private final class FileSource {
        var bytes: Data? = Data([0, 1, 255])
        var reads = 0

        func read() -> Data? {
            reads += 1
            return bytes
        }
    }

    #if os(iOS)
    @MainActor
    func testReviewActionsFitWithAndWithoutWriteAccess() {
        let proposal = CGSize(width: 320, height: 620)
        for size in [DynamicTypeSize.large, .accessibility2] {
            for canSave in [true, false] {
                let footer = ReceiveResultActions(canSave: canSave, clear: {}, review: {})
                    .environment(\.dynamicTypeSize, size)
                    .environment(\.layoutDirection, .rightToLeft)
                let measured = UIHostingController(rootView: footer).sizeThatFits(in: proposal)
                XCTAssertLessThanOrEqual(measured.width, proposal.width)
                XCTAssertLessThan(measured.height, proposal.height / 2)
            }
        }
    }

    @MainActor
    func testInvitationAndVerificationFitNarrowWindows() {
        let proposal = CGSize(width: 320, height: 620)
        for size in [DynamicTypeSize.large, .accessibility2] {
            let views = [
                AnyView(ReceiveInvitation(invitation: "test invitation", seconds: 119)),
                AnyView(ReceiveVerification(seconds: 91) { _ in }),
            ]
            for view in views {
                let content = view.environment(\.dynamicTypeSize, size).environment(\.layoutDirection, .rightToLeft)
                let measured = UIHostingController(rootView: content).sizeThatFits(in: proposal)
                XCTAssertLessThanOrEqual(measured.width, proposal.width)
                XCTAssertGreaterThan(measured.height, 100)
            }
        }
    }
    #endif
}
