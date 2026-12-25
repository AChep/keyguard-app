package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.CountingDriver
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeArrivals
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.lockedTakingRemovals
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.runBlocking
import kotlin.test.assertIs
import kotlin.test.assertNotNull

internal enum class VaultRole(val type: AccountType) {
    PRIVATE(AccountType.Private),
    HOST(AccountType.Shareable),
    GUEST(AccountType.Shareable),
}

/** Two devices of the same person. Only the host issues grants, purges and device cuts. */
internal class NativeVaultFixture(
    val role: VaultRole,
    val host: SyncDevice,
    val primary: SyncDevice,
    val collection: Id,
    val driver: CountingDriver,
) {
    val peer: SyncDevice

    init {
        if (primary !== host) {
            host.hostGrant(collection, primary.person, GrantLevel.Edit)
            handOver(host, primary)
        }
        peer = pairDevice(primary, "Tablet", driver)
        handOver(primary, peer)
        if (primary !== host) handOver(primary, host)
    }

    fun renameOnPeer(
        item: String,
        name: String,
    ) {
        peer.saved(NativeChange.Parts(item, listOf(NativePartChange.Set("/name", text(name)))))
    }

    fun dueOnPeer() = peer.rows(
        "SELECT count(*) FROM nativePayload WHERE accountId = ? AND dueSince IS NOT NULL",
        1,
    ).single().toInt()

    fun stop(): Id {
        val answer = runBlocking { primary.removeDevice(peer.device) }
        return assertIs<NativeHostAnswer.Signed>(answer).statements.single()
    }

    fun receive(
        from: SyncDevice,
        vararg ids: Id,
        checkActive: () -> Unit = {},
    ) {
        val statements = ids.map { PublicBytes(assertNotNull(from.store().statementBytes(it))) }
        val arrivals = NativeArrivals(peer.primitives)
        val read = arrivals.read(Bundle(statements = statements))
        peer.lockedTakingRemovals { db, removals ->
            arrivals.takeIn(db, peer.accountId, from.device, read, emptySet(), peer.now, removals, checkActive)
        }
        ids.forEach { assertNotNull(peer.store().statementBytes(it), role.name) }
    }
}

internal fun eachVaultRole(check: NativeVaultFixture.() -> Unit) {
    for (role in VaultRole.entries) role.withVault(check)
}

/** Use independent databases and release them even if pairing or an assertion fails. */
internal fun VaultRole.withVault(check: NativeVaultFixture.() -> Unit) {
    val host = firstDevice(type = type)
    host.driver.use {
        val collection = when (this) {
            VaultRole.PRIVATE -> checkNotNull(host.testAccount).collection
            VaultRole.HOST, VaultRole.GUEST -> host.hostCreate("Family")
        }
        val guest = if (this == VaultRole.GUEST) inviteGuest(host, "Editor") else null
        guest?.driver.use {
            CountingDriver(openDriver()).use { driver ->
                NativeVaultFixture(this, host, guest ?: host, collection, driver).check()
            }
        }
    }
}
