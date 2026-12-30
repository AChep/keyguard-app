#if os(iOS)
import SwiftUI
import XCTest
@testable import KeyguardUI

@MainActor
final class WizardLayoutTests: XCTestCase {
    func testReviewPairsStayInColumnsInNarrowFormsAndGrowWithDynamicType() {
        let row = WizardSummaryRow(title: L10n.items, value: "128", systemImage: "list.bullet")
        let wide = measure(row, width: 480)
        let narrow = measure(row, width: 260)
        XCTAssertEqual(narrow.height, wide.height, accuracy: 1)
        for direction in [LayoutDirection.leftToRight, .rightToLeft] {
            let large = measure(row, width: 260, type: .accessibility2, direction: direction)
            XCTAssertGreaterThan(large.height, narrow.height)
            XCTAssertLessThanOrEqual(large.width, 260)
        }
    }

    func testChoiceAndSummaryKeepLongTextInTheForm() {
        let content = VStack {
            WizardChoiceRow(
                title: L10n.prefItemAutomaticBackupsS3Title, systemImage: "shippingbox", selected: true
            ) {}
            WizardSummaryRow(
                title: L10n.prefItemAutomaticBackupsPasswordTitle,
                value: L10n.prefItemAutomaticBackupsPasswordNotSet, systemImage: "exclamationmark.triangle",
                warning: true)
        }
        let normal = measure(content, width: 260)
        let large = measure(content, width: 260, type: .accessibility2, direction: .rightToLeft)
        XCTAssertGreaterThan(large.height, normal.height)
        XCTAssertLessThanOrEqual(large.width, 260)
    }

    func testPrimaryActionIsLegibleAndTappableInBothStates() {
        for disabled in [true, false] {
            for type in [DynamicTypeSize.large, .accessibility2] {
                let button = WizardPrimaryButton(action: {}) { Text(L10n.prefItemAutomaticBackupsEnableButton) }
                    .disabled(disabled)
                let size = measure(button, width: 288, type: type)
                XCTAssertEqual(size.width, 288, accuracy: 1)
                XCTAssertGreaterThanOrEqual(size.height, 44)
                XCTAssertLessThan(size.height, 160)
            }
        }
    }

    func testValidationErrorWrapsAtAccessibilitySizes() {
        for message in [
            L10n.prefItemAutomaticBackupsWizardPasswordMismatchError,
            L10n.prefItemAutomaticBackupsWizardInvalidUrlError,
            L10n.errorS3BucketInvalid,
        ] {
            let error = WizardErrorLabel(message: message)
            let normal = measure(error, width: 240)
            for direction in [LayoutDirection.leftToRight, .rightToLeft] {
                let large = measure(error, width: 240, type: .accessibility2, direction: direction)
                XCTAssertLessThanOrEqual(large.width, 240, message)
                XCTAssertGreaterThan(large.height, normal.height, message)
            }
        }
    }

    func testFooterFitsNarrowWindowsCapsWideActionsAndCanBeHidden() {
        for (width, visible, expected) in [(320, true, 288), (768, true, 448), (320, false, 0)] {
            var measured: CGFloat = 0
            let content = Color.clear.wizardFooter(isVisible: visible) {
                Color.clear
                    .frame(height: 44)
                    .onGeometryChange(for: CGFloat.self) {
                        $0.size.width
                    } action: {
                        measured = $0
                    }
            }
            let host = UIHostingController(rootView: content)
            let window = UIWindow(frame: CGRect(x: 0, y: 0, width: CGFloat(width), height: 600))
            window.rootViewController = host
            window.isHidden = false
            defer { window.isHidden = true }
            host.view.frame = window.bounds
            host.view.layoutIfNeeded()
            XCTAssertEqual(measured, CGFloat(expected), accuracy: 1)
        }
    }

    private func measure(
        _ view: some View, width: CGFloat, type: DynamicTypeSize = .large, direction: LayoutDirection = .leftToRight
    ) -> CGSize {
        let root = view.environment(\.layoutDirection, direction).environment(\.dynamicTypeSize, type)
        return UIHostingController(rootView: root).sizeThatFits(in: CGSize(width: width, height: 1400))
    }
}
#endif
