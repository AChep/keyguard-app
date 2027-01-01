package com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.ops

import app.keemobile.kotpass.database.modifiers.binaries
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.crypto.GpgCertificateMaterialReconciler
import com.artemchep.keyguard.common.service.crypto.GpgKeyMetadataResolver
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.KeePassDbMutator
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.KeePassWriteBackBuffer
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec.KeePassCipherCodec
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec.withPasskeyKeysOf
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.entity.KeePassCipher
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.toKeePassTimestamp
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.toKeePassWriteTimestamp
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.EntitySyncOps
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.LocalUpdateEntry
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.LocalUpdateResult
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.RemoteWriteOutcome
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.writeIfCurrent
import com.artemchep.keyguard.provider.bitwarden.sync.v2.resolveCipherConflict
import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid

class KeePassCipherSyncOps(
    private val accountId: String,
    private val buffer: KeePassWriteBackBuffer,
    private val cryptoGenerator: CryptoGenerator,
    private val cipherCodec: KeePassCipherCodec,
    private val mutator: KeePassDbMutator,
    private val remoteToLocalFolders: Map<String, String>,
    private val localToRemoteFolders: Map<String, String?>,
    private val gpgCertificateMaterialReconciler: GpgCertificateMaterialReconciler,
    private val gpgKeyMetadataResolver: GpgKeyMetadataResolver?,
) : EntitySyncOps<BitwardenCipher, KeePassCipher> {
    override suspend fun readLocal(localId: String): BitwardenCipher? =
        buffer.readCipher(localId)

    override suspend fun insertOrUpdateLocally(entries: List<Pair<KeePassCipher, BitwardenCipher?>>) {
        entries.forEach { (server, local) ->
            val folderId = remoteToLocalFolders[server.group.uuid.toString()]
            val cipherId = local?.cipherId ?: cryptoGenerator.uuid()
            val decoded = cipherCodec.decode(
                accountId = accountId,
                folderId = folderId,
                cipherId = cipherId,
                remote = server.cipher,
                local = local,
                revisionDate = server.revisionDate,
                binaries = mutator.database.binaries,
            )
            buffer.stageCipherUpsert(decoded)
        }
    }

    override suspend fun updateLocally(
        entries: List<LocalUpdateEntry<KeePassCipher, BitwardenCipher>>,
    ): LocalUpdateResult {
        var applied = 0
        var skipped = 0
        entries.forEach { entry ->
            val server = entry.server
            val folderId = remoteToLocalFolders[server.group.uuid.toString()]
            val cipher = cipherCodec.decode(
                accountId = accountId,
                folderId = folderId,
                cipherId = entry.initialLocal.cipherId,
                remote = server.cipher,
                local = entry.initialLocal,
                revisionDate = server.revisionDate,
                binaries = mutator.database.binaries,
            )
            val current = buffer.readCipher(entry.localId)
            if (entry.writeIfCurrent(current) { buffer.stageCipherUpsert(cipher) }) {
                applied++
            } else {
                skipped++
            }
        }
        return LocalUpdateResult(applied = applied, skipped = skipped)
    }

    override suspend fun deleteLocally(localIds: List<String>) {
        localIds.forEach(buffer::stageCipherDelete)
    }

    override suspend fun saveLocal(local: BitwardenCipher, previousLocal: BitwardenCipher?) {
        buffer.stageCipherUpsert(local)
    }

    override suspend fun pushToServer(
        local: BitwardenCipher,
        server: KeePassCipher?,
        force: Boolean,
    ): RemoteWriteOutcome<BitwardenCipher> {
        val remoteUuid = server?.cipher?.uuid
        val image = local.iconImage?.png?.let { png ->
            EntryImage.fromKeePass(accountId, mutator.addIcon(Base64.decode(png)))
        } ?: local.iconImage
        val publishedLocal = local.copy(
            iconImage = image,
            revisionDate = local.revisionDate.toKeePassWriteTimestamp(server?.revisionDate),
            expiredDate = local.expiredDate?.toKeePassTimestamp(),
            deletedDate = local.deletedDate?.toKeePassTimestamp(),
        )
        val encoded = cipherCodec.encode(
            local = publishedLocal,
            remote = server?.cipher,
            existingBinaries = mutator.database.binaries,
        )
        val newEntry = encoded.entry
        val revisionDate = newEntry.times
            ?.lastModificationTime
            ?: publishedLocal.revisionDate
        mutator.addBinaries(encoded.binaryAdditions)
        val decodedLocal = cipherCodec.decode(
            accountId = accountId,
            folderId = publishedLocal.folderId,
            cipherId = publishedLocal.cipherId,
            remote = newEntry,
            local = publishedLocal.copy(
                attachments = encoded.attachments,
                sourceData = encoded.sourceData,
            ),
            revisionDate = revisionDate,
            binaries = mutator.database.binaries,
        )
        // Password history is imported from KDBX, but is not exported as
        // synthetic KDBX entry snapshots. Keep the local model unchanged after
        // a successful write while the remoteEntity remains the canonical KDBX
        // baseline for subsequent conflict resolution.
        val newLocal = decodedLocal.copy(
            passwordHistory = publishedLocal.passwordHistory,
        )

        if (remoteUuid != null) {
            val updated = mutator.modifyEntry(remoteUuid) { newEntry }
            if (updated) {
                // A null local folder means the database root, not "keep the
                // existing group". Otherwise a later sync restores the old
                // folder. Moving is a no-op when the entry already sits in the
                // target group, the root included.
                mutator.moveEntry(remoteUuid, remoteGroupUuidForLocalFolder(local.folderId))
                return RemoteWriteOutcome.Upsert(newLocal)
            }
        }

        val targetGroupUuid = remoteGroupUuidForLocalFolder(local.folderId)
        mutator.addEntry(newEntry, parentGroupUuid = targetGroupUuid)
        return RemoteWriteOutcome.Upsert(newLocal)
    }

    override suspend fun deleteOnServer(
        local: BitwardenCipher,
        serverId: String,
    ): RemoteWriteOutcome<BitwardenCipher> {
        val uuid = Uuid.parse(serverId)
        if (mutator.database.content.meta.recycleBinEnabled) {
            mutator.softDeleteEntry(uuid)
        } else {
            mutator.removeEntry(uuid)
        }
        return RemoteWriteOutcome.DeleteLocal
    }

    override suspend fun mergeConflict(
        local: BitwardenCipher,
        server: KeePassCipher,
    ): RemoteWriteOutcome<BitwardenCipher> {
        val folderId = remoteToLocalFolders[server.group.uuid.toString()]
        val decoded = cipherCodec.decode(
            accountId = accountId,
            folderId = folderId,
            cipherId = local.cipherId,
            remote = server.cipher,
            local = local,
            revisionDate = server.revisionDate,
            binaries = mutator.database.binaries,
        )
        val resolution = resolveCipherConflict(
            base = local.remoteEntity?.withPasskeyKeysOf(decoded),
            local = local.withPasskeyKeysOf(decoded),
            remote = decoded,
            at = kotlin.time.Clock.System.now(),
            preserveDisplacedSecretsInPasswordHistory = false,
            gpgCertificateMaterialReconciler = gpgCertificateMaterialReconciler,
            gpgKeyMetadataResolver = gpgKeyMetadataResolver,
        )
        if (!resolution.requiresRemoteWrite) {
            return RemoteWriteOutcome.Upsert(resolution.cipher)
        }
        return pushToServer(
            local = resolution.cipher,
            server = server,
            force = false,
        )
    }

    override fun mergeRemoteSuccessIntoChangedLocal(
        current: BitwardenCipher,
        remoteLocal: BitwardenCipher,
    ): BitwardenCipher = super.mergeRemoteSuccessIntoChangedLocal(current, remoteLocal)
        .copy(remoteEntity = remoteLocal.remoteEntity ?: remoteLocal)

    private fun remoteGroupUuidForLocalFolder(folderId: String?): Uuid? {
        val remoteId = folderId?.let { localFolderId ->
            if (localFolderId in localToRemoteFolders) {
                localToRemoteFolders[localFolderId]
            } else {
                localFolderId.takeIf { it in remoteToLocalFolders }
            }
        } ?: return null
        return Uuid.parse(remoteId)
    }
}
