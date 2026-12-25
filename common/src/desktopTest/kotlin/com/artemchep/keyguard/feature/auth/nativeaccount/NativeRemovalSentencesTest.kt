package com.artemchep.keyguard.feature.auth.nativeaccount

import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.CutOffsLeftOut
import com.artemchep.keyguard.feature.nativeaccount.write.KeysPlan
import com.artemchep.keyguard.feature.nativeaccount.write.LeftOut
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalPlan
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.host.NativeCutDevice
import com.artemchep.keyguard.provider.nativeaccount.host.NativeRemovalOutcome
import com.artemchep.keyguard.provider.nativeaccount.host.NativeRemovalPreview
import com.artemchep.keyguard.provider.nativeaccount.host.NativeValueNotReceived
import com.artemchep.keyguard.provider.nativeaccount.host.mark
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * The sentences of a removal's preview: each appears exactly where its fact
 * holds in the preview the command's own function gives, and nowhere else.
 */
@Suppress("TooManyFunctions") // One test for each sentence.
class NativeRemovalSentencesTest {
    private fun id(byte: Int) = Id.of(ByteArray(32) { byte.toByte() })

    private val host = id(1)
    private val ann = id(2)
    private val hostDevice = id(3)
    private val annDevice = id(4)
    private val family = id(5)
    private val arrivedAt = Instant.fromEpochMilliseconds(1_000)

    private val people = listOf(
        NativePerson(host, "Host", isHost = true, isOwn = true, active = true, emptyList(), emptyList()),
        NativePerson(ann, "Ann", isHost = false, isOwn = false, active = true, emptyList(), emptyList()),
    )

    /** A preview in which nothing any sentence tells holds. */
    private fun preview(
        target: RemovalTarget = RemovalTarget.PersonRemove(ann),
        devices: List<NativeCutDevice> = emptyList(),
        notReceived: List<NativeValueNotReceived> = emptyList(),
        mayKeep: List<Id> = emptyList(),
        readersAfter: Map<Id, List<Id>> = emptyMap(),
        leftOut: LeftOut = LeftOut(emptyList(), emptyList(), CutOffsLeftOut.None),
        rekeys: Boolean = false,
        enrolsAnother: Boolean = false,
    ) = NativeRemovalPreview(
        target = target,
        mark = RemovalPlan(
            target = target,
            last = emptyList(),
            cuts = emptyList(),
            keys = KeysPlan.None,
            leftOut = leftOut,
            emptyChains = emptyList(),
            prev = emptyList(),
            size = 0,
        ).mark(NativeRemovalOutcome(readersAfter, mayKeep, rekeys)),
        devices = devices,
        notReceived = notReceived,
        mayKeep = mayKeep,
        readersAfter = readersAfter,
        leftOut = leftOut,
        emptyChains = emptyList(),
        rekeys = rekeys,
        enrolsAnother = enrolsAnother,
    )

    private fun sentences(preview: NativeRemovalPreview) = nativeRemovalSentences(preview, people)

    private inline fun <reified T : NativeRemovalSentence> List<NativeRemovalSentence>.of() = filterIsInstance<T>()

    @Test
    fun `nothing holds, nothing is said`() {
        assertEquals(emptyList(), sentences(preview()))
    }

    @Test
    fun `the newest change held from a device, where this device holds one`() {
        val held = NativeCutDevice(annDevice, ann, newest = id(9), arrivedAt = arrivedAt)
        val none = NativeCutDevice(hostDevice, host, newest = null, arrivedAt = null)
        val said = sentences(preview(devices = listOf(held, none)))
        val newest = said.of<NativeRemovalSentence.Newest>()
        assertEquals(listOf(NativeRemovalSentence.Newest(annDevice, ann, arrivedAt)), newest)
    }

    @Test
    fun `that this device holds nothing of a device, where it holds nothing`() {
        val held = NativeCutDevice(annDevice, ann, newest = id(9), arrivedAt = arrivedAt)
        val none = NativeCutDevice(hostDevice, host, newest = null, arrivedAt = null)
        val said = sentences(preview(devices = listOf(held, none)))
        val noneHeld = said.of<NativeRemovalSentence.NoneHeld>()
        assertEquals(listOf(NativeRemovalSentence.NoneHeld(hostDevice, host)), noneHeld)
    }

    @Test
    fun `how many changes have values that never arrived, where any`() {
        val missing = listOf(
            NativeValueNotReceived(id(10), annDevice, family, id(11)),
            NativeValueNotReceived(id(12), annDevice, family, id(13)),
        )
        assertEquals(listOf(NativeRemovalSentence.NotReceived(2)), sentences(preview(notReceived = missing)))
    }

    @Test
    fun `which collections the removed side may keep a copy of, where any`() {
        val said = sentences(preview(mayKeep = listOf(family)))
        assertEquals(listOf(NativeRemovalSentence.MayKeep(listOf(family))), said)
    }

    @Test
    fun `who reads each collection afterwards, where a key is renewed`() {
        val readers = mapOf(family to listOf(host))
        assertEquals(
            listOf(NativeRemovalSentence.ReadersAfter(family, listOf(host))),
            sentences(preview(readersAfter = readers)),
        )
    }

    @Test
    fun `that statements for keys follow, where they do`() {
        assertEquals(listOf(NativeRemovalSentence.Rekeys), sentences(preview(rekeys = true)))
    }

    @Test
    fun `that part of what was written is left out, where a cut-off or a device is`() {
        val chain = ChainId(annDevice, id(14))
        listOf(
            LeftOut(emptyList(), emptyList(), CutOffsLeftOut(listOf(chain), emptyList(), emptyList())),
            LeftOut(emptyList(), emptyList(), CutOffsLeftOut(emptyList(), listOf(id(15)), emptyList())),
            LeftOut(emptyList(), emptyList(), CutOffsLeftOut.None, devices = listOf(annDevice)),
        ).forEach { leftOut ->
            val said = sentences(preview(leftOut = leftOut))
            assertEquals(listOf(NativeRemovalSentence.LeftOutChanges), said, "$leftOut")
        }
    }

    @Test
    fun `omitting an ancestor hint does not exclude history`() {
        val hints = CutOffsLeftOut(emptyList(), emptyList(), listOf(id(16)))
        val leftOut = LeftOut(emptyList(), emptyList(), hints)
        assertEquals(emptyList(), sentences(preview(leftOut = leftOut)))
    }

    @Test
    fun `that keys are left out, where a keybox or a declaration is`() {
        listOf(
            LeftOut(listOf(ann), emptyList(), CutOffsLeftOut.None),
            LeftOut(emptyList(), listOf(family), CutOffsLeftOut.None),
        ).forEach { leftOut ->
            assertEquals(listOf(NativeRemovalSentence.LeftOutKeys), sentences(preview(leftOut = leftOut)), "$leftOut")
        }
    }

    @Test
    fun `that a guest's person enrols another device, for a guest's device cut and not the host's`() {
        val guests = NativeCutDevice(annDevice, ann, newest = null, arrivedAt = null)
        val cutGuest = preview(RemovalTarget.DeviceCut(annDevice), devices = listOf(guests), enrolsAnother = true)
        val said = sentences(cutGuest).of<NativeRemovalSentence.EnrolsAnother>()
        assertEquals(listOf(NativeRemovalSentence.EnrolsAnother), said)

        val hosts = NativeCutDevice(hostDevice, host, newest = null, arrivedAt = null)
        val cutHost = preview(RemovalTarget.DeviceCut(hostDevice), devices = listOf(hosts), enrolsAnother = true)
        assertEquals(emptyList(), sentences(cutHost).of<NativeRemovalSentence.EnrolsAnother>())
        // A preview that says no other device can be enrolled says nothing of it.
        val removed = preview(RemovalTarget.DeviceCut(annDevice), devices = listOf(guests), enrolsAnother = false)
        assertEquals(emptyList(), sentences(removed).of<NativeRemovalSentence.EnrolsAnother>())
    }
}
