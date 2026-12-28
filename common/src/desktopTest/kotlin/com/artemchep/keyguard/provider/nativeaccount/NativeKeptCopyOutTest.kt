package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostSigner
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import kotlinx.coroutines.runBlocking
import kotlinx.io.Buffer
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * "Copy" out of a kept copy: the app's existing copy of an
 * item into another account works from a kept copy's row, with the values that are current. Into
 * another account the attachments do not go along (`CopyCipherByIdImpl`): the copy has none, and
 * the kept copy keeps its file, which still opens from its row.
 */
class NativeKeptCopyOutTest {
    private val writers = NativeWritersHarness()
    private val harness = writers.harness
    private val account = harness.account

    @Test
    fun `a kept copy's row copies into another account with its current values, and its file stays with the copy`() =
        runBlocking<Unit> {
            harness.addKeePass("keepass", noteRow("Other"))
            val bytes = Random(21).nextBytes(4_000)
            val sealed = harness.blobs.seal(account.accountId, Buffer().apply { write(bytes) })
            val row = loginRow("Bank").copy(
                notes = "pin",
                attachments = listOf(
                    BitwardenCipher.Attachment.Remote(
                        id = newCipherId(),
                        url = sealed.url,
                        fileName = "statement.pdf",
                        keyBase64 = sealed.keyBase64,
                        size = sealed.fileSize,
                    ),
                ),
            )
            account.saved(NativeChange.NewItem(row))
            harness.blobs.release(listOf(sealed))
            sealed.fileKey.fill(0)
            val source = harness.stored(row.cipherId)
            assertEquals(1, source.attachments.size)
            // The device removes itself: it stops, and keeps a copy of its collection.
            val answer = account.database.transactionWithResult {
                NativeHostSigner(testNativeCrypto).removeDevice(
                    database = account.database,
                    accountId = account.accountId,
                    device = Id.parseHex(checkNotNull(account.token.device)),
                    lost = false,
                    seed = account.draft.secrets.personSigningSeed.copyOf(),
                    now = account.now,
                )
            }
            assertIs<NativeHostAnswer.Signed>(answer, "$answer")
            account.checkAgainstRebuild(account.now)
            assertNull(account.cipher(source.cipherId))
            val item = checkNotNull(ItemIds.item(source.cipherId))
            val keptId = account.rows(
                "SELECT rowId FROM nativeCopyRow WHERE accountId = ? AND collection = x'${account.collection}' " +
                    "AND item = x'$item'",
                1,
            ).single()
            val kept = assertNotNull(account.cipher(keptId)).data_
            val file = assertIs<BitwardenCipher.Attachment.Remote>(kept.attachments.single())

            harness.signed {
                writers.copyCipher(mapOf(keptId to writers.ownership("keepass"))).bind()
            }
            val copy = account.database.cipherQueries.get().executeAsList()
                .map { it.data_ }
                .single { it.accountId == "keepass" && it.name == "Bank" }
            assertEquals(kept.login?.password, copy.login?.password)
            assertEquals("pin", copy.notes)
            assertEquals(BitwardenCipher.Type.Login, copy.type)
            // The file does not go along into another account; the kept copy keeps it.
            assertEquals(emptyList(), copy.attachments)
            assertEquals(kept, account.cipher(keptId)?.data_, "The copy stays as it is.")
            val blob = checkNotNull(nativeBlobIdOf(file.url))
            val key = kotlin.io.encoding.Base64.decode(checkNotNull(file.keyBase64))
            val opened = harness.blobs.open(account.accountId, blob, key).buffered().use { it.readByteArray() }
            assertContentEquals(bytes, opened)
        }
}
