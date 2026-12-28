//! Power-cut and fault-injection tests for the atomic-write protocol.
//!
//! Each test runs the full protocol against [`SimFs`], then replays every
//! reachable post-power-loss projection after every step and asserts the
//! crash contract: at `Ordered` and above the destination is always the
//! complete old file or the complete new file, everything else left behind
//! is a sweepable temporary artifact, and the reported outcome is truthful.

use std::{
    io,
    panic::{AssertUnwindSafe, catch_unwind},
    path::Path,
};

#[cfg(unix)]
use std::{ffi::OsString, path::PathBuf};

use crate::{
    durability::{AchievedSyncLevel, SyncLevel},
    error::{FailureKind, Operation},
    naming::{
        TemporaryArtifactEntryKind, TemporaryArtifactProtocol, parse_temporary_artifact_name,
    },
    simfs::{NamespaceMutation, SimFs, SimFsBuilder, SimOp, Snapshot},
    txn::{
        AtomicWriteOptions, AtomicWriteTxn, CleanupState, CommitOutcome, DirectoryPermissions,
        ExistingParentLinkPolicy, ParentDirectoryPolicy, Permissions, PublicationOperation,
        PublishPolicy, ReplacementAccessPolicy,
    },
};
#[cfg(unix)]
use crate::{
    fsops::{FsOps, PublicationAttemptError, RealFs},
    naming::TemporaryFileRole,
};

const DEST: &str = "vault.kdbx";
const DEST_PATH: &str = test_absolute_path!("/vault.kdbx");
const OLD: &[u8] = b"the complete old vault contents";
const NEW: &[u8] = b"the complete NEW vault contents, longer than before";
const OLD_BASIC_PERMISSIONS: u32 = 0o640;
const OWNER_ONLY_BASIC_PERMISSIONS: u32 = 0o600;

fn create_publication() -> PublishPolicy {
    PublishPolicy::Create {
        permissions: Permissions::OwnerOnly,
    }
}

fn replace_preserving_publication() -> PublishPolicy {
    PublishPolicy::Replace {
        access: ReplacementAccessPolicy::PreserveExistingBasicPermissions {
            if_destination_missing: Permissions::OwnerOnly,
        },
    }
}

fn replace_requested_publication(permissions: Permissions) -> PublishPolicy {
    PublishPolicy::Replace {
        access: ReplacementAccessPolicy::UseRequestedPermissions { permissions },
    }
}

fn options(publication: PublishPolicy, durability: SyncLevel) -> AtomicWriteOptions {
    AtomicWriteOptions {
        publication,
        parent_directory: ParentDirectoryPolicy::CreateMissing {
            permissions: DirectoryPermissions::OwnerOnly,
        },
        existing_parent_links: ExistingParentLinkPolicy::FollowAndPin,
        synchronization: crate::SyncPolicy::Required(durability),
    }
}

#[cfg(unix)]
fn real_directory() -> PathBuf {
    let directory = std::env::temp_dir().join(format!("keyguard-io-crash-{}", crate::test_nonce()));
    std::fs::create_dir(&directory).expect("test directory must be created");
    directory
}

#[cfg(unix)]
fn real_listing(directory: &Path) -> Vec<OsString> {
    std::fs::read_dir(directory)
        .expect("test directory must be readable")
        .map(|entry| entry.expect("entry must be readable").file_name())
        .collect()
}

fn operation_labels(fs: &SimFs) -> Vec<SimOp> {
    fs.operations()
        .into_iter()
        .map(|operation| operation.op)
        .collect()
}

fn run_protocol(
    fs: &SimFs,
    publication: PublishPolicy,
    durability: SyncLevel,
) -> Result<crate::txn::CommitSuccess, crate::error::TxnError> {
    run_protocol_at(fs, DEST_PATH, publication, durability)
}

fn run_protocol_at(
    fs: &SimFs,
    destination: &str,
    publication: PublishPolicy,
    durability: SyncLevel,
) -> Result<crate::txn::CommitSuccess, crate::error::TxnError> {
    let mut txn = AtomicWriteTxn::begin(
        fs.clone(),
        Path::new(destination),
        options(publication, durability),
    )?;
    // Two writes so a cut can land between them.
    let middle = NEW.len() / 2;
    txn.write(&NEW[..middle])?;
    txn.write(&NEW[middle..])?;
    txn.commit()
}

/// Asserts the crash contract over every projection of every snapshot.
///
/// `old` is the destination content that existed before the transaction, or
/// `None` for create-mode runs against an empty directory.
fn assert_crash_contract(
    snapshots: &[Snapshot],
    old: Option<(&[u8], u32)>,
    new_basic_permissions: u32,
) {
    for snapshot in snapshots {
        for projection in snapshot.crash_projections() {
            assert!(
                old.is_none() || projection.contains_key(DEST),
                "after a cut at {:?}, the destination is missing",
                snapshot.label,
            );
            for (name, contents) in &projection {
                if name == DEST || name.ends_with(&format!("/{DEST}")) {
                    for state in contents {
                        let is_old = old.is_some_and(|(old, _)| state.bytes == old);
                        let is_new = state.bytes == NEW;
                        assert!(
                            is_old || is_new,
                            "after a cut at {:?}, destination holds {} bytes that are \
                             neither the old nor the new file",
                            snapshot.label,
                            state.bytes.len(),
                        );
                        if let Some((_, old_basic_permissions)) = old
                            && is_old
                        {
                            assert_eq!(
                                state.basic_permissions, old_basic_permissions,
                                "old bytes have wrong permissions after a cut at {:?}",
                                snapshot.label,
                            );
                        }
                        if is_new {
                            assert_eq!(
                                state.basic_permissions, new_basic_permissions,
                                "new bytes have wrong permissions after a cut at {:?}",
                                snapshot.label,
                            );
                        }
                    }
                    if old.is_none() {
                        // Create mode: a visible destination must already be
                        // the complete new file.
                        for state in contents {
                            assert_eq!(state.bytes, NEW, "cut at {:?}", snapshot.label);
                        }
                    }
                } else {
                    assert!(
                        Path::new(name)
                            .file_name()
                            .and_then(|name| name.to_str())
                            .and_then(parse_temporary_artifact_name)
                            .is_some(),
                        "after a cut at {:?}, leftover {name:?} is not sweepable",
                        snapshot.label,
                    );
                }
            }
        }
    }
}

#[test]
fn replace_survives_a_power_cut_at_every_step() {
    for durability in [
        SyncLevel::FileSynchronized,
        SyncLevel::FileAndNamespaceSynchronized,
    ] {
        let fs = SimFsBuilder::new()
            .preexisting_destination(DEST, OLD)
            .build();
        let success = run_protocol(&fs, replace_preserving_publication(), durability)
            .expect("commit must succeed");
        assert_eq!(success.outcome(), CommitOutcome::Published);
        assert_eq!(
            success.achieved(),
            Some(AchievedSyncLevel::from_selected(durability))
        );
        assert_crash_contract(
            &fs.snapshots(),
            Some((OLD, OLD_BASIC_PERMISSIONS)),
            OLD_BASIC_PERMISSIONS,
        );
        assert!(!fs.fsyncgate_violated());
    }
}

#[test]
fn preserved_permissions_are_applied_and_verified_before_the_single_file_flush() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .build();
    run_protocol(
        &fs,
        replace_preserving_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("commit must succeed");

    let snapshots = fs.snapshots();
    let labels = snapshots
        .iter()
        .map(|snapshot| snapshot.label)
        .collect::<Vec<_>>();
    let capture = labels
        .iter()
        .position(|label| *label == SimOp::ReadMetadata)
        .expect("preservation must capture destination permissions");
    let create_staged = labels
        .iter()
        .position(|label| *label == SimOp::CreateFileAt)
        .expect("transaction must create a staged file");
    let apply = labels
        .iter()
        .position(|label| *label == SimOp::ApplyMetadata)
        .expect("preservation must apply permissions");
    let verify = labels
        .iter()
        .position(|label| *label == SimOp::VerifyMetadata)
        .expect("applied permissions must be verified");
    let flush = labels
        .iter()
        .position(|label| *label == SimOp::FlushFile)
        .expect("ordered publication must flush the staged file");
    let rename = labels
        .iter()
        .position(|label| *label == SimOp::Rename)
        .expect("commit must publish");

    assert!(capture < create_staged);
    let mut staged = snapshots[create_staged].live_listing();
    staged.remove(DEST).expect("the destination must stay");
    assert_eq!(
        staged
            .values()
            .map(|state| state.basic_permissions)
            .collect::<Vec<_>>(),
        [OWNER_ONLY_BASIC_PERMISSIONS],
        "the staged file must be private until the captured permissions are applied"
    );
    assert!(create_staged < apply);
    assert!(apply < verify);
    assert!(verify < flush);
    assert!(flush < rename);
    assert_eq!(
        labels
            .iter()
            .filter(|label| **label == SimOp::FlushFile)
            .count(),
        1,
        "bytes and permissions must share one staged-file flush"
    );
}

#[test]
fn capture_permissions_failure_happens_before_staging() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .fault(SimOp::ReadMetadata, 0, io::ErrorKind::PermissionDenied)
        .build();
    let error = match AtomicWriteTxn::begin(
        fs.clone(),
        Path::new(DEST_PATH),
        options(
            replace_preserving_publication(),
            SyncLevel::FileAndNamespaceSynchronized,
        ),
    ) {
        Ok(_) => panic!("permission capture must fail before staging"),
        Err(error) => error,
    };

    assert_eq!(error.operation(), Operation::Metadata);
    assert_eq!(error.failure().kind(), FailureKind::PermissionDenied);
    assert!(
        fs.snapshots()
            .iter()
            .all(|snapshot| snapshot.label != SimOp::CreateFileAt),
        "permission capture failure must happen before staged-file creation"
    );
    let live = fs.final_snapshot().live_listing();
    assert_eq!(live.len(), 1);
    assert_eq!(live.get(DEST).expect("destination").bytes, OLD);
}

#[test]
fn apply_permissions_failure_leaves_the_old_destination_untouched() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .fault(SimOp::ApplyMetadata, 0, io::ErrorKind::PermissionDenied)
        .build();
    let error = run_protocol(
        &fs,
        replace_preserving_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect_err("permission application must fail before publication");

    assert_eq!(error.operation(), Operation::Metadata);
    assert_eq!(error.failure().kind(), FailureKind::PermissionDenied);
    let live = fs.final_snapshot().live_listing();
    let destination = live.get(DEST).expect("old destination must remain");
    assert_eq!(destination.bytes, OLD);
    assert_eq!(
        destination.basic_permissions, OLD_BASIC_PERMISSIONS,
        "failed preservation must not alter the destination"
    );
    assert_eq!(live.len(), 1, "staged temporary must be cleaned up");
    assert!(
        fs.snapshots()
            .iter()
            .all(|snapshot| snapshot.label != SimOp::Rename),
        "metadata failure must happen before publication"
    );
}

#[test]
fn verification_rejects_a_silent_wrong_permission_application_before_publication() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .with_corrupt_metadata_application()
        .build();
    let error = run_protocol(
        &fs,
        replace_preserving_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect_err("verification must detect silently misapplied permissions");

    assert_eq!(error.operation(), Operation::Metadata);
    assert_eq!(error.failure().kind(), FailureKind::Other);
    let live = fs.final_snapshot().live_listing();
    let destination = live.get(DEST).expect("old destination must remain");
    assert_eq!(destination.bytes, OLD);
    assert_eq!(destination.basic_permissions, OLD_BASIC_PERMISSIONS);
    assert_eq!(live.len(), 1, "staged temporary must be cleaned up");
    assert!(
        fs.snapshots()
            .iter()
            .any(|snapshot| snapshot.label == SimOp::ApplyMetadata),
        "the corrupt apply must report success before verification rejects it"
    );
    assert!(
        fs.snapshots()
            .iter()
            .all(|snapshot| { !matches!(snapshot.label, SimOp::FlushFile | SimOp::Rename) }),
        "verification failure must precede the staged-file flush and publication"
    );
}

#[test]
fn missing_preserved_destination_uses_the_explicit_fallback_permissions() {
    let fs = SimFsBuilder::new().build();
    // Not owner-only: that is how an existing destination is always staged.
    let publication = PublishPolicy::Replace {
        access: ReplacementAccessPolicy::PreserveExistingBasicPermissions {
            if_destination_missing: Permissions::ProcessDefault,
        },
    };
    run_protocol(&fs, publication, SyncLevel::FileAndNamespaceSynchronized)
        .expect("replace against a missing destination must use its fallback");

    let live = fs.final_snapshot().live_listing();
    let destination = live.get(DEST).expect("destination must be published");
    assert_eq!(destination.bytes, NEW);
    assert_eq!(destination.basic_permissions, 0o666);
    assert!(
        fs.snapshots().iter().all(|snapshot| {
            !matches!(snapshot.label, SimOp::ApplyMetadata | SimOp::VerifyMetadata)
        }),
        "fallback permissions are established at staged-file creation"
    );
}

#[test]
fn requested_replace_permissions_do_not_enter_the_metadata_path() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .build();
    run_protocol(
        &fs,
        replace_requested_publication(Permissions::ProcessDefault),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("commit must succeed");

    let live = fs.final_snapshot().live_listing();
    let destination = live.get(DEST).expect("destination must be published");
    assert_eq!(destination.bytes, NEW);
    assert_eq!(destination.basic_permissions, 0o666);
    assert!(
        fs.snapshots().iter().all(|snapshot| {
            !matches!(
                snapshot.label,
                SimOp::ReadMetadata | SimOp::ApplyMetadata | SimOp::VerifyMetadata
            )
        }),
        "requested permissions do not capture, apply, or verify destination metadata"
    );
}

#[test]
fn create_survives_a_power_cut_at_every_step() {
    for durability in [
        SyncLevel::FileSynchronized,
        SyncLevel::FileAndNamespaceSynchronized,
    ] {
        let fs = SimFsBuilder::new().build();
        let success =
            run_protocol(&fs, create_publication(), durability).expect("commit must succeed");
        assert_eq!(success.outcome(), CommitOutcome::Published);
        assert_crash_contract(&fs.snapshots(), None, OWNER_ONLY_BASIC_PERMISSIONS);
        assert!(
            fs.snapshots().iter().all(|snapshot| {
                !matches!(
                    snapshot.label,
                    SimOp::ReadMetadata | SimOp::ApplyMetadata | SimOp::VerifyMetadata
                )
            }),
            "create publication must not enter the replacement metadata path"
        );
    }
}

#[test]
fn durable_commit_is_durable_in_the_minimal_projection() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .build();
    let success = run_protocol(
        &fs,
        replace_preserving_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("commit must succeed");
    assert_eq!(
        success.achieved(),
        Some(AchievedSyncLevel::FileAndNamespaceSynchronized)
    );

    // After a Durable commit returns, even a projection where nothing
    // unflushed persisted must contain the new bytes: this is the assertion
    // that fails when the directory fsync is forgotten.
    let durable = fs.final_snapshot().durable_projection();
    assert_eq!(
        durable.get(DEST).map(|state| state.bytes.as_slice()),
        Some(NEW)
    );
}

#[test]
fn flush_failure_aborts_cleanly_and_never_retries_the_descriptor() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .fault(SimOp::FlushFile, 0, io::ErrorKind::Other)
        .build();
    let error = run_protocol(
        &fs,
        replace_preserving_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect_err("flush failure must fail the commit");

    assert_eq!(error.operation(), Operation::FlushFile);
    assert!(
        !fs.fsyncgate_violated(),
        "the failed descriptor was flushed again"
    );
    // Destination untouched, staged temporary removed.
    let live = fs.final_snapshot().live_listing();
    assert_eq!(
        live.get(DEST).map(|state| state.bytes.as_slice()),
        Some(OLD)
    );
    assert_eq!(live.len(), 1, "staged temporary must be cleaned up");
    assert_crash_contract(
        &fs.snapshots(),
        Some((OLD, OLD_BASIC_PERMISSIONS)),
        OLD_BASIC_PERMISSIONS,
    );
}

#[test]
fn rename_failure_leaves_the_destination_untouched() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .fault(SimOp::PrepareRename, 0, io::ErrorKind::PermissionDenied)
        .build();
    let error = run_protocol(
        &fs,
        replace_preserving_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect_err("rename failure must fail the commit");

    assert_eq!(error.operation(), Operation::Rename);
    assert_eq!(error.failure().kind(), FailureKind::PermissionDenied);
    let live = fs.final_snapshot().live_listing();
    assert_eq!(
        live.get(DEST).map(|state| state.bytes.as_slice()),
        Some(OLD)
    );
    assert_eq!(live.len(), 1, "staged temporary must be cleaned up");
}

#[test]
fn applied_rename_with_lost_reply_is_positively_reconciled_and_synchronized() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .fault(SimOp::RenameReply, 0, io::ErrorKind::Other)
        .build();

    let success = run_protocol(
        &fs,
        replace_preserving_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("destination identity must positively reconcile publication");

    assert_eq!(success.outcome(), CommitOutcome::Published);
    assert_eq!(
        success.achieved(),
        Some(AchievedSyncLevel::FileAndNamespaceSynchronized)
    );
    assert_eq!(
        success.publication_operation(),
        Some(PublicationOperation::Rename)
    );
    assert_eq!(success.cleanup(), CleanupState::Complete);
    assert_eq!(
        fs.final_snapshot()
            .live_listing()
            .get(DEST)
            .map(|state| state.bytes.as_slice()),
        Some(NEW)
    );
    assert!(
        operation_labels(&fs).contains(&SimOp::FlushPublication),
        "a positively reconciled publication must still run its barrier"
    );
}

#[test]
fn applied_rename_that_disappears_before_reconciliation_remains_unknown() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .fault(SimOp::RenameReply, 0, io::ErrorKind::PermissionDenied)
        .mutate_before(
            SimOp::ObserveIdentity,
            0,
            NamespaceMutation::remove_entry("/", DEST),
        )
        .build();

    let success = run_protocol(
        &fs,
        replace_preserving_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("an absent destination is not proof that publication never occurred");

    let CommitOutcome::PublicationUnknown(failure) = success.outcome() else {
        panic!("an applied rename hidden by later removal must remain unknown");
    };
    assert_eq!(failure.kind(), FailureKind::PermissionDenied);
    assert_eq!(success.achieved(), None);
    let operations = operation_labels(&fs);
    assert_eq!(
        operations
            .iter()
            .filter(|operation| **operation == SimOp::PrepareRename)
            .count(),
        1,
    );
    assert_eq!(
        operations
            .iter()
            .filter(|operation| **operation == SimOp::Rename)
            .count(),
        1,
    );
    assert!(!operations.contains(&SimOp::HardLink));
    assert!(!operations.contains(&SimOp::FlushPublication));
    assert!(
        !fs.final_snapshot().live_listing().contains_key(DEST),
        "the injected removal must leave the destination absent",
    );
}

#[test]
fn applied_hard_link_with_lost_reply_is_positively_reconciled() {
    let fs = SimFsBuilder::new()
        .without_exclusive_rename()
        .fault(SimOp::HardLinkReply, 0, io::ErrorKind::Other)
        .build();

    let success = run_protocol(
        &fs,
        create_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("hard-link destination identity must establish publication");

    assert_eq!(success.outcome(), CommitOutcome::Published);
    assert_eq!(
        success.publication_operation(),
        Some(PublicationOperation::HardLink)
    );
    assert_eq!(success.cleanup(), CleanupState::Complete);
    assert_eq!(
        fs.final_snapshot()
            .live_listing()
            .get(DEST)
            .map(|state| state.bytes.as_slice()),
        Some(NEW)
    );
}

#[test]
fn hard_link_dispatch_failure_without_an_applied_link_remains_unknown() {
    let fs = SimFsBuilder::new()
        .without_exclusive_rename()
        .fault(SimOp::HardLink, 0, io::ErrorKind::Other)
        .build();

    let success = run_protocol(
        &fs,
        create_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("post-dispatch failure cannot prove that no link was created");

    assert!(matches!(
        success.outcome(),
        CommitOutcome::PublicationUnknown(_)
    ));
    assert_eq!(success.achieved(), None);
    assert_eq!(
        success.publication_operation(),
        Some(PublicationOperation::HardLink)
    );
    let operations = operation_labels(&fs);
    assert!(operations.contains(&SimOp::HardLink));
    assert!(!operations.contains(&SimOp::HardLinkReply));
    assert!(!operations.contains(&SimOp::FlushPublication));
}

#[test]
fn may_have_mutated_errors_never_retry_fallback_or_report_collision() {
    for kind in [
        io::ErrorKind::AlreadyExists,
        io::ErrorKind::PermissionDenied,
        io::ErrorKind::Unsupported,
        io::ErrorKind::ResourceBusy,
    ] {
        let fs = SimFsBuilder::new().fault(SimOp::Rename, 0, kind).build();

        let success = run_protocol(
            &fs,
            create_publication(),
            SyncLevel::FileAndNamespaceSynchronized,
        )
        .expect("ambiguous publication is a positive unknown outcome");

        let CommitOutcome::PublicationUnknown(failure) = success.outcome() else {
            panic!("post-dispatch {kind:?} must remain publication-unknown");
        };
        assert_eq!(failure.kind(), FailureKind::from_io_error_kind(kind));
        assert_eq!(success.achieved(), None);
        assert_eq!(
            success.publication_operation(),
            Some(PublicationOperation::Rename)
        );
        let operations = operation_labels(&fs);
        assert_eq!(
            operations
                .iter()
                .filter(|operation| **operation == SimOp::PrepareRename)
                .count(),
            1,
            "the request must be fully prepared exactly once",
        );
        assert_eq!(
            operations
                .iter()
                .filter(|operation| **operation == SimOp::Rename)
                .count(),
            1
        );
        assert!(!operations.contains(&SimOp::HardLink));
        assert!(!operations.contains(&SimOp::RenameReply));
        assert!(!operations.contains(&SimOp::FlushPublication));
    }
}

#[test]
fn ambiguous_rename_with_concurrently_replaced_destination_remains_unknown() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .fault(SimOp::RenameReply, 0, io::ErrorKind::Other)
        .mutate_before(
            SimOp::ObserveIdentity,
            0,
            NamespaceMutation::replace_file("/", DEST),
        )
        .build();

    let success = run_protocol(
        &fs,
        replace_preserving_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("concurrent replacement must be reported as unknown");

    assert!(matches!(
        success.outcome(),
        CommitOutcome::PublicationUnknown(_)
    ));
    assert_eq!(success.achieved(), None);
    let operations = operation_labels(&fs);
    assert_eq!(
        operations
            .iter()
            .filter(|operation| **operation == SimOp::PrepareRename)
            .count(),
        1,
        "an ambiguous publication must not prepare another request",
    );
    assert_eq!(
        operations
            .iter()
            .filter(|operation| **operation == SimOp::Rename)
            .count(),
        1,
        "an ambiguous publication must not dispatch another request",
    );
    assert!(!operations.contains(&SimOp::HardLink));
    assert!(!operations.contains(&SimOp::FlushPublication));
    let destination = fs
        .final_snapshot()
        .live_listing()
        .get(DEST)
        .cloned()
        .expect("concurrent replacement keeps the destination present");
    assert_eq!(
        destination.bytes, NEW,
        "the replacement preserves published bytes while changing identity"
    );
    assert_eq!(
        destination.basic_permissions, OLD_BASIC_PERMISSIONS,
        "the replacement preserves permissions while changing identity"
    );
}

#[test]
fn ambiguous_rename_identity_inspection_failure_remains_unknown() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .fault(SimOp::Rename, 0, io::ErrorKind::Other)
        .fault(SimOp::ObserveIdentity, 0, io::ErrorKind::PermissionDenied)
        .build();

    let success = run_protocol(
        &fs,
        replace_preserving_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("inspection failure must be contained as publication unknown");

    assert!(matches!(
        success.outcome(),
        CommitOutcome::PublicationUnknown(_)
    ));
    assert_eq!(success.achieved(), None);
}

#[test]
fn ambiguous_rename_with_changed_retained_identity_remains_unknown() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .fault(SimOp::RenameReply, 0, io::ErrorKind::Other)
        .fault(SimOp::CaptureIdentity, 1, io::ErrorKind::PermissionDenied)
        .build();

    let success = run_protocol(
        &fs,
        replace_preserving_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("failed retained-identity revalidation must remain publication-unknown");

    assert!(matches!(
        success.outcome(),
        CommitOutcome::PublicationUnknown(_)
    ));
    assert_eq!(success.achieved(), None);
    assert!(!operation_labels(&fs).contains(&SimOp::FlushPublication));
}

#[test]
fn reconciled_ambiguous_rename_removes_an_exact_residual_temporary() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .fault(SimOp::RenameReply, 0, io::ErrorKind::Other)
        .mutate_before(
            SimOp::ObserveIdentity,
            0,
            NamespaceMutation::restore_renamed_temporary("/", DEST),
        )
        .build();

    let success = run_protocol(
        &fs,
        replace_preserving_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("an exact residual link must be finalized");

    assert_eq!(success.outcome(), CommitOutcome::Published);
    assert_eq!(success.cleanup(), CleanupState::Complete);
    assert_eq!(
        fs.final_snapshot().live_listing().len(),
        1,
        "exact residual temporary must be removed"
    );
}

#[test]
fn reconciled_ambiguous_rename_never_unlinks_a_changed_residual_temporary() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .fault(SimOp::RenameReply, 0, io::ErrorKind::Other)
        .mutate_before(
            SimOp::ObserveIdentity,
            0,
            NamespaceMutation::restore_renamed_temporary("/", DEST),
        )
        .mutate_before(
            SimOp::ObserveIdentity,
            1,
            NamespaceMutation::replace_temporary_entry("/", TemporaryArtifactEntryKind::Data),
        )
        .build();

    let success = run_protocol(
        &fs,
        replace_preserving_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("publication remains established despite unsafe residual cleanup");

    assert_eq!(success.outcome(), CommitOutcome::Published);
    assert!(success.cleanup().is_incomplete());
    assert_eq!(fs.final_snapshot().live_listing().len(), 2);
    assert!(
        operation_labels(&fs)
            .iter()
            .all(|operation| *operation != SimOp::Unlink),
        "changed residual must be rejected before unlink"
    );
}

#[test]
fn publication_unknown_preserves_primary_failure_when_exact_cleanup_fails() {
    let fs = SimFsBuilder::new()
        .fault(SimOp::Rename, 0, io::ErrorKind::ResourceBusy)
        .fault(SimOp::Unlink, 0, io::ErrorKind::PermissionDenied)
        .build();

    let success = run_protocol(
        &fs,
        create_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("publication uncertainty must be returned with cleanup state");

    let CommitOutcome::PublicationUnknown(primary) = success.outcome() else {
        panic!("post-dispatch failure must remain unknown");
    };
    assert_eq!(primary.kind(), FailureKind::ResourceBusy);
    assert_eq!(
        success.cleanup().failure().map(|failure| failure.kind()),
        Some(FailureKind::PermissionDenied)
    );
}

#[test]
fn windows_style_unknown_cleanup_closes_without_disposition() {
    let fs = SimFsBuilder::new()
        .without_ambiguous_exact_cleanup()
        .fault(SimOp::Rename, 0, io::ErrorKind::Other)
        .build();

    let success = run_protocol(
        &fs,
        create_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("unknown state must close the retained handle");

    assert!(matches!(
        success.outcome(),
        CommitOutcome::PublicationUnknown(_)
    ));
    assert_eq!(success.cleanup(), CleanupState::Incomplete(None));
    let operations = operation_labels(&fs);
    assert_eq!(
        operations
            .iter()
            .filter(|operation| **operation == SimOp::Close)
            .count(),
        1
    );
    assert!(!operations.contains(&SimOp::Unlink));
    assert_eq!(
        fs.final_snapshot().live_listing().len(),
        1,
        "close-only cleanup must retain the recognizable temporary"
    );
}

#[test]
fn windows_style_reconciled_rename_closes_only_after_the_barrier() {
    let fs = SimFsBuilder::new()
        .without_ambiguous_exact_cleanup()
        .preexisting_destination(DEST, OLD)
        .fault(SimOp::RenameReply, 0, io::ErrorKind::Other)
        .build();

    let success = run_protocol(
        &fs,
        replace_preserving_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("destination identity positively establishes publication");

    assert_eq!(success.outcome(), CommitOutcome::Published);
    assert_eq!(success.cleanup(), CleanupState::Incomplete(None));
    let operations = operation_labels(&fs);
    assert!(
        !operations.contains(&SimOp::RevalidateStagedData),
        "close-only cleanup must not look for a residual name to remove"
    );
    assert!(!operations.contains(&SimOp::Unlink));
    assert_eq!(
        operations
            .iter()
            .filter(|operation| **operation == SimOp::Close)
            .count(),
        1
    );
    let barrier = operations
        .iter()
        .position(|operation| *operation == SimOp::FlushPublication)
        .expect("reconciled publication must run its requested barrier");
    let close = operations
        .iter()
        .position(|operation| *operation == SimOp::Close)
        .expect("retained handle must close");
    assert!(barrier < close, "the retained handle must span the barrier");
    assert_eq!(
        fs.final_snapshot()
            .live_listing()
            .get(DEST)
            .map(|state| state.bytes.as_slice()),
        Some(NEW)
    );
}

#[test]
fn dir_flush_failure_reports_published_durability_unknown() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .fault(SimOp::FlushPublication, 0, io::ErrorKind::Other)
        .build();
    let success = run_protocol(
        &fs,
        replace_preserving_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("a published transaction must not report failure");

    assert!(matches!(
        success.outcome(),
        CommitOutcome::PublishedDurabilityUnknown(_)
    ));
    assert_eq!(
        success.achieved(),
        Some(AchievedSyncLevel::FileSynchronized)
    );
    // The publication is visible live even though durability is unknown.
    let live = fs.final_snapshot().live_listing();
    assert_eq!(
        live.get(DEST).map(|state| state.bytes.as_slice()),
        Some(NEW)
    );
    assert_crash_contract(
        &fs.snapshots(),
        Some((OLD, OLD_BASIC_PERMISSIONS)),
        OLD_BASIC_PERMISSIONS,
    );
}

#[test]
fn create_mode_detects_an_existing_destination_without_touching_it() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .build();
    let success = run_protocol(
        &fs,
        create_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("commit must succeed");

    assert_eq!(success.outcome(), CommitOutcome::DestinationExists);
    let live = fs.final_snapshot().live_listing();
    assert_eq!(
        live.get(DEST).map(|state| state.bytes.as_slice()),
        Some(OLD)
    );
    assert_eq!(live.len(), 1, "staged temporary must be cleaned up");
    let operations = operation_labels(&fs);
    assert!(
        !operations.contains(&SimOp::Rename),
        "occupied create destination must prevent rename dispatch"
    );
    assert!(
        !operations.contains(&SimOp::HardLink),
        "occupied create destination must prevent fallback dispatch"
    );
}

#[test]
fn create_mode_treats_an_existing_leaf_directory_link_as_occupied() {
    let fs = SimFsBuilder::new()
        .preexisting_directory("target")
        .preexisting_directory_link(DEST, "/target")
        .build();

    let success = run_protocol(
        &fs,
        create_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("leaf reparse or symlink collision must complete without publication");

    assert_eq!(success.outcome(), CommitOutcome::DestinationExists);
    let operations = operation_labels(&fs);
    assert!(!operations.contains(&SimOp::Rename));
    assert!(!operations.contains(&SimOp::HardLink));
}

/// [`SimFs`] decides itself that a link occupies its name. The real filesystem
/// must not follow it: a dangling link would then look like a free name.
#[cfg(unix)]
#[test]
fn real_create_mode_treats_a_dangling_leaf_link_as_occupied() {
    let directory = real_directory();
    std::os::unix::fs::symlink("missing", directory.join(DEST)).expect("link must be created");

    let mut txn = AtomicWriteTxn::begin(
        RealFs,
        &directory.join(DEST),
        options(
            create_publication(),
            SyncLevel::FileAndNamespaceSynchronized,
        ),
    )
    .expect("begin must succeed");
    txn.write(NEW).expect("write must succeed");
    let success = txn
        .commit()
        .expect("leaf link collision must complete without publication");

    assert_eq!(success.outcome(), CommitOutcome::DestinationExists);
    assert_eq!(real_listing(&directory), [DEST]);
    assert_eq!(
        std::fs::read_link(directory.join(DEST)).expect("link must remain"),
        Path::new("missing")
    );
    let _ = std::fs::remove_dir_all(directory);
}

#[test]
fn create_mode_reobserves_destination_before_hard_link_fallback() {
    let fs = SimFsBuilder::new()
        .without_exclusive_rename()
        .mutate_before(
            SimOp::ObserveIdentity,
            1,
            NamespaceMutation::create_file("/", DEST),
        )
        .build();

    let success = run_protocol(
        &fs,
        create_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("a destination appearing before fallback must be a collision");

    assert_eq!(success.outcome(), CommitOutcome::DestinationExists);
    let operations = operation_labels(&fs);
    assert!(!operations.contains(&SimOp::Rename));
    assert!(
        !operations.contains(&SimOp::HardLink),
        "occupied fallback preflight must prevent hard-link dispatch"
    );
}

#[test]
fn destination_exists_retains_failed_staged_cleanup() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .fault(SimOp::Unlink, 0, io::ErrorKind::PermissionDenied)
        .build();
    let success = run_protocol(
        &fs,
        create_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("commit must complete");

    assert_eq!(success.outcome(), CommitOutcome::DestinationExists);
    assert_eq!(
        success
            .cleanup()
            .failure()
            .expect("cleanup failure must be retained")
            .kind(),
        FailureKind::PermissionDenied,
    );
    assert_eq!(
        fs.final_snapshot()
            .live_listing()
            .get(DEST)
            .map(|state| state.bytes.as_slice()),
        Some(OLD),
    );
}

#[test]
fn create_mode_falls_back_to_hard_link_and_stays_crash_safe() {
    let fs = SimFsBuilder::new().without_exclusive_rename().build();
    let success = run_protocol(
        &fs,
        create_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("commit must succeed");

    assert_eq!(success.outcome(), CommitOutcome::Published);
    let live = fs.final_snapshot().live_listing();
    assert_eq!(
        live.get(DEST).map(|state| state.bytes.as_slice()),
        Some(NEW)
    );
    assert_eq!(live.len(), 1, "temporary link must be cleaned up");
    assert_crash_contract(&fs.snapshots(), None, OWNER_ONLY_BASIC_PERMISSIONS);
}

#[test]
fn hard_link_fallback_rejects_a_substituted_source_before_dispatch() {
    let fs = SimFsBuilder::new()
        .without_exclusive_rename()
        .mutate_before(
            SimOp::PrepareHardLink,
            0,
            NamespaceMutation::replace_temporary_entry("/", TemporaryArtifactEntryKind::Data),
        )
        .build();

    let error = run_protocol(
        &fs,
        create_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect_err("fallback must prove the source still names the retained staged file");

    assert_eq!(error.operation(), Operation::HardLink);
    assert!(
        !operation_labels(&fs).contains(&SimOp::HardLink),
        "source substitution must be rejected before dispatch"
    );
}

#[test]
fn rename_rejects_a_substituted_source_before_dispatch() {
    let fs = SimFsBuilder::new()
        .mutate_before(
            SimOp::PrepareRename,
            0,
            NamespaceMutation::replace_temporary_entry("/", TemporaryArtifactEntryKind::Data),
        )
        .build();

    let error = run_protocol(
        &fs,
        create_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect_err("rename must prove the source still names the retained staged file");

    assert_eq!(error.operation(), Operation::Rename);
    assert!(error.cleanup_incomplete());
    assert!(
        !operation_labels(&fs).contains(&SimOp::Rename),
        "source substitution must be rejected before rename dispatch"
    );
    assert!(
        !operation_labels(&fs).contains(&SimOp::Unlink),
        "cleanup must not unlink the substituted entry"
    );
}

/// The two tests above run the check of [`SimFs`]; this one runs the real one.
#[cfg(unix)]
#[test]
fn real_publication_rejects_a_substituted_source_before_dispatch() {
    let directory = real_directory();
    let fs = RealFs;
    let dir = fs.open_root(&directory).expect("directory must open");
    let mut staged = fs
        .create_staged_at(&dir, TemporaryFileRole::New, true)
        .expect("staging must succeed");
    std::fs::rename(directory.join(&staged.name), directory.join("moved"))
        .expect("staged file must be moved");
    std::fs::write(directory.join(&staged.name), b"substitute")
        .expect("substitute must be created");

    let attempts = [
        fs.hard_link(&dir, &staged.name, &staged.file, DEST),
        fs.rename(&dir, &staged.name, &mut staged.file, DEST, true),
        fs.rename(&dir, &staged.name, &mut staged.file, DEST, false),
    ];

    for attempt in attempts {
        assert!(
            matches!(
                attempt,
                Err(PublicationAttemptError::DefinitelyUnchanged(_))
            ),
            "publication must prove that the source still names the retained staged file"
        );
    }
    assert!(!directory.join(DEST).exists());
    assert_eq!(
        std::fs::read(directory.join(&staged.name)).expect("substitute must remain"),
        b"substitute"
    );
    let _ = std::fs::remove_dir_all(directory);
}

#[test]
fn create_mode_without_any_exclusive_primitive_reports_unsupported() {
    let fs = SimFsBuilder::new()
        .without_exclusive_rename()
        .without_hard_link()
        .build();
    let error = run_protocol(
        &fs,
        create_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect_err("no exclusive primitive must fail the commit");

    assert_eq!(error.operation(), Operation::HardLink);
    assert_eq!(error.failure().kind(), FailureKind::Unsupported);
    assert!(fs.final_snapshot().live_listing().is_empty());
}

#[test]
fn unsupported_file_flush_fails_before_publication() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .file_flush_support(crate::simfs::SimFlushSupport::Unsupported)
        .build();
    let error = run_protocol(
        &fs,
        replace_preserving_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect_err("strict durability must reject unsupported flushes");

    assert_eq!(error.operation(), Operation::FlushFile);
    assert_eq!(error.failure().kind(), FailureKind::DurabilityUnavailable);
    let live = fs.final_snapshot().live_listing();
    assert_eq!(
        live.get(DEST).map(|state| state.bytes.as_slice()),
        Some(OLD)
    );
}

#[test]
fn primary_failure_remains_authoritative_when_cleanup_also_fails() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .fault(SimOp::FlushFile, 0, io::ErrorKind::StorageFull)
        .fault(SimOp::Unlink, 0, io::ErrorKind::PermissionDenied)
        .build();
    let error = run_protocol(
        &fs,
        replace_preserving_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect_err("file flush must remain the primary failure");

    assert_eq!(error.operation(), Operation::FlushFile);
    assert_eq!(error.failure().kind(), FailureKind::StorageFull);
    assert!(error.cleanup_incomplete());
    assert_eq!(
        fs.final_snapshot()
            .live_listing()
            .get(DEST)
            .map(|state| state.bytes.as_slice()),
        Some(OLD),
    );
}

#[test]
fn degraded_file_flush_fails_before_publication() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .file_flush_support(crate::simfs::SimFlushSupport::Degraded)
        .build();
    let error = run_protocol(
        &fs,
        replace_preserving_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect_err("strict durability must reject degraded flushes");

    assert_eq!(error.operation(), Operation::FlushFile);
    assert_eq!(error.failure().kind(), FailureKind::DurabilityUnavailable);
}

#[test]
fn publication_flush_capability_is_independent_and_degrades_after_publication() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .publication_flush_support(crate::simfs::SimFlushSupport::Unsupported)
        .build();
    let success = run_protocol(
        &fs,
        replace_preserving_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("unsupported publication synchronization is discovered after rename");

    assert!(matches!(
        success.outcome(),
        CommitOutcome::PublishedDurabilityUnknown(_)
    ));
    assert_eq!(
        success.achieved(),
        Some(AchievedSyncLevel::FileSynchronized)
    );

    let operations = operation_labels(&fs);
    let file_flush = operations
        .iter()
        .position(|operation| *operation == SimOp::FlushFile)
        .expect("file synchronization must be attempted");
    let rename = operations
        .iter()
        .position(|operation| *operation == SimOp::Rename)
        .expect("publication must happen");
    let publication_flush = operations
        .iter()
        .position(|operation| *operation == SimOp::FlushPublication)
        .expect("publication synchronization must be attempted");
    assert!(file_flush < rename);
    assert!(rename < publication_flush);

    let live = fs.final_snapshot().live_listing();
    assert_eq!(
        live.get(DEST).map(|state| state.bytes.as_slice()),
        Some(NEW)
    );
    let durable = fs.final_snapshot().durable_projection();
    assert_eq!(
        durable.get(DEST).map(|state| state.bytes.as_slice()),
        Some(OLD),
        "without publication synchronization the durable namespace may remain old"
    );
}

#[test]
fn retained_directory_handle_survives_an_ancestor_rename() {
    let fs = SimFsBuilder::new()
        .preexisting_directory("vault")
        .mutate_before(
            SimOp::CreateFileAt,
            0,
            NamespaceMutation::rename_entry("/", "vault", "moved"),
        )
        .build();
    let success = run_protocol_at(
        &fs,
        test_absolute_path!("/vault/vault.kdbx"),
        create_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("the transaction must remain bound to the opened directory");

    assert_eq!(success.outcome(), CommitOutcome::Published);
    let live = fs.final_snapshot().live_listing();
    assert!(!live.contains_key("vault/vault.kdbx"));
    assert_eq!(
        live.get("moved/vault.kdbx")
            .map(|state| state.bytes.as_slice()),
        Some(NEW)
    );
}

#[test]
fn concurrent_directory_create_is_reopened_after_already_exists() {
    let fs = SimFsBuilder::new()
        .mutate_before(
            SimOp::CreateDirAt,
            0,
            NamespaceMutation::create_directory("/", "vault"),
        )
        .build();
    let success = run_protocol_at(
        &fs,
        test_absolute_path!("/vault/vault.kdbx"),
        create_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("the concurrently-created real directory must be reopened");

    assert_eq!(success.outcome(), CommitOutcome::Published);
    let opens = fs
        .operations()
        .into_iter()
        .filter(|operation| operation.op == SimOp::OpenDirAt)
        .map(|operation| operation.occurrence)
        .collect::<Vec<_>>();
    assert_eq!(
        opens,
        [0],
        "missing component must be reopened exactly once"
    );
    assert_eq!(
        fs.final_snapshot()
            .live_listing()
            .get("vault/vault.kdbx")
            .map(|state| state.bytes.as_slice()),
        Some(NEW)
    );
}

#[test]
fn concurrent_directory_link_is_rejected_during_the_already_exists_reopen() {
    let fs = SimFsBuilder::new()
        .preexisting_directory("outside")
        .mutate_before(
            SimOp::CreateDirAt,
            0,
            NamespaceMutation::create_directory_link("/", "vault", "/outside"),
        )
        .build();
    let error = run_protocol_at(
        &fs,
        test_absolute_path!("/vault/vault.kdbx"),
        create_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect_err("the no-follow reopen must reject a concurrently-created link");

    assert_eq!(error.operation(), Operation::PrepareParent);
    assert_eq!(error.failure().kind(), FailureKind::InvalidInput);
    assert!(
        !fs.operations()
            .iter()
            .any(|operation| operation.op == SimOp::CreateFileAt),
        "link substitution must fail before staging"
    );
}

#[test]
fn durable_commit_persists_every_new_parent_component() {
    const NESTED_DESTINATION: &str = test_absolute_path!("/vault/accounts/current/vault.kdbx");
    const NESTED_KEY: &str = "vault/accounts/current/vault.kdbx";

    let fs = SimFsBuilder::new().build();
    let success = run_protocol_at(
        &fs,
        NESTED_DESTINATION,
        create_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("nested durable commit must succeed");

    assert_eq!(success.outcome(), CommitOutcome::Published);
    assert_eq!(
        success.achieved(),
        Some(AchievedSyncLevel::FileAndNamespaceSynchronized)
    );
    let durable = fs.final_snapshot().durable_projection();
    assert_eq!(
        durable.get(NESTED_KEY).map(|state| state.bytes.as_slice()),
        Some(NEW)
    );
}

#[test]
fn parent_flush_failure_happens_before_staging_or_publication() {
    let fs = SimFsBuilder::new()
        .fault(SimOp::FlushDirectory, 1, io::ErrorKind::Other)
        .build();
    let error = run_protocol_at(
        &fs,
        test_absolute_path!("/vault/accounts/vault.kdbx"),
        create_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect_err("parent flush failure must abort begin");

    assert_eq!(error.operation(), Operation::FlushParent);
    assert!(
        fs.snapshots()
            .iter()
            .all(|snapshot| snapshot.label != SimOp::CreateFileAt),
        "parent durability must be established before staging"
    );
    assert!(fs.final_snapshot().live_listing().is_empty());
}

#[test]
fn require_existing_rejects_a_missing_parent_before_staging() {
    let fs = SimFsBuilder::new().build();
    let mut options = options(
        create_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    );
    options.parent_directory = ParentDirectoryPolicy::RequireExisting;
    let error = match AtomicWriteTxn::begin(
        fs.clone(),
        Path::new(test_absolute_path!("/vault/accounts/vault.kdbx")),
        options,
    ) {
        Ok(_) => panic!("the explicit existing-parent policy must not create directories"),
        Err(error) => error,
    };

    assert_eq!(error.operation(), Operation::PrepareParent);
    assert_eq!(error.failure().kind(), FailureKind::NotFound);
    assert!(
        fs.snapshots()
            .iter()
            .all(|snapshot| snapshot.label != SimOp::CreateFileAt),
        "missing required parents must fail before staging"
    );
    assert!(fs.final_snapshot().live_listing().is_empty());
}

#[test]
fn abort_removes_the_staged_temporary() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .build();
    let mut txn = AtomicWriteTxn::begin(
        fs.clone(),
        Path::new(DEST_PATH),
        options(
            replace_preserving_publication(),
            SyncLevel::FileAndNamespaceSynchronized,
        ),
    )
    .expect("begin must succeed");
    txn.write(NEW).expect("write must succeed");
    txn.abort().expect("abort must remove the staged temporary");

    let live = fs.final_snapshot().live_listing();
    assert_eq!(
        live.get(DEST).map(|state| state.bytes.as_slice()),
        Some(OLD)
    );
    assert_eq!(live.len(), 1, "staged temporary must be removed by abort");
    let operations = operation_labels(&fs);
    let unlink = operations
        .iter()
        .rposition(|operation| *operation == SimOp::Unlink)
        .expect("abort must unlink the staged name");
    let close = operations
        .iter()
        .rposition(|operation| *operation == SimOp::Close)
        .expect("abort must close the staged file");
    assert!(
        unlink < close,
        "the staged lease must remain held until its name is absent",
    );
}

#[test]
fn dropping_an_uncommitted_transaction_cleans_up() {
    let fs = SimFsBuilder::new().build();
    {
        let mut txn = AtomicWriteTxn::begin(
            fs.clone(),
            Path::new(DEST_PATH),
            options(
                create_publication(),
                SyncLevel::FileAndNamespaceSynchronized,
            ),
        )
        .expect("begin must succeed");
        txn.write(NEW).expect("write must succeed");
        // Dropped without commit or abort, as after a bridge panic.
    }
    assert!(fs.final_snapshot().live_listing().is_empty());
}

#[test]
fn producer_lease_failure_cleans_up_before_begin_returns() {
    let fs = SimFsBuilder::new()
        .fault(
            SimOp::ProbeDirectoryLeaseExclusive,
            0,
            io::ErrorKind::PermissionDenied,
        )
        .build();

    let error = match AtomicWriteTxn::begin(
        fs.clone(),
        Path::new(DEST_PATH),
        options(
            create_publication(),
            SyncLevel::FileAndNamespaceSynchronized,
        ),
    ) {
        Ok(_) => panic!("injected producer lease failure must reject begin"),
        Err(error) => error,
    };

    assert_eq!(error.operation(), Operation::CreateStaged);
    assert_eq!(error.failure().kind(), FailureKind::PermissionDenied);
    assert!(fs.final_snapshot().live_listing().is_empty());
    assert!(
        fs.snapshots()
            .iter()
            .all(|snapshot| snapshot.label != SimOp::WriteAll),
        "lease failure must happen before any staged bytes are written"
    );
}

#[test]
fn active_exclusive_sweeper_returns_busy_before_data_creation() {
    let fs = SimFsBuilder::new().with_active_directory_sweeper().build();

    let error = match AtomicWriteTxn::begin(
        fs.clone(),
        Path::new(DEST_PATH),
        options(
            create_publication(),
            SyncLevel::FileAndNamespaceSynchronized,
        ),
    ) {
        Ok(_) => panic!("exclusive sweeper must block staged creation"),
        Err(error) => error,
    };

    assert_eq!(error.operation(), Operation::CreateStaged);
    assert_eq!(error.failure().kind(), FailureKind::ResourceBusy);
    assert!(fs.final_snapshot().live_listing().is_empty());
    assert!(
        fs.operations()
            .iter()
            .all(|operation| operation.op != SimOp::CreateFileAt)
    );
}

#[test]
fn substituted_sidecar_name_is_never_unlinked_during_finalization() {
    let fs = SimFsBuilder::new()
        .without_directory_locks()
        .mutate_before(
            SimOp::RevalidateSidecar,
            1,
            NamespaceMutation::replace_temporary_entry("/", TemporaryArtifactEntryKind::Lease),
        )
        .build();

    let success = run_protocol(
        &fs,
        create_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("publication must remain successful when final cleanup detects substitution");

    assert_eq!(success.outcome(), CommitOutcome::Published);
    assert_eq!(
        success.cleanup().failure().map(|failure| failure.kind()),
        Some(FailureKind::Other)
    );
    let live = fs.final_snapshot().live_listing();
    assert_eq!(
        live.get(DEST).map(|state| state.bytes.as_slice()),
        Some(NEW)
    );
    assert_eq!(live.len(), 2, "the substituted lease name must remain");
    assert!(
        live.keys()
            .filter(|name| name.as_str() != DEST)
            .all(|name| {
                parse_temporary_artifact_name(name).is_some_and(|artifact| {
                    artifact.protocol == TemporaryArtifactProtocol::SidecarLeaseV1
                        && artifact.entry_kind == TemporaryArtifactEntryKind::Lease
                })
            })
    );
    assert!(
        fs.operations()
            .iter()
            .all(|operation| operation.op != SimOp::Unlink),
        "finalization must reject the identity mismatch before unlink"
    );
}

#[test]
fn unsupported_directory_and_sidecar_leases_fail_before_data_creation() {
    let fs = SimFsBuilder::new()
        .without_directory_locks()
        .without_file_locks()
        .build();

    let error = match AtomicWriteTxn::begin(
        fs.clone(),
        Path::new(DEST_PATH),
        options(
            create_publication(),
            SyncLevel::FileAndNamespaceSynchronized,
        ),
    ) {
        Ok(_) => panic!("writer must fail closed when neither lease protocol works"),
        Err(error) => error,
    };

    assert_eq!(error.operation(), Operation::CreateStaged);
    assert_eq!(error.failure().kind(), FailureKind::Unsupported);
    assert!(!error.cleanup_incomplete());
    assert!(fs.final_snapshot().live_listing().is_empty());
}

#[test]
fn sidecar_lock_failure_preserves_primary_and_marks_failed_cleanup() {
    let fs = SimFsBuilder::new()
        .without_directory_locks()
        .without_file_locks()
        .fault(SimOp::Unlink, 0, io::ErrorKind::PermissionDenied)
        .build();

    let error = match AtomicWriteTxn::begin(
        fs.clone(),
        Path::new(DEST_PATH),
        options(
            create_publication(),
            SyncLevel::FileAndNamespaceSynchronized,
        ),
    ) {
        Ok(_) => panic!("unsupported sidecar lock must reject begin"),
        Err(error) => error,
    };

    assert_eq!(error.operation(), Operation::CreateStaged);
    assert_eq!(error.failure().kind(), FailureKind::Unsupported);
    assert!(error.cleanup_incomplete());
    let listing = fs.final_snapshot().live_listing();
    assert_eq!(listing.len(), 1);
    assert!(listing.keys().all(|name| {
        parse_temporary_artifact_name(name).is_some_and(|artifact| {
            artifact.protocol == TemporaryArtifactProtocol::SidecarLeaseV1
                && artifact.entry_kind == TemporaryArtifactEntryKind::Lease
        })
    }));
}

#[test]
fn published_sidecar_cleanup_failure_is_reported_without_skipping_flush() {
    let fs = SimFsBuilder::new()
        .without_directory_locks()
        .fault(SimOp::Unlink, 0, io::ErrorKind::PermissionDenied)
        .build();

    let success = run_protocol(
        &fs,
        create_publication(),
        SyncLevel::FileAndNamespaceSynchronized,
    )
    .expect("publication cleanup failure must not undo publication");

    assert_eq!(success.outcome(), CommitOutcome::Published);
    assert_eq!(
        success.cleanup().failure().map(|failure| failure.kind()),
        Some(FailureKind::PermissionDenied)
    );
    assert!(
        fs.operations()
            .iter()
            .any(|operation| operation.op == SimOp::FlushPublication),
        "published bytes must still receive their requested barrier"
    );
}

#[test]
fn partial_write_failure_poisons_transaction_and_prevents_replay() {
    let fs = SimFsBuilder::new()
        .partial_write_fault(0, 4, io::ErrorKind::StorageFull)
        .build();
    let mut txn = AtomicWriteTxn::begin(
        fs.clone(),
        Path::new(DEST_PATH),
        options(
            create_publication(),
            SyncLevel::FileAndNamespaceSynchronized,
        ),
    )
    .expect("begin must succeed");

    let first = txn
        .write(NEW)
        .expect_err("partial storage-full write must fail");
    assert_eq!(first.operation(), Operation::Write);
    assert_eq!(first.failure().kind(), FailureKind::StorageFull);
    let live = fs.final_snapshot().live_listing();
    let staged = live
        .iter()
        .find(|(name, _)| {
            parse_temporary_artifact_name(name)
                .is_some_and(|artifact| artifact.entry_kind == TemporaryArtifactEntryKind::Data)
        })
        .map(|(_, state)| state)
        .expect("staged data must remain available for explicit cleanup");
    assert_eq!(staged.bytes, NEW[..4]);

    let repeated = txn
        .write(b"must not be replayed")
        .expect_err("poisoned write must remain failed");
    assert_eq!(repeated, first);
    assert_eq!(
        fs.operations()
            .iter()
            .filter(|operation| operation.op == SimOp::WriteAll)
            .count(),
        1,
        "poisoned write must not re-enter the filesystem"
    );

    txn.abort().expect("abort must remove the staged temporary");
    assert!(fs.final_snapshot().live_listing().is_empty());
}

#[test]
fn poisoned_commit_preserves_destination_and_skips_finalization() {
    let fs = SimFsBuilder::new()
        .preexisting_destination(DEST, OLD)
        .partial_write_fault(0, 5, io::ErrorKind::StorageFull)
        .build();
    let mut txn = AtomicWriteTxn::begin(
        fs.clone(),
        Path::new(DEST_PATH),
        options(
            replace_preserving_publication(),
            SyncLevel::FileAndNamespaceSynchronized,
        ),
    )
    .expect("begin must succeed");
    let write_error = txn
        .write(NEW)
        .expect_err("partial storage-full write must fail");

    let commit_error = txn
        .commit()
        .expect_err("poisoned transaction must not publish");
    assert_eq!(commit_error, write_error);
    let live = fs.final_snapshot().live_listing();
    assert_eq!(
        live.get(DEST).map(|state| state.bytes.as_slice()),
        Some(OLD)
    );
    assert_eq!(live.len(), 1, "staged temporary must be cleaned up");

    let operations = operation_labels(&fs);
    for forbidden in [
        SimOp::ApplyMetadata,
        SimOp::VerifyMetadata,
        SimOp::FlushFile,
        SimOp::CaptureIdentity,
        SimOp::ObserveIdentity,
        SimOp::PrepareRename,
        SimOp::Rename,
        SimOp::PrepareHardLink,
        SimOp::HardLink,
        SimOp::FlushPublication,
    ] {
        assert!(
            !operations.contains(&forbidden),
            "poisoned commit dispatched forbidden operation {forbidden:?}"
        );
    }
}

#[test]
fn poisoned_commit_preserves_primary_when_cleanup_fails() {
    let fs = SimFsBuilder::new()
        .partial_write_fault(0, 3, io::ErrorKind::StorageFull)
        .fault(SimOp::Unlink, 0, io::ErrorKind::PermissionDenied)
        .build();
    let mut txn = AtomicWriteTxn::begin(
        fs.clone(),
        Path::new(DEST_PATH),
        options(
            create_publication(),
            SyncLevel::FileAndNamespaceSynchronized,
        ),
    )
    .expect("begin must succeed");
    let write_error = txn
        .write(NEW)
        .expect_err("partial storage-full write must fail");

    let commit_error = txn
        .commit()
        .expect_err("poisoned commit cleanup must report failure");
    assert_eq!(commit_error.operation(), write_error.operation());
    assert_eq!(commit_error.failure(), write_error.failure());
    assert!(commit_error.cleanup_incomplete());
    assert!(
        fs.final_snapshot()
            .live_listing()
            .keys()
            .any(|name| parse_temporary_artifact_name(name).is_some()),
        "cleanup failure must leave a recognizable temporary"
    );
}

#[test]
fn caught_partial_write_panic_cannot_be_committed() {
    let fs = SimFsBuilder::new().partial_write_panic(0, 6).build();
    let mut txn = AtomicWriteTxn::begin(
        fs.clone(),
        Path::new(DEST_PATH),
        options(
            create_publication(),
            SyncLevel::FileAndNamespaceSynchronized,
        ),
    )
    .expect("begin must succeed");

    let panic = catch_unwind(AssertUnwindSafe(|| txn.write(NEW)));
    assert!(panic.is_err(), "simulated write must unwind");

    let error = txn
        .commit()
        .expect_err("an interrupted write must remain unpublishable");
    assert_eq!(error.operation(), Operation::Bridge);
    assert_eq!(error.failure().kind(), FailureKind::Internal);
    assert!(fs.final_snapshot().live_listing().is_empty());
    assert!(
        !operation_labels(&fs).contains(&SimOp::FlushFile),
        "panic-poisoned commit must not start finalization"
    );
}
