import Foundation
import SwiftUI
import KeyguardShared
import XCTest
@testable import KeyguardUI

final class AddFormPresentationTests: XCTestCase {
    func testSharedTextPurposesSelectNativeInputHints() {
        XCTAssertEqual(AddFieldInputHint(purpose: .text), .plain)
        XCTAssertEqual(AddFieldInputHint(purpose: .code), .code)
        XCTAssertEqual(AddFieldInputHint(purpose: .digits), .digits)
        XCTAssertEqual(AddFieldInputHint(purpose: .email), .email)
        XCTAssertEqual(AddFieldInputHint(purpose: .phone), .phone)
        XCTAssertEqual(AddFieldInputHint(purpose: .cardNumber), .cardNumber)
    }

    @MainActor
    func testTwoEditorsKeepTheirSnapshotsCompletionAndPickersIndependent() async throws {
        let first = AddFormPresentation()
        let second = AddFormPresentation()
        let a = AddFormProbe()
        let b = AddFormProbe()
        first.start(makeModel: a.makeModel)
        second.start(makeModel: b.makeModel)
        let firstModel = try XCTUnwrap(first.model)
        let secondModel = try XCTUnwrap(second.model)
        firstModel.startAddFormObservation(observe: a.observe)
        secondModel.startAddFormObservation(observe: b.observe)
        a.publish(snapshot("Vault item"))
        b.publish(snapshot("Send"))
        var cancelledPickers: [String] = []
        firstModel.filePicker.enqueue(picker("vault", cancelled: { cancelledPickers.append($0) }))
        secondModel.filePicker.enqueue(picker("send", cancelled: { cancelledPickers.append($0) }))
        try await settle()
        XCTAssertEqual(firstModel.addForm.title, "Vault item")
        XCTAssertEqual(secondModel.addForm.title, "Send")
        a.complete()
        try await settle()
        XCTAssertTrue(firstModel.addFormDidSave)
        XCTAssertFalse(secondModel.addFormDidSave)
        XCTAssertEqual(cancelledPickers, ["vault"])
        XCTAssertEqual(secondModel.filePicker.pendingFilePicker?.requestId, "send")
        first.close()
        first.close()
        XCTAssertEqual(a.cancellations, 1)
        XCTAssertEqual(b.cancellations, 0)
        XCTAssertTrue(secondModel.isAddFormActive)
        XCTAssertEqual(secondModel.addForm.title, "Send")
        second.close()
        XCTAssertEqual(b.cancellations, 1)
        XCTAssertEqual(cancelledPickers, ["vault", "send"])
    }

    @MainActor
    func testReappearingUnderChildSheetKeepsTheDraftAndProducer() throws {
        let presentation = AddFormPresentation()
        let probe = AddFormProbe()
        presentation.start(makeModel: probe.makeModel)
        let model = try XCTUnwrap(presentation.model)
        model.startAddFormObservation(observe: probe.observe)
        presentation.start {
            XCTFail("A child sheet must not replace its editor"); return probe.makeModel()
        }
        XCTAssertTrue(presentation.model === model)
        XCTAssertEqual(probe.cancellations, 0)
        presentation.close()
        XCTAssertEqual(probe.cancellations, 1)
    }

    @MainActor
    func testQueuedSnapshotAndCompletionCannotReachReopenedEditor() async throws {
        let presentation = AddFormPresentation()
        let old = AddFormProbe()
        presentation.start(makeModel: old.makeModel)
        let oldModel = try XCTUnwrap(presentation.model)
        oldModel.startAddFormObservation(observe: old.observe)
        old.publish(snapshot("Old draft"))
        old.complete()
        presentation.close()
        let replacement = AddFormProbe()
        presentation.start(makeModel: replacement.makeModel)
        let newModel = try XCTUnwrap(presentation.model)
        newModel.startAddFormObservation(observe: replacement.observe)
        replacement.publish(snapshot("New draft"))
        try await settle()
        old.publish(snapshot("Late old draft"))
        old.complete()
        try await settle()
        XCTAssertFalse(oldModel.addForm.loaded)
        XCTAssertFalse(oldModel.addFormDidSave)
        XCTAssertEqual(newModel.addForm.title, "New draft")
        XCTAssertFalse(newModel.addFormDidSave)
        XCTAssertEqual(old.cancellations, 1)
        XCTAssertEqual(replacement.cancellations, 0)
        presentation.close()
    }

    func testDeletedItemOffersSaveAsNew() {
        func title(reviewToken: String? = nil, saveAgain: Bool = false) -> String {
            EditorStateSnapshot(
                dirty: true, saving: false, validationId: nil, validationErrors: [],
                restoredDraft: nil, confirmingReset: false, discardingDraft: false,
                exitId: nil, reviewToken: reviewToken, unavailable: false, canSaveAsNew: true, canRetry: false,
                reviewId: nil, reviewCount: 0, reviewRowIds: [], reviewItems: [], applyToken: nil,
                saveAgain: saveAgain, alreadyCurrent: false, favorite: nil
            ).primaryActionTitle
        }
        XCTAssertEqual(title(), L10n.editorSaveAsNew)
        XCTAssertEqual(title(saveAgain: true), L10n.editorSaveAsNew)
        // A review comes before any save.
        XCTAssertEqual(title(reviewToken: "v2", saveAgain: true), L10n.editorReview)
    }

    @MainActor
    func testReviewFollowsLiveSelectionsAndClearsOnLock() async throws {
        let probe = AddFormProbe()
        let model = probe.makeModel()
        model.startAddFormObservation(observe: probe.observe)
        func review(selected: Bool) -> EditorStateSnapshot {
            let item = EditorReviewItemSnapshot(
                id: "title", label: "Name", mine: "Draft", saved: "Stored",
                canKeep: true, mineSelected: selected, savedSelected: false, changed: false, explanation: nil
            )
            return EditorStateSnapshot(
                dirty: true, saving: false, validationId: nil, validationErrors: [],
                restoredDraft: EditorRestoredDraftSnapshot(
                    updatedAtMillis: 1234, reselectFiles: false, canDiscard: true
                ),
                confirmingReset: false, discardingDraft: false,
                exitId: nil, reviewToken: "v2", unavailable: false, canSaveAsNew: false,
                canRetry: false, reviewId: "sheet",
                reviewCount: 1, reviewRowIds: ["title"], reviewItems: [item],
                applyToken: selected ? "selection" : nil,
                saveAgain: false, alreadyCurrent: false, favorite: nil
            )
        }
        probe.publish(snapshot("Editor", editor: review(selected: false)))
        try await settle()
        XCTAssertEqual(model.addForm.editor?.primaryActionTitle, L10n.editorReview)
        XCTAssertEqual(model.addForm.editor?.restoredDraft?.updatedAtMillis, 1234)
        XCTAssertNil(model.addForm.editor?.applyToken)
        let sheet = EditorReviewSheet(id: "sheet").environment(model).dynamicTypeSize(.accessibility1)
        #if os(macOS)
        let host = NSHostingView(rootView: sheet)
        host.frame = NSRect(x: 0, y: 0, width: 520, height: 500)
        host.layoutSubtreeIfNeeded()
        XCTAssertGreaterThan(host.fittingSize.height, 0)
        #else
        let host = UIHostingController(rootView: sheet)
        host.view.frame = CGRect(x: 0, y: 0, width: 390, height: 640)
        host.view.layoutIfNeeded()
        XCTAssertGreaterThan(host.sizeThatFits(in: host.view.bounds.size).height, 0)
        #endif
        probe.publish(snapshot("Editor", editor: review(selected: true)))
        try await settle()
        XCTAssertEqual(model.addForm.editor?.applyToken, "selection")
        XCTAssertEqual(model.addForm.editor?.reviewItems.first?.mineSelected, true)
        model.stopAddFormObservation()
        probe.publish(snapshot("Editor", editor: review(selected: true)))
        try await settle()
        XCTAssertNil(model.addForm.editor)
    }

    private func snapshot(_ title: String, editor: EditorStateSnapshot? = nil) -> AddItemFormSnapshot {
        AddItemFormSnapshot(
            loaded: true, title: title, canSave: true, editor: editor, ownership: nil, merge: nil, iconPicker: nil,
            items: [], actions: [], fileDropText: nil
        )
    }

    private func picker(_ id: String, cancelled: @escaping (String) -> Void) -> PendingFilePicker {
        PendingFilePicker(
            requestId: id, kind: .openDocument, mimeTypes: [], persistent: false,
            resolve: { _, _, _, _, _ in XCTFail("Dismissed picker must not resolve") }, cancel: cancelled
        )
    }

    private func settle() async throws { try await Task.sleep(for: .milliseconds(20)) }
}

@MainActor
private final class AddFormProbe {
    var publish: (AddItemFormSnapshot) -> Void = { _ in }
    var complete: () -> Void = {}
    var cancellations = 0

    func makeModel() -> AddFormModel {
        AddFormModel(coreProvider: { fatalError("Form tests must not access the user's vault") })
    }

    func observe(
        onChange: @escaping (AddItemFormSnapshot) -> Void,
        onClose: @escaping () -> Void
    ) -> BridgeObservation {
        publish = onChange
        complete = onClose
        return BridgeObservation(cancel: { [weak self] in self?.cancellations += 1 })
    }
}
