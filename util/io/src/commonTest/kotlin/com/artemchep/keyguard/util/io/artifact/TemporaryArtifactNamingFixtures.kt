package com.artemchep.keyguard.util.io.artifact

import kotlin.uuid.Uuid

/**
 * Generates a native file-lease artifact name for sweep tests.
 *
 * Production lease-aware artifacts are created and swept by the native
 * implementation, which holds the protocol's required lease for the artifact
 * lifetime.
 */
internal fun newFileLeaseTemporaryArtifactName(
    role: TemporaryArtifactRole,
): String = "${KEYGUARD_TEMPORARY_ARTIFACT_PREFIX}v1f-${role.token}-${Uuid.random()}.tmp"
