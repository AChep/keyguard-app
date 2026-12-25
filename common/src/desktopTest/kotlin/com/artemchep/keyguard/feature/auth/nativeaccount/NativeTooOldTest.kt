package com.artemchep.keyguard.feature.auth.nativeaccount

import com.artemchep.keyguard.common.exception.NativeSaveRefusedException
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingFailure
import com.artemchep.keyguard.feature.nativeaccount.write.StatementRefusal
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingError
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.pairing.toRecoveryStep
import com.artemchep.keyguard.provider.nativeaccount.pairing.toStep
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import com.artemchep.keyguard.provider.nativeaccount.share.createCollection
import com.artemchep.keyguard.provider.nativeaccount.share.grant
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.laterBuildSettings
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.error_native_refused_too_old
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * What a person is told where this version of the app is too old for a native account: the
 * account's screen sets its one notice and offers nothing that signs; a save, a command and a
 * pairing refused for it say so.
 */
class NativeTooOldTest {
    private fun SyncDevice.offers(): NativeAccountOffers = runBlocking {
        val people = NativeAccountPeople(manager, testNativeCrypto)
        nativeAccountOffers(
            token = token,
            people = people.people(accountId).first(),
            thisDevice = people.thisDevice(accountId).first(),
            kept = emptyList(),
            kitWaits = true,
        )
    }

    private fun SyncDevice.sharingPeople(): List<NativePerson> = runBlocking {
        nativeSharingPeople(token, NativeAccountPeople(manager, testNativeCrypto).people(accountId).first())
    }

    @Test
    fun `below the minimum the account's screen sets its notice and offers nothing that signs`() {
        val h1 = shareableHost("H1")
        val family = h1.createCollection("Family")
        val h2 = pairDevice(h1, "H2")
        val ann = inviteGuest(h1, "Ann")
        assertIs<NativeHostAnswer.Signed>(h1.grant(family, ann.person, GrantLevel.Edit))
        settle(listOf(h1, h2))
        val before = h2.offers()
        assertFalse(before.tooOld)
        assertTrue(before.helpsRecover)

        takeByHand(h2, h1, Bundle(statements = listOf(h1.laterBuildSettings(2uL))))
        val offers = h2.offers()
        assertTrue(offers.tooOld)
        // Its devices are the devices screen's (NativeAccountDevicesStateProducerTest), its people the
        // people screen's (NativeAccountPeopleStateProducerTest).
        assertFalse(offers.helpsRecover)
        // What makes no object stays: a waiting kit's code.
        assertTrue(offers.showsKit)
        // The sharing still shows its people; the collections' card makes none (NativeCollectionsStateProducerTest).
        assertEquals(listOf(h2.person, ann.person), h2.sharingPeople().map { it.id })
    }

    @Test
    fun `a save, a command and a pairing refused for an app too old say so`() {
        assertEquals(
            Res.string.error_native_refused_too_old,
            nativeHostAnswerMessage(NativeHostAnswer.Refused(StatementRefusal.BelowMinimum)),
        )
        assertEquals(
            TextHolder.Res(Res.string.error_native_refused_too_old),
            NativeSaveRefusedException(NativeRefusal.BelowMinimum).title,
        )
        // A pairing: this device needs a newer version of the app, on either side.
        assertEquals(KeyguardPairingError.UPDATE_REQUIRED, PairingFailure.BelowMinimum.toStep().reason)
        assertEquals(KeyguardPairingError.UPDATE_REQUIRED, PairingFailure.BelowMinimum.toRecoveryStep().reason)
    }
}
