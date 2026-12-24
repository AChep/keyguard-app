#if os(iOS)
import SwiftUI
import XCTest
@testable import KeyguardUI

@MainActor
final class VaultSharePresentationTests: XCTestCase {
    func testBrowserGuideAndReviewActionsFitNarrowWindows() {
        for size in [DynamicTypeSize.large, .accessibility2] {
            for scanned in [false, true] {
                let guide = PhoneShareIntro(scanned: scanned, scan: {})
                    .environment(\.dynamicTypeSize, size)
                    .environment(\.layoutDirection, .rightToLeft)
                let proposal = CGSize(width: 320, height: 620)
                let measured = UIHostingController(rootView: guide).sizeThatFits(in: proposal)
                XCTAssertLessThanOrEqual(measured.width, proposal.width)
                XCTAssertGreaterThan(measured.height, 100)
            }
            let actions = PhoneReviewActions(
                compact: size.isAccessibilitySize, count: 2, approve: L10n.phoneShareApproveButton,
                onApprove: nil, onDecline: {}
            )
            .environment(\.dynamicTypeSize, size)
            .environment(\.layoutDirection, .rightToLeft)
            let bounds = CGSize(width: 288, height: 1200)
            let controls = UIHostingController(rootView: actions).sizeThatFits(in: bounds)
            XCTAssertLessThanOrEqual(controls.width, bounds.width)
            XCTAssertGreaterThan(controls.height, 80)
            XCTAssertLessThan(controls.height, 320)
        }
    }

    func testVerificationAllowsTheSystemPromptButNeverBackgrounding() {
        XCTAssertFalse(ScenePhase.inactive.endsVaultShare(verifying: true))
        XCTAssertTrue(ScenePhase.inactive.endsVaultShare(verifying: false))
        for verifying in [false, true] {
            XCTAssertTrue(ScenePhase.background.endsVaultShare(verifying: verifying))
            XCTAssertFalse(ScenePhase.active.endsVaultShare(verifying: verifying))
        }
    }

    func testReceiptWrapsAtAccessibilitySizes() {
        let receipt = WebReceiptDetails(fields: 512, files: 5, size: "10.0 MiB")
            .environment(\.dynamicTypeSize, .accessibility2)
            .environment(\.layoutDirection, .rightToLeft)
        let size = UIHostingController(rootView: receipt).sizeThatFits(in: CGSize(width: 288, height: 1200))
        XCTAssertLessThanOrEqual(size.width, 288)
        XCTAssertGreaterThan(size.height, 60)
    }

    func testGuideAndReviewFooterFitNarrowWindows() {
        for size in [DynamicTypeSize.large, .accessibility2] {
            let guide = VaultScanGuide(actions: ["PASSKEY", "BROWSER", "WEB", "PAIR", "AUTHENTICATOR", "MIGRATION"])
                .environment(\.dynamicTypeSize, size)
                .environment(\.layoutDirection, .rightToLeft)
            let footer = VStack {
                WebReviewWarning(compact: size.isAccessibilitySize)
                ShareButton(title: L10n.webShareSendButton) {}
            }
            .environment(\.dynamicTypeSize, size)
            let bounds = CGSize(width: 288, height: 2400)
            let grid = UIHostingController(rootView: guide).sizeThatFits(in: bounds)
            let controls = UIHostingController(rootView: footer).sizeThatFits(in: bounds)
            XCTAssertLessThanOrEqual(grid.width, bounds.width)
            XCTAssertGreaterThan(grid.height, 100)
            XCTAssertLessThanOrEqual(controls.width, bounds.width)
            XCTAssertGreaterThan(controls.height, 50)
            XCTAssertLessThan(controls.height, 400)
        }
    }

    func testWizardClockAndStepTitleAdaptToCompactAndAccessibleLayouts() {
        func measure(_ type: DynamicTypeSize, _ direction: LayoutDirection) -> CGSize {
            let header = VStack(alignment: .leading, spacing: 16) {
                WizardProgress(step: 2, stepCount: 3) { ShareCountdown(seconds: 179) }
                WizardStepTitle(title: L10n.webShareSelectTitle, subtitle: "", systemImage: "checklist")
            }
            .environment(\.dynamicTypeSize, type)
            .environment(\.layoutDirection, direction)
            let host = UIHostingController(rootView: header)
            return host.sizeThatFits(in: CGSize(width: 280, height: 800))
        }
        let standard = measure(.large, .leftToRight)
        let accessible = measure(.accessibility2, .rightToLeft)
        XCTAssertGreaterThan(standard.height, 0)
        XCTAssertLessThanOrEqual(standard.width, 280)
        XCTAssertGreaterThan(accessible.height, standard.height)
        XCTAssertLessThanOrEqual(accessible.width, 280)
    }

    func testSharingCodeFitsCompactWidthsAndDoesNotRollThroughOtherDigits() async throws {
        let code = KeyguardPairingSasDigits(sas: "025816", animate: false)
            .environment(\.dynamicTypeSize, .accessibility2)
            .environment(\.layoutDirection, .leftToRight)
        let host = UIHostingController(rootView: code)
        let size = CGSize(width: 280, height: 80)
        let window = UIWindow(frame: CGRect(origin: .zero, size: size))
        window.rootViewController = host
        window.isHidden = false
        defer { window.isHidden = true }
        host.view.frame = window.bounds
        host.view.layoutIfNeeded()
        let measured = host.sizeThatFits(in: size)
        XCTAssertGreaterThan(measured.height, 0)
        XCTAssertLessThanOrEqual(measured.width, size.width)

        let renderer = UIGraphicsImageRenderer(size: size)
        func snapshot() -> UIImage {
            host.view.layoutIfNeeded()
            return renderer.image { context in host.view.layer.render(in: context.cgContext) }
        }
        let first = snapshot()
        try await Task.sleep(for: .milliseconds(350))
        XCTAssertEqual(try XCTUnwrap(first.pngData()), try XCTUnwrap(snapshot().pngData()))
        let attachment = XCTAttachment(image: first)
        attachment.name = "Compact verification code"
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
#endif
