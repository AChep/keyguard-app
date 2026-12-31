package com.artemchep.keyguard.integration.p2p

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.P2pGroupId
import com.artemchep.keyguard.common.model.Premium
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.p2psync.mailbox.MailboxKind
import com.artemchep.keyguard.provider.bitwarden.usecase.PutKeyguardNetworkSettingsImpl
import com.artemchep.keyguard.provider.keyguard.P2pMembershipStore
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxRef
import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxResult
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApproval
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeSigningAction
import com.artemchep.keyguard.provider.nativeaccount.pairing.FirstSyncState
import com.artemchep.keyguard.provider.nativeaccount.pairing.InvitationRecord
import com.artemchep.keyguard.provider.nativeaccount.pairing.LinkedVaultPremiumException
import com.artemchep.keyguard.provider.nativeaccount.pairing.NativePairingException
import com.artemchep.keyguard.provider.nativeaccount.pairing.VaultDestination
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Suppress("TooManyFunctions") // One entry per scenario.
class LinkedVaultE2eTest {
    private fun P2pTestbed.app(name: String) =
        device(name, Transports.relayOnly(), relayStorage = true, invitations = true)

    @Test
    fun privateVault() = enroll(AccountType.Private)

    @Test
    fun sharedVault() = enroll(AccountType.Shareable)

    @Test
    fun guestAddsTheirOwnLaptop() = enroll(AccountType.Shareable, guest = true)

    @Test
    fun firstSyncWhenAnotherDeviceRanksFirst() = enroll(AccountType.Private, tabletFirst = true)

    @Test
    fun firstSyncWhenInviterRanksFirst() = enroll(AccountType.Private, tabletFirst = false)

    @Test
    fun premiumPreflightChecksBothDirectionsAndPermitsSelfHosting() =
        p2pScenario(storage = RelayServer.Storage(), requireToken = false) { bed ->
            val device = bed.device(
                "Phone",
                Transports.relayOnly(),
                live = false,
                relayStorage = true,
                invitations = true,
            ).native
            device.invitationPremium.value = Premium.NONE
            for (adding in listOf(false, true)) {
                assertFailsWith<LinkedVaultPremiumException> {
                    device.invitations.checkEligibility(null, adding)
                }
                device.invitations.checkEligibility("https://relay.example.org", adding)
                assertFailsWith<LinkedVaultPremiumException> {
                    device.invitations.checkEligibility("https://relay.example.org", adding, linkRelay = null)
                }
            }
            device.invitationPremium.value = Premium.PURCHASED
            device.invitations.checkEligibility(null, adding = true)
        }

    @Test
    fun renamingTheVaultUpdatesAnOpenPickerAndInvalidatesThePreviousSelection() =
        p2pScenario(storage = RelayServer.Storage(), requireToken = false) { bed ->
            val phone = bed.app("Phone")
            val laptop = bed.app("Laptop")
            val sender = phone.native
            sender.create()
            link(phone, laptop)
            awaitConverged(phone, laptop)
            val target = sender.await(sender.id) { it.ready && it.key != null }
            laptop.stopLive()
            var renamed = false
            withTimeout(10.seconds) {
                sender.invitations.overview(sender.id).first { snapshot ->
                    if (!renamed) {
                        renamed = true
                        phone.db.mutate("rename") { db ->
                            val profile = db.profileQueries.getByAccountId(sender.id).executeAsOne()
                            db.profileQueries.insert(
                                profileId = profile.profileId,
                                accountId = sender.id,
                                data = profile.data_.copy(name = "Renamed"),
                            )
                        }.bind()
                    }
                    snapshot.peers.single().source?.name == "Renamed"
                }
            }
            val failure = assertFailsWith<NativePairingException> {
                sender.invitations.send(target, NativeSigningAction.Pair(), NativeApproval.Password(MASTER_PASSWORD))
            }
            assertEquals(NativePairingException.Reason.ACCOUNT_CHANGED, failure.reason)
        }

    @Test
    fun unlinkInvalidatesAnInvitationAlreadyOnScreen() =
        p2pScenario(storage = RelayServer.Storage(), requireToken = false) { bed ->
            val phone = bed.app("Phone")
            val laptop = bed.app("Laptop")
            val sender = phone.native
            val receiver = laptop.native
            sender.create()
            link(phone, laptop)
            awaitConverged(phone, laptop)
            val target = sender.await(sender.id) { it.ready && it.key != null }
            val approval = NativeApproval.Password(MASTER_PASSWORD)
            sender.invitations.send(target, NativeSigningAction.Pair(), approval)
            val invite = receiver.await { it.ready && it.pending != null }
            laptop.unlink()
            assertTrue(receiver.invitations.overview().first().peers.isEmpty())
            assertFalse(receiver.invitations.hasLinkedDevices.first())
            assertFails { receiver.invitations.accept(invite, MASTER_PASSWORD) }
            assertFails { receiver.invitations.decline(invite) }
        }

    @Test
    fun declineAndWithdrawalUseBothKeysThenPasswordUnlockReplenishesThem() =
        p2pScenario(storage = RelayServer.Storage(), requireToken = false) { bed ->
            val phone = bed.app("Phone")
            val laptop = bed.app("Laptop")
            val sender = phone.native
            val receiver = laptop.native
            sender.create()
            link(phone, laptop)
            awaitConverged(phone, laptop)
            val first = sender.await(sender.id) { it.ready && it.key != null }
            laptop.stopLive()
            val approval = NativeApproval.Password(MASTER_PASSWORD)
            sender.invitations.send(first, NativeSigningAction.Pair(), approval)
            sender.awaitSent()
            phone.stopLive()
            laptop.startLive()
            val invite = receiver.await { it.ready && it.pending != null }
            receiver.invitations.decline(invite)
            receiver.await { it.pending == null && it.prepared && it.confirmed }
            assertFails { receiver.invitations.accept(invite, MASTER_PASSWORD) }
            laptop.stopLive()
            phone.startLive()
            val second = sender.await(sender.id) { it.result == InvitationRecord.Result.Declined && it.key != null }
            assertNotEquals(first.key, second.key)
            assertFails { sender.invitations.send(first, NativeSigningAction.Pair(), approval) }
            sender.invitations.send(second, NativeSigningAction.Pair(), approval)
            val next = sender.awaitSent()
            sender.invitations.withdraw(next)
            val withdrawn = sender.await(sender.id) { it.result == InvitationRecord.Result.Withdrawn && it.confirmed }
            assertNull(withdrawn.key)
            phone.stopLive()
            laptop.startLive()
            receiver.await { !it.prepared && it.confirmed }
            assertFalse(receiver.invitations.overview().first().hasPending)
            receiver.invitations.prepareOnUnlock(MASTER_PASSWORD)
            receiver.await { it.prepared && it.confirmed }
            laptop.stopLive()
            phone.startLive()
            val restored = sender.await(sender.id) { it.ready && it.key != null }
            assertNotEquals(second.key, restored.key)
            sender.invitations.send(restored, NativeSigningAction.Pair(), approval)
            sender.awaitSent()
            phone.stopLive()
            laptop.startLive()
            receiver.await { it.ready && it.pending != null }
        }

    @Test
    fun expiredInvitationCanBeResentWithoutWakingLaptop() =
        p2pScenario(storage = RelayServer.Storage(), requireToken = false) { bed ->
            val phone = bed.app("Phone")
            val laptop = bed.app("Laptop")
            val sender = phone.native
            val receiver = laptop.native
            sender.create()
            link(phone, laptop)
            awaitConverged(phone, laptop)
            val target = sender.await(sender.id) { it.ready && it.key != null }
            laptop.stopLive()
            val approval = NativeApproval.Password(MASTER_PASSWORD)
            sender.invitations.send(target, NativeSigningAction.Pair(), approval)
            sender.awaitSent()
            sender.invitationOffset = 8.days
            sender.invitations.refresh()
            val expired = sender.await(sender.id) { it.result == InvitationRecord.Result.Expired && it.confirmed }
            assertNotEquals(target.key, expired.key)
            sender.invitations.send(expired, NativeSigningAction.Pair(), approval)
            sender.awaitSent()
            phone.stopLive()
            receiver.invitationOffset = 8.days
            laptop.startLive()
            val invite = receiver.await { it.ready && it.pending != null }
            receiver.invitations.accept(invite, MASTER_PASSWORD)
            assertEquals(sender.installed().account, receiver.installed().account)
        }

    @Test
    fun acceptanceSurvivesExpiryAndPasswordChange() = lateReply(withdraw = false)

    @Test
    fun withdrawalAfterLocalInstallationDoesNotLoseIntroduction() = lateReply(withdraw = true)

    @Test
    fun lateAcceptancePreservesTheExpiryOfANewerInvitation() = lateReply(withdraw = true, resend = true)

    private fun lateReply(
        withdraw: Boolean,
        resend: Boolean = false,
    ) = p2pScenario(storage = RelayServer.Storage(), requireToken = false) { bed ->
        val phone = bed.app("Phone")
        val laptop = bed.app("Laptop")
        val sender = phone.native
        val receiver = laptop.native
        sender.create()
        link(phone, laptop)
        awaitConverged(phone, laptop)
        val target = sender.await(sender.id) { it.ready && it.key != null }
        laptop.stopLive()
        sender.invitations.send(target, NativeSigningAction.Pair(), NativeApproval.Password(MASTER_PASSWORD))
        val sent = sender.awaitSent()
        phone.stopLive()
        val password = "new test password"
        laptop.resealLink(password)
        laptop.startLive()
        val invite = receiver.await { it.ready && it.pending != null }
        receiver.invitations.accept(invite, password)
        laptop.stopLive()
        val accepted = receiver.invitations.exchange(invite.route, null)
        assertTrue(accepted.outgoing.reply?.statement != null)
        // Control the two mailbox loads to model a lost PUT or relay eviction.
        if (withdraw) sender.invitations.withdraw(sent) else sender.invitationOffset = 8.days
        val closed = sender.invitations.exchange(target.route, null)
        assertNull(closed.outgoing.ack)
        assertNull(closed.outgoing.grant)
        val retry = receiver.invitations.exchange(invite.route, closed.outgoing)
        assertEquals(accepted.outgoing.reply, retry.outgoing.reply)
        if (resend) {
            bed.relay.restart(evictCachedItems = true)
            phone.startLive()
            val next = sender.await(sender.id) { it.ready && it.confirmed && it.key != null }
            sender.invitations.send(next, NativeSigningAction.Pair(), NativeApproval.Password(MASTER_PASSWORD))
            sender.awaitSent()
            phone.stopLive()
            sender.invitationOffset = 8.days
            val expired = sender.invitations.exchange(target.route, null)
            val added = sender.invitations.exchange(target.route, retry.outgoing)
            assertEquals(retry.outgoing.reply?.digest, added.outgoing.ack)
            assertEquals(InvitationRecord.Result.Expired, added.result)
            assertEquals(requireNotNull(expired.outgoing.expiredAt), added.outgoing.expiredAt)
            return@p2pScenario
        }
        val added = sender.invitations.exchange(target.route, retry.outgoing)
        assertEquals(InvitationRecord.Result.Accepted, added.result)
        assertEquals(retry.outgoing.reply?.digest, added.outgoing.ack)
        assertFalse(added.outgoing.rejected)
        assertTrue(added.closed.isEmpty())
        assertNull(added.outgoing.expiredAt)
        val done = receiver.invitations.exchange(invite.route, added.outgoing)
        assertNull(done.outgoing.reply)
        assertNull(done.pendingAcceptance)
        assertFalse(done.missed(requireNotNull(sent.sent).header.expires + 1))
        assertEquals(added, sender.invitations.exchange(target.route, retry.outgoing))
    }

    @Test
    fun originalObserverReevaluatesFutureOffer() =
        p2pScenario(storage = RelayServer.Storage(), requireToken = false) { bed ->
            val phone = bed.app("Phone")
            val laptop = bed.app("Laptop")
            val sender = phone.native
            val receiver = laptop.native
            sender.create()
            link(phone, laptop)
            awaitConverged(phone, laptop)
            val target = sender.await(sender.id) { it.ready && it.key != null }
            laptop.stopLive()
            sender.invitations.send(target, NativeSigningAction.Pair(), NativeApproval.Password(MASTER_PASSWORD))
            sender.awaitSent()
            phone.stopLive()
            val packet = sender.invitations.exchange(target.route, null).outgoing
            val start = requireNotNull(packet.grant).header.created
            receiver.invitationOffset =
                (start - kotlin.time.Clock.System.now().toEpochMilliseconds()).milliseconds - 2.seconds
            receiver.invitations.exchange(target.route.reverse(), packet)
            var future = false
            withTimeout(8.seconds) {
                receiver.invitations.overview().first {
                    val peer = it.peers.single()
                    if (peer.starts != null) {
                        assertEquals(packet.grant, peer.incoming)
                        assertNull(peer.pending)
                        future = true
                    }
                    peer.pending != null
                }
            }
            assertTrue(future)
        }

    @Test
    fun rejectedIntroductionCanReconnectWithoutReplacingLocalEdits() = reconnect(relink = false)

    @Test
    fun reconnectAfterRelinkingKeepsTheLocalDevice() = reconnect(relink = true)

    @Test
    fun reconnectRestoresPriorityAfterALostAcknowledgement() = reconnect(relink = true, lostAck = true)

    private suspend fun P2pE2eDevice.priorityUntil(device: String): Long =
        db.get().bind().nativePeerQueries.getByDeviceId(native.id, Id.parseHex(device).toByteArray())
            .executeAsOne().firstSyncUntil ?: error("Expected first sync priority")

    private suspend fun relinkDevices(
        phone: P2pE2eDevice,
        laptop: P2pE2eDevice,
    ) {
        laptop.unlink()
        phone.unlink()
        phone.startLive()
        laptop.startLive()
        link(phone, laptop)
        awaitConverged(phone, laptop)
        laptop.stopLive()
    }

    private fun reconnect(
        relink: Boolean,
        lostAck: Boolean = false,
    ) = p2pScenario(storage = RelayServer.Storage(), timeout = 75.seconds, requireToken = false) { bed ->
        val phone = bed.app("Phone")
        val laptop = bed.app("Laptop")
        val sender = phone.native
        val receiver = laptop.native
        sender.create()
        link(phone, laptop)
        awaitConverged(phone, laptop)
        val target = sender.await(sender.id) { it.ready && it.key != null }
        val approval = NativeApproval.Password(MASTER_PASSWORD)
        sender.invitations.send(target, NativeSigningAction.Pair(), approval)
        sender.awaitSent()
        phone.stopLive()
        receiver.invitations.refresh()
        val invite = receiver.await { it.ready && it.pending != null }
        receiver.invitations.accept(invite, MASTER_PASSWORD)
        laptop.stopLive()
        val original = receiver.installed()
        val note = receiver.add("Local change")
        val accepted = receiver.invitations.exchange(invite.route, null).outgoing
        val device = requireNotNull(original.device)
        val priority = if (lostAck) {
            sender.invitations.exchange(target.route, accepted)
            phone.priorityUntil(device)
        } else {
            // Model a peer unable to read this version of the introduction.
            val unreadable = accepted.copy(reply = requireNotNull(accepted.reply).copy(statement = ""))
            val rejected = sender.invitations.exchange(target.route, unreadable).outgoing
            assertTrue(rejected.rejected)
            receiver.invitations.exchange(invite.route, rejected)
            val first = receiver.invitations.overview().first().firstSyncs.single()
            assertEquals(FirstSyncState.Rejected, first.state)
            null
        }
        if (relink) relinkDevices(phone, laptop) else phone.startLive()
        val next = sender.await(sender.id) { it.ready && it.confirmed && it.key != null }
        sender.invitations.send(next, NativeSigningAction.Pair(), approval)
        sender.awaitSent()
        phone.stopLive()
        laptop.startLive()
        val retry = receiver.await { it.ready && it.pending != null }
        assertFalse(retry.held)
        assertEquals(original.id, retry.reconnectId)
        assertFalse(retry.needsRelayToken)
        receiver.invitations.accept(retry, MASTER_PASSWORD)
        assertEquals(original.device, receiver.installed().device)
        assertEquals("Local change", receiver.read(note)?.name)
        receiver.await { it.confirmed }
        laptop.stopLive()
        phone.startLive()
        sender.await(sender.id) { it.alreadyAdded }
        if (priority != null) assertTrue(phone.priorityUntil(device) > priority)
    }

    @Test
    fun storageToggleRestoresTheInvitationOnTheSameConnection() =
        p2pScenario(storage = RelayServer.Storage(), timeout = 75.seconds, requireToken = false) { bed ->
            val phone = bed.app("Phone")
            val laptop = bed.app("Laptop")
            val sender = phone.native
            val receiver = laptop.native
            sender.create()
            link(phone, laptop)
            awaitConverged(phone, laptop)
            val target = sender.await(sender.id) { it.ready && it.key != null }
            laptop.stopLive()
            sender.invitations.send(target, NativeSigningAction.Pair(), NativeApproval.Password(MASTER_PASSWORD))
            val sent = sender.awaitSent()

            // The laptop retires both slots before ever fetching the invitation.
            val settings = PutKeyguardNetworkSettingsImpl(P2pMembershipStore(laptop.db))
            val network = laptop.membership().network
            settings(P2pGroupId.AppLink, network.copy(relayStorage = false)).bind()
            laptop.startLive()
            sender.await(sender.id) { !it.ready }
            awaitConverged(phone, laptop)
            assertNull(receiver.invitations.overview().first().peers.single().pending)
            assertTrue(receiver.invitations.hasLinkedDevices.first())
            settings(P2pGroupId.AppLink, network).bind()
            val restored = receiver.await { it.ready && it.pending != null }
            assertEquals(sent.sent, restored.pending)
        }

    @Test
    fun missingHistoryAllowsResendAndBackgroundFetch() = missingHistory(restart = true)

    @Test
    fun refreshDetectsMissingHistoryOnTheSameConnection() = missingHistory(restart = false)

    private fun missingHistory(restart: Boolean) =
        p2pScenario(storage = RelayServer.Storage(), requireToken = false) { bed ->
            val phone = bed.app("Phone")
            val laptop = bed.app("Laptop")
            val sender = phone.native
            val receiver = laptop.native
            sender.create()
            link(phone, laptop)
            awaitConverged(phone, laptop)
            val target = sender.await(sender.id) { it.ready && it.key != null }
            laptop.stopLive()
            // stopLive releases the foreground lease. Wait for that session to finish
            // so the background pass below starts from an offline laptop.
            laptop.status().first { it == null }
            val approval = NativeApproval.Password(MASTER_PASSWORD)
            sender.invitations.send(target, NativeSigningAction.Pair(), approval)
            val sent = sender.awaitSent()
            if (restart) {
                phone.stopLive()
                bed.relay.restart(evictCachedItems = true)
                phone.startLive()
            } else {
                val blob = requireNotNull(sent.sent).header.blob
                bed.relay.withMailbox { mailbox, ticket ->
                    assertIs<RelayMailboxResult.Done>(mailbox.delete(RelayMailboxRef(ticket, MailboxKind.BLOB, blob)))
                }
                sender.invitations.refresh()
            }
            val retry = withTimeout(15.seconds) {
                sender.await(sender.id) { it.result == InvitationRecord.Result.Unavailable && it.ready }
            }
            sender.invitations.send(retry, NativeSigningAction.Pair(), approval)
            sender.awaitSent()
            phone.stopLive()
            laptop.sync()
            withTimeout(30.seconds) { receiver.invitations.overview().first { it.hasPending } }
        }

    @Test
    fun acceptedFirstVaultDoesNotLoseTheSecondInvitationSentToTheSpare() =
        p2pScenario(storage = RelayServer.Storage(), timeout = 75.seconds, requireToken = false) { bed ->
            val phone = bed.app("Phone")
            val laptop = bed.app("Laptop")
            val sender = phone.native
            val receiver = laptop.native
            sender.create()
            val firstId = sender.id
            link(phone, laptop)
            awaitConverged(phone, laptop)
            val first = sender.await(firstId) { it.ready && it.key != null }
            laptop.stopLive()
            val approval = NativeApproval.Password(MASTER_PASSWORD)
            sender.invitations.send(first, NativeSigningAction.Pair(), approval)
            val sent = sender.await(firstId) { it.sent != null && it.confirmed }
            phone.stopLive()
            laptop.startLive()
            val invite = receiver.await { it.ready && it.pending != null }
            receiver.invitations.accept(invite, MASTER_PASSWORD)
            laptop.stopLive()
            // The phone did not receive the first introduction and uses the spare for another vault.
            bed.relay.restart(evictCachedItems = true)
            sender.invitations.withdraw(sent)
            sender.create()
            phone.startLive()
            val second = sender.await(sender.id) { it.ready && it.confirmed && it.key != null }
            sender.invitations.send(second, NativeSigningAction.Pair(), approval)
            val next = sender.awaitSent()
            phone.stopLive()
            laptop.startLive()
            receiver.await { it.ready && it.confirmed }
            laptop.stopLive()
            phone.startLive()
            sender.await(firstId) { it.alreadyAdded && it.confirmed }
            phone.stopLive()
            laptop.startLive()
            val later = receiver.await { it.ready && it.pending != null }
            assertEquals(next.sent, later.pending)
            receiver.invitations.accept(later, MASTER_PASSWORD)
            assertEquals(2, receiver.invitations.overview().first().firstSyncs.size)
        }

    private suspend fun guestCollection(
        host: NativeE2eDevice,
        guest: NativeE2eDevice,
    ): String {
        host.pair(guest, guest = true)
        val collection = host.sharedCollection(guest)
        host.links.exchangeResult(host.id)
        guest.links.exchangeResult(guest.id)
        return collection
    }

    private suspend fun senderWithTablet(
        first: P2pE2eDevice,
        other: P2pE2eDevice,
        tabletFirst: Boolean,
    ): P2pE2eDevice {
        first.native.pair(other.native)
        // Exercise both deterministic tie breaks without relying on random device IDs.
        val lower = checkNotNull(first.native.installed().device) < checkNotNull(other.native.installed().device)
        val sender = if (lower == tabletFirst) other else first
        val previous = if (sender === first) other else first
        previous.stopLive()
        val note = previous.native.add("From tablet")
        previous.native.links.exchangeResult(previous.native.id)
        sender.native.links.exchangeResult(sender.native.id)
        assertEquals("From tablet", sender.native.read(note)?.name)
        return sender
    }

    private fun enroll(
        type: AccountType,
        tabletFirst: Boolean? = null,
        guest: Boolean = false,
    ) = p2pScenario(storage = RelayServer.Storage(), requireToken = false) { bed ->
        val first = bed.app("Phone")
        val laptop = bed.app("Laptop")
        var collection: String? = null
        val phone = when {
            tabletFirst != null -> senderWithTablet(first, bed.app("Tablet"), tabletFirst)
            guest -> first.also { collection = guestCollection(bed.app("Host").native, it.native) }
            else -> first.also { it.native.create(type) }
        }
        val sender = phone.native
        val receiver = laptop.native
        val source = sender.installed()
        if (type == AccountType.Shareable && !guest) collection = sender.sharedCollection()
        val item = sender.add("Already in the vault", collection = collection)
        link(phone, laptop)
        awaitConverged(phone, laptop)
        val target = sender.await(sender.id) { it.ready && it.key != null }
        laptop.stopLive()
        sender.invitations.send(target, NativeSigningAction.Pair(), NativeApproval.Password(MASTER_PASSWORD))
        sender.awaitSent()
        phone.stopLive()
        bed.relay.restart()
        laptop.startLive()
        val invite = receiver.await { it.ready && it.pending != null }
        assertFails { receiver.invitations.accept(invite, "wrong password") }
        receiver.invitations.accept(invite, MASTER_PASSWORD)
        assertFails { receiver.invitations.accept(invite, MASTER_PASSWORD) }
        val token = receiver.installed()
        assertEquals(source.account, token.account)
        assertEquals(source.person, token.person)
        assertTrue(receiver.queuedIntroductionFor(requireNotNull(source.device)))
        assertNotEquals(source.device, token.device)
        assertTrue(token.installedBeforePeer)
        receiver.checkFirstSync(token, phone.name, requireNotNull(invite.pending).header.name)
        assertTrue(receiver.await(receiver.id) { it.ready }.alreadyAdded)
        assertNull(receiver.read(item))
        val published = receiver.invitations.overview().first { !it.hasPending && it.peers.single().confirmed }
        assertEquals(FirstSyncState.AwaitingConfirmation, published.firstSyncs.single().state)
        laptop.stopLive()
        phone.startLive()
        val added = sender.await(sender.id) { it.result == InvitationRecord.Result.Accepted && it.confirmed }
        assertTrue(added.alreadyAdded)
        assertFails {
            val approval = NativeApproval.Password(MASTER_PASSWORD)
            sender.invitations.send(added, NativeSigningAction.Pair(), approval)
        }
        phone.stopLive()
        sender.links.exchangeResult(sender.id)
        receiver.links.exchangeResult(receiver.id)
        assertEquals("Already in the vault", receiver.read(item)?.name)
        assertTrue(receiver.invitations.overview().first().firstSyncs.isEmpty())
    }

    private suspend fun NativeE2eDevice.checkFirstSync(
        token: NativeAccountToken,
        sender: String,
        vault: String,
    ) {
        assertEquals(NativeAccountToken.Invitation(sender, vault), token.invitation)
        val accepted = invitations.overview().first()
        assertFalse(accepted.hasPending)
        val firstSync = accepted.firstSyncs.single()
        assertEquals(sender, firstSync.sender)
        assertEquals(vault, firstSync.name)
        assertEquals(token.type, firstSync.type)
    }

    private suspend fun NativeE2eDevice.awaitSent() = await(id) { it.sent != null && it.confirmed }

    private suspend fun NativeE2eDevice.await(
        account: String? = null,
        condition: (VaultDestination) -> Boolean,
    ): VaultDestination = invitations.overview(account)
        .first { it.peers.singleOrNull()?.let(condition) == true }
        .peers.single()
}
