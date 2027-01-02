import KeyguardShared
import XCTest
@testable import KeyguardUI

final class SyncStatusTextTests: XCTestCase {
    func testWaitingCountsAccountsInTheHeaderAndVisibleItemsInTheRow() {
        let status = snapshot(waiting: 1)
        XCTAssertFalse(status.upToDate)
        XCTAssertEqual(SyncStatusText.title(status), L10n.nativeWaitingHeadline)
        XCTAssertEqual(SyncStatusText.subtitle(status), L10n.nativeWaitingAccountsPlural(1))
        XCTAssertEqual(SyncStatusText.subtitle(account(items: 2)), L10n.nativeWaitingCountPlural(2))
        XCTAssertEqual(SyncStatusText.subtitle(account(items: 0)), L10n.nativeWaitingOther)
    }

    func testUnknownChangesCannotShowSuccessAndOtherSyncProblemsTakePriority() {
        XCTAssertEqual(SyncStatusText.title(snapshot(checking: true)), L10n.nativeWaitingChecking)
        XCTAssertEqual(SyncStatusText.title(snapshot(unavailable: true)), L10n.nativeWaitingFailed)
        XCTAssertEqual(SyncStatusText.subtitle(snapshot(unavailable: true)), L10n.nativeWaitingFailedText)
        XCTAssertEqual(SyncStatusText.title(snapshot(waiting: 1, failed: true)), L10n.syncstatusStatusFailed)
        XCTAssertEqual(SyncStatusText.title(snapshot(waiting: 1, syncing: true)), L10n.syncstatusStatusSyncing)
        XCTAssertTrue(snapshot().upToDate)
        XCTAssertEqual(SyncStatusText.title(snapshot()), L10n.syncstatusStatusUpToDate)
    }

    func testDeviceWarningShowsCountWithoutHidingMissingItemsOrFailures() {
        let status = snapshot(affected: 2)
        XCTAssertFalse(status.upToDate)
        XCTAssertEqual(SyncStatusText.title(status), L10n.syncstatusNeedsAttention)
        XCTAssertEqual(SyncStatusText.subtitle(status), L10n.nativeDevicesCountPlural(2))
        let row = account(items: 0, affected: 1)
        XCTAssertEqual(SyncStatusText.subtitle(row), L10n.nativeSyncDevicesAttentionPlural(1))
        XCTAssertEqual(SyncStatusText.title(snapshot(waiting: 1, affected: 1)), L10n.nativeWaitingHeadline)
        XCTAssertEqual(SyncStatusText.title(snapshot(affected: 1, failed: true)), L10n.syncstatusStatusFailed)
    }

    private func account(items: Int32, affected: Int32 = 0) -> SyncStatusAccountSnapshot {
        let statuses = SyncStatusAccountSnapshot.companion
        return SyncStatusAccountSnapshot(
            id: "a",
            title: "Family",
            host: "Keyguard",
            local: false,
            status: affected > 0 ? statuses.STATUS_DEVICE_ATTENTION : statuses.STATUS_WAITING,
            lastSyncTimestampMs: nil,
            waitingItemCount: items,
            affectedDeviceCount: affected
        )
    }

    private func snapshot(
        waiting: Int32 = 0,
        affected: Int32 = 0,
        checking: Bool = false,
        unavailable: Bool = false,
        failed: Bool = false,
        syncing: Bool = false
    ) -> SyncStatusSnapshot {
        SyncStatusSnapshot(
            loaded: true,
            syncing: syncing,
            failed: failed,
            errorCount: failed ? 1 : 0,
            pendingCount: 0,
            pendingTotal: 0,
            canSyncAll: true,
            manualSyncAccountIds: [],
            syncingAccountCount: syncing ? 1 : 0,
            lastSyncTimestampMs: nil,
            issues: [],
            accounts: waiting > 0 ? [account(items: 2)] : [],
            waitingAccountCount: waiting,
            checkingChanges: checking,
            changesUnavailable: unavailable,
            affectedDeviceCount: affected
        )
    }
}
