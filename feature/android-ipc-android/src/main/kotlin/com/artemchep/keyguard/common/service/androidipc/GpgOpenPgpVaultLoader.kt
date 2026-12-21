package com.artemchep.keyguard.common.service.androidipc

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpCertificationAuthority
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpOperationKind
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPublicKey
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpRing
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpVault
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParser
import com.artemchep.keyguard.common.service.crypto.parsePrimaryKeyInfo
import com.artemchep.keyguard.common.service.crypto.toGpgRevocationKeyCandidates
import com.artemchep.keyguard.common.service.gpgagent.GpgOpenPgpKeyCapabilities
import com.artemchep.keyguard.common.service.gpgagent.GpgPublicKeyCatalog
import com.artemchep.keyguard.common.service.gpgagent.GpgPublicKeyRepository
import com.artemchep.keyguard.common.service.gpgagent.GpgPublicKeySnapshot
import com.artemchep.keyguard.common.service.gpgagent.filterGpgCiphers
import com.artemchep.keyguard.common.service.gpgagent.normalizeGpgFingerprint
import com.artemchep.keyguard.common.service.gpgagent.openPgpCapabilities
import com.artemchep.keyguard.common.service.gpgagent.resolveAuthorizationOrClear
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.logging.postDebug
import com.artemchep.keyguard.common.service.session.GpgAgentSessionAccess
import com.artemchep.keyguard.common.usecase.GetGpgAgentFilter
import com.artemchep.keyguard.common.usecase.GetVaultSession
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Loads the OpenPGP key rings available over Android IPC: the public
 * catalog first, and, once the caller is authorized, the matching
 * private key material from the unlocked vault.
 */
internal class GpgOpenPgpVaultLoader(
    private val getVaultSession: GetVaultSession,
    private val sessionAccess: GpgAgentSessionAccess,
    private val getGpgAgentFilter: GetGpgAgentFilter,
    private val publicKeyParser: GpgPublicKeyParser,
    private val publicKeyRepository: GpgPublicKeyRepository,
    private val logRepository: LogRepository,
) {
    suspend fun load(
        requestReference: String,
    ): GpgOpenPgpVault = withContext(Dispatchers.IO) {
        val session = getVaultSession.valueOrNull as? MasterSession.Key
        val snapshot = publicKeyRepository.getSnapshot().bind()
        val now = Clock.System.now()
        // Parse each distinct document once, so the catalog and the trust
        // authorities share one notion of a valid document.
        val parsedInfoByDocument = buildList {
            snapshot.publicKeys.mapTo(this) { row ->
                row.publicKeyArmored to row.primaryFingerprint
            }
            snapshot.certificationAuthorities.mapTo(this) { row ->
                row.publicKeyArmored to row.primaryFingerprint
            }
        }
            .distinct()
            .associateWith { (armored, fingerprint) ->
                runCatching {
                    publicKeyParser.parsePrimaryKeyInfo(
                        armored = armored,
                        fingerprint = fingerprint,
                    )
                }.getOrNull()
            }
        val rings = snapshot.publicKeys.mapNotNull { row ->
            val info = parsedInfoByDocument[row.publicKeyArmored to row.primaryFingerprint]
                ?: return@mapNotNull null
            GpgOpenPgpRing(
                accountId = row.accountId,
                cipherId = row.cipherId,
                name = row.name ?: info.userIds.firstOrNull() ?: info.fingerprint,
                info = info,
                hasSigningPrivateMaterial = row.canSign,
                hasDecryptionPrivateMaterial = row.canDecrypt,
                privateKeyArmored = null,
                now = now,
            )
        }
        val authorityRows = snapshot.certificationAuthorities
            .distinctBy { row -> row.publicKeyArmored to row.primaryFingerprint }
        val authorities = authorityRows.mapNotNull { row ->
            parsedInfoByDocument[row.publicKeyArmored to row.primaryFingerprint]
                ?: return@mapNotNull null
            GpgOpenPgpCertificationAuthority(
                publicKey = GpgOpenPgpPublicKey(row.publicKeyArmored),
                primaryFingerprint = row.primaryFingerprint,
            )
        }
        logLoadedVault(requestReference, snapshot, rings, authorityRows.size, authorities.size)
        GpgOpenPgpVault(
            session = session,
            rings = rings,
            certificationAuthorities = authorities,
        )
    }

    suspend fun withPrivateKeys(
        vault: GpgOpenPgpVault,
        session: MasterSession.Key,
        selectedCipherIds: Set<String>,
        kind: GpgOpenPgpOperationKind,
    ): GpgOpenPgpVault = withContext(Dispatchers.IO) {
        fun needsMaterial(ring: GpgOpenPgpRing) = ring.cipherId in selectedCipherIds && ring.needsPrivateKey(kind)
        if (vault.rings.none(::needsMaterial)) return@withContext vault
        val dependencies = sessionAccess(session) ?: return@withContext vault
        val resolver = dependencies.metadataResolver ?: return@withContext vault
        val ciphers = dependencies.getCiphers().first()
        val revocationKeys = ciphers.toGpgRevocationKeyCandidates()
        val filtered = getGpgAgentFilter().first()
            .filterGpgCiphers(dependencies.filterContext, ciphers)
            .groupBy { it.accountId to it.id }

        // The cipher or the filter may have changed since the catalog was
        // read. Re-evaluate only the selected private operations.
        val rings = vault.rings.map { ring ->
            if (!needsMaterial(ring)) return@map ring
            val cipher = filtered[ring.accountId to ring.cipherId]?.singleOrNull() ?: return@map ring
            val secret = GpgPublicKeyCatalog.OPEN_PGP.secretOrNull(cipher) ?: return@map ring
            val armored = secret.privateKeyArmored ?: return@map ring
            val resolved = secret.resolveAuthorizationOrClear(
                resolver = resolver,
                candidateRevocationKeys = revocationKeys,
                logRepository = logRepository,
                tag = TAG,
            )
            ring.withPrivateKey(armored, resolved.openPgpCapabilities(), kind)
        }
        if (getVaultSession.valueOrNull !== session || !session.session.active.value) return@withContext vault
        vault.copy(session = session, rings = rings)
    }

    private fun logLoadedVault(
        requestReference: String,
        snapshot: GpgPublicKeySnapshot,
        rings: List<GpgOpenPgpRing>,
        authorityRowCount: Int,
        authorityCount: Int,
    ) {
        logRepository.postDebug(TAG) {
            "request=$requestReference catalog_rows=${snapshot.publicKeys.size} " +
                "parsed_rings=${rings.size} " +
                "parse_failures=${snapshot.publicKeys.size - rings.size} " +
                "certified_emails=${rings.sumOf { it.info.emails.size }} " +
                "encryption_capable=${rings.count(GpgOpenPgpRing::canEncrypt)} " +
                "encryption_incapable=${rings.count { !it.canEncrypt }} " +
                "revoked=${rings.count { it.info.revoked }} " +
                "expired=${rings.count { it.isExpired }}" +
                " certification_authorities=$authorityCount" +
                " authority_parse_failures=${authorityRowCount - authorityCount}"
        }
    }

    private companion object {
        private const val TAG = "OpenPgpRecipientLookup"
    }
}

private fun GpgOpenPgpRing.needsPrivateKey(kind: GpgOpenPgpOperationKind): Boolean = when (kind) {
    GpgOpenPgpOperationKind.DECRYPT_VERIFY,
    GpgOpenPgpOperationKind.DECRYPT_METADATA,
    -> canDecrypt

    else -> kind.requiresPrivateKeyAuthorization && canSign
}

internal fun GpgOpenPgpRing.withPrivateKey(
    armored: String,
    capabilities: GpgOpenPgpKeyCapabilities?,
    kind: GpgOpenPgpOperationKind,
): GpgOpenPgpRing {
    if (capabilities?.primaryFingerprint != info.fingerprint.normalizeGpgFingerprint()) return this
    val current = copy(
        hasSigningPrivateMaterial = hasSigningPrivateMaterial && capabilities.canSign,
        hasDecryptionPrivateMaterial = hasDecryptionPrivateMaterial && capabilities.canDecrypt,
    )
    return if (current.needsPrivateKey(kind)) current.copy(privateKeyArmored = armored) else current
}
