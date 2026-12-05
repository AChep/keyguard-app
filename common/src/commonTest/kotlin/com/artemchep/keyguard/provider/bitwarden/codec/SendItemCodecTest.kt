package com.artemchep.keyguard.provider.bitwarden.codec

import com.artemchep.keyguard.common.service.crypto.AsymmetricCryptoKey
import com.artemchep.keyguard.common.service.serialization.createApplicationJson
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenSend
import com.artemchep.keyguard.crypto.NativeCipherEncryptor
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenAccountCrypto
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenKeyring
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenSymmetricKey
import com.artemchep.keyguard.provider.bitwarden.crypto.EncStringCodec
import com.artemchep.keyguard.provider.bitwarden.entity.SendEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SendTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.of
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class SendItemCodecTest {
    private val base64Service = Base64ServiceImpl()
    private val cryptoGenerator = NativeCryptoGenerator()
    private val json = createApplicationJson()

    private val codec = EncStringCodec(
        cipherEncryptor = NativeCipherEncryptor(
            cryptoGenerator = cryptoGenerator,
            base64Service = base64Service,
        ),
        base64Service = base64Service,
    )

    private fun crypto(account: BitwardenItemSendTestVectors.Account) = BitwardenAccountCrypto(
        codec = codec,
        keyring = BitwardenKeyring(
            userKey = BitwardenSymmetricKey.of(base64Service.decode(account.userKey)),
            // Sends never use the private key.
            privateKey = AsymmetricCryptoKey(ByteArray(0)),
            organizationKeys = emptyMap(),
            securityVersion = account.securityVersion,
        ),
    )

    private fun decode(
        account: BitwardenItemSendTestVectors.Account,
        entity: SendEntity,
    ): BitwardenSend = crypto(account).decodeSend(
        cryptoGenerator = cryptoGenerator,
        accountId = "account",
        sendId = "send",
        entity = entity,
    )

    private fun entity(send: BitwardenItemSendTestVectors.Send): SendEntity =
        json.decodeFromString(send.json)

    @Test
    fun `item sends of an account that predates encryption v2 open`() {
        assertFixtureItems(BitwardenItemSendTestVectors.V1)
    }

    @Test
    fun `item sends of an account of encryption v2 open`() {
        assertFixtureItems(BitwardenItemSendTestVectors.V2)
    }

    private fun assertFixtureItems(account: BitwardenItemSendTestVectors.Account) {
        val sends = account.sends.map { decode(account, entity(it)) }
        sends.zip(account.sends).forEach { (send, vector) ->
            assertEquals(BitwardenSend.Type.Item, send.type)
            assertEquals(BitwardenSend.AuthType.Email, send.authType)
            assertEquals(listOf("recipient@keyguard.test", "second@keyguard.test"), send.emails)
            val item = assertNotNull(send.item)
            assertEquals(vector.itemId, item.itemId)
            assertEquals(vector.itemId, item.cipher?.cipherId)
            assertTrue(send.name.orEmpty().isNotBlank())
        }
        val items = sends.mapNotNull { it.item?.cipher }.associateBy { it.type }

        val login = items.getValue(BitwardenCipher.Type.Login)
        assertEquals("Fixture login", login.name)
        assertEquals("Fixture notes", login.notes)
        assertEquals("fixture-user", login.login?.username)
        assertEquals("fixture-password-1", login.login?.password)
        assertEquals("KEYGUARDFIXTURE2", login.login?.totp)
        assertEquals(listOf("https://keyguard.test/login"), login.login?.uris?.map { it.uri })
        assertEquals(
            listOf(
                Triple("fixture-text", "text value", BitwardenCipher.Field.Type.Text),
                Triple("fixture-hidden", "hidden value", BitwardenCipher.Field.Type.Hidden),
                Triple("fixture-flag", "true", BitwardenCipher.Field.Type.Boolean),
            ),
            login.fields.map { Triple(it.name, it.value, it.type) },
        )
        // A send copies no passkeys and no password history.
        assertEquals(emptyList(), login.login?.fido2Credentials)
        assertEquals(emptyList(), login.passwordHistory)

        val note = items.getValue(BitwardenCipher.Type.SecureNote)
        assertEquals("Fixture note", note.name)
        assertEquals("Fixture note body", note.notes)

        val card = items.getValue(BitwardenCipher.Type.Card)
        assertEquals("Fixture card", card.name)
        assertEquals("Fixture Holder", card.card?.cardholderName)
        assertEquals("4111111111111111", card.card?.number)
        assertEquals("Visa", card.card?.brand)
        assertEquals("12", card.card?.expMonth)
        assertEquals("2030", card.card?.expYear)
        assertEquals("123", card.card?.code)

        val identity = items.getValue(BitwardenCipher.Type.Identity)
        assertEquals("Fixture identity", identity.name)
        assertEquals("Fixture", identity.identity?.firstName)
        assertEquals("Person", identity.identity?.lastName)
        assertEquals("person@keyguard.test", identity.identity?.email)
    }

    @Test
    fun `an item that can not be opened leaves the rest of the send readable`() {
        val account = BitwardenItemSendTestVectors.V1
        val vector = account.sends.first()
        val original = entity(vector)
        val unsupported = original.copy(
            data = original.data?.copy(
                data = JsonPrimitive("""{"format_version":2,"wrapped_cek":"x","envelope":"y"}"""),
            ),
        )

        val send = decode(account, unsupported)

        val item = assertNotNull(send.item)
        assertNull(item.cipher)
        assertEquals(vector.itemId, item.itemId)
        assertEquals(decode(account, original).name, send.name)
    }

    @Test
    fun `a sealed item sent as an object reads the same as one sent as a string`() {
        val account = BitwardenItemSendTestVectors.V1
        val original = entity(account.sends.first())
        val sealed = (original.data?.data as JsonPrimitive).content
        val asObject = original.copy(
            data = original.data?.copy(
                data = json.parseToJsonElement(sealed) as JsonObject,
            ),
        )

        val expected = decode(account, original).item?.cipher
        val actual = decode(account, asObject).item?.cipher

        assertNotNull(actual)
        assertEquals(expected, actual)
    }

    @Test
    fun `item sends are never encoded`() {
        assertFailsWith<IllegalArgumentException> {
            SendTypeEntity.of(BitwardenSend.Type.Item)
        }
    }
}
