package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DWatchtowerAlertType
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.home.vault.util.aggregateCipherTags
import com.artemchep.keyguard.feature.home.vault.util.watchtowerAlertsRequest
import com.artemchep.keyguard.feature.home.vault.util.watchtowerAlertsShown
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestPasswordStrength
import com.artemchep.keyguard.provider.bitwarden.usecase.ChangeCipherTagsByIdImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.PatchWatchtowerAlertCipherImpl
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStrictJson
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * The dialogs opened on several items, tags and Watchtower alerts: in a native row they change
 * only what their user changed, read back from the stored bytes; the other kinds get the whole
 * list, as today. Each call ends with the fixture's check against a rebuild.
 */
class NativeAccountDialogsTest {
    private val harness = NativeCommandsHarness()
    private val account = harness.account
    private val ids = ItemIds(account.primitives)
    private val tags = ChangeCipherTagsByIdImpl(harness.modifyCipherById)
    private val alerts = PatchWatchtowerAlertCipherImpl(harness.modifyCipherById)

    private fun withTags(
        name: String,
        vararg names: String,
    ) = noteRow(name).copy(tags = names.map { BitwardenCipher.Tag(it) })

    private fun withIgnored(
        name: String,
        vararg types: BitwardenCipher.IgnoreAlertType,
    ) = noteRow(name).copy(ignoredAlerts = types.associateWith { BitwardenCipher.IgnoreAlertData(IGNORED_AT) })

    /** The item [cipherId] as the screens read it: of the native account, or of the KeePass one. */
    private fun secretOf(cipherId: String): DSecret = runBlocking {
        val row = checkNotNull(account.database.cipherQueries.getByCipherId(cipherId).executeAsOneOrNull())
        row.data_.toDomain(UploadTestPasswordStrength, revision = row.dataRevCounter)
    }

    private fun rowOf(cipherId: String): BitwardenCipher =
        checkNotNull(account.database.cipherQueries.getByCipherId(cipherId).executeAsOneOrNull()).data_

    private fun tagId(
        cipherId: String,
        name: String,
    ) = ids.tag(account.collection, checkNotNull(ItemIds.item(cipherId)), name)

    @Test
    fun `the tags dialog on several items adds and takes out, in a native row, only what its user changed`() =
        runBlocking<Unit> {
            val first = harness.add(withTags("First", "work", "home"))
            val second = harness.add(withTags("Second", "home"))
            val other = harness.addKeePass("keepass", withTags("Other", "x"))
            val ciphers = listOf(first, second, other).map { secretOf(it.cipherId) }
            val opened = aggregateCipherTags(ciphers)
            assertEquals(listOf("home", "work", "x"), opened)
            // Its user takes out "work" and adds "travel".
            val ended = listOf("home", "x", "travel")

            val signed = harness.signed {
                tags.fromDialog(
                    cipherIdsToTags = ciphers.associate { it.id to ended },
                    opened = opened,
                    reads = ciphers.associate { it.id to it.revision },
                ).bind()
            }
            val known = setOf(
                tagId(first.cipherId, "work"),
                tagId(first.cipherId, "travel"),
                tagId(second.cipherId, "travel"),
            )
            signed.assertParts(
                set = setOf("/tags/${tagId(first.cipherId, "travel")}", "/tags/${tagId(second.cipherId, "travel")}"),
                deleted = setOf("/tags/${tagId(first.cipherId, "work")}"),
                known = known,
            )
            assertEquals(setOf("home", "travel"), rowOf(first.cipherId).tags.map { it.name }.toSet())
            assertEquals(setOf("home", "travel"), rowOf(second.cipherId).tags.map { it.name }.toSet())
            // The other kinds get the whole list, as today.
            assertEquals(ended, rowOf(other.cipherId).tags.map { it.name })
        }

    @Test
    fun `the alerts dialog on several items gives a native row only the switches its user flipped`() =
        runBlocking<Unit> {
            val duplicate = BitwardenCipher.IgnoreAlertType.DUPLICATE
            val pwned = BitwardenCipher.IgnoreAlertType.PWNED_PASSWORD
            val first = harness.add(withIgnored("First", duplicate))
            val second = harness.add(withIgnored("Second"))
            val other = harness.addKeePass("keepass", withIgnored("Other", duplicate))
            val ciphers = listOf(first, second, other).map { secretOf(it.cipherId) }
            val shown = watchtowerAlertsShown(ciphers)
            assertEquals(true, shown[DWatchtowerAlertType.DUPLICATE], "On for any.")
            // Its user turns the alert of a pwned password off, and leaves the rest.
            val checked = shown.entries.associate { (type, on) ->
                type.name to (on && type != DWatchtowerAlertType.PWNED_PASSWORD)
            }

            val signed = harness.signed {
                alerts(watchtowerAlertsRequest(ciphers, shown, checked)).bind()
            }
            signed.assertParts(setOf("/ignoredAlerts/${alertName(pwned)}"))
            assertEquals(2, signed.size, "One view's entry for each native item.")
            assertEquals(setOf(duplicate, pwned), rowOf(first.cipherId).ignoredAlerts.keys)
            assertEquals(IGNORED_AT, rowOf(first.cipherId).ignoredAlerts.getValue(duplicate).createdAt)
            assertEquals(setOf(pwned), rowOf(second.cipherId).ignoredAlerts.keys)
            // The other kinds get every switch, as today: the alert it ignored is on again.
            assertEquals(setOf(pwned), rowOf(other.cipherId).ignoredAlerts.keys)
        }

    @Test
    fun `with one item selected the dialogs give what they gave before, for every kind`() = runBlocking<Unit> {
        val duplicate = BitwardenCipher.IgnoreAlertType.DUPLICATE
        val row = { name: String ->
            withTags(name, "work", "home ").copy(
                ignoredAlerts = mapOf(duplicate to BitwardenCipher.IgnoreAlertData(IGNORED_AT)),
            )
        }
        // Two items alike of each kind: one through the call as it was, one through the dialog's.
        val pairs = listOf(
            harness.add(row("Native")).cipherId to harness.add(row("Native")).cipherId,
            harness.addKeePass("keepass", row("KeePass")).cipherId to
                harness.addKeePass("keepass-2", row("KeePass")).cipherId,
        )
        pairs.forEach { (asBefore, throughDialog) ->
            val before = secretOf(asBefore)
            val dialog = secretOf(throughDialog)
            val ended = listOf("home", "travel")
            tags.withReads(mapOf(before.id to ended), mapOf(before.id to before.revision)).bind()
            tags.fromDialog(
                cipherIdsToTags = mapOf(dialog.id to ended),
                opened = aggregateCipherTags(listOf(dialog)),
                reads = mapOf(dialog.id to dialog.revision),
            ).bind()
            assertEquals(
                rowOf(asBefore).tags.map { it.name }.toSet(),
                rowOf(throughDialog).tags.map { it.name }.toSet(),
            )

            val checked = watchtowerAlertsShown(listOf(dialog)).entries.associate { (type, on) ->
                type.name to (on != (type == DWatchtowerAlertType.PWNED_PASSWORD))
            }
            val asItWas = watchtowerAlertsRequest(listOf(before), watchtowerAlertsShown(listOf(before)), checked)
            alerts(asItWas.copy(opened = null)).bind()
            alerts(watchtowerAlertsRequest(listOf(dialog), watchtowerAlertsShown(listOf(dialog)), checked)).bind()
            assertEquals(rowOf(asBefore).ignoredAlerts.keys, rowOf(throughDialog).ignoredAlerts.keys)
        }
        account.checkAgainstRebuild(account.now)
    }

    private fun alertName(type: BitwardenCipher.IgnoreAlertType): String =
        NativeStrictJson.encodeToString(BitwardenCipher.IgnoreAlertType.serializer(), type).trim('"')

    private companion object {
        val IGNORED_AT: Instant = Instant.parse("2026-11-01T00:00:00Z")
    }
}
