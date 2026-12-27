package com.artemchep.keyguard.feature.home.vault.apple

import com.artemchep.keyguard.test.environmentPayload
import androidx.compose.ui.text.AnnotatedString
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.PasswordStrength
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.feature.attachments.SelectableItemState
import com.artemchep.keyguard.feature.environments.EnvironmentDefinition
import com.artemchep.keyguard.feature.environments.EnvironmentFieldReference
import com.artemchep.keyguard.feature.environments.EnvironmentPayload
import com.artemchep.keyguard.feature.environments.EnvironmentValueSource
import com.artemchep.keyguard.feature.environments.EnvironmentVariable
import com.artemchep.keyguard.feature.home.vault.model.VaultItem2
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.test.testCopyText
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Instant
import com.artemchep.keyguard.ui.theme.toColor

class VaultRowCacheTest {
    private val copyText = testCopyText()

    private fun secret(
        id: String,
        name: String = "Item $id",
    ) = createSecret(
        id = id,
        name = name,
        accountId = "account",
        login = DSecret.Login(
            username = "user@example.com",
        ),
        revisionDate = Instant.fromEpochMilliseconds(1_000_000L),
        createdDate = null,
    )

    private fun dummyItem(secret: DSecret) = VaultItem2.Item(
        id = secret.id,
        source = secret,
        accentLight = secret.accentLight.toColor(),
        accentDark = secret.accentDark.toColor(),
        accountId = secret.accountId,
        groupId = null,
        revisionDate = secret.revisionDate,
        createdDate = secret.createdDate,
        password = null,
        passwordRevisionDate = null,
        score = null,
        type = secret.type.name,
        folderId = secret.folderId,
        icon = VaultItemIcon.TextIcon(text = "IT"),
        feature = VaultItem2.Item.Feature.None,
        copyText = copyText,
        token = null,
        passwords = persistentListOf(),
        passkeys = persistentListOf(),
        attachments2 = persistentListOf(),
        title = AnnotatedString(secret.name),
        text = null,
        favourite = secret.favorite,
        attachments = false,
        action = VaultItem2.Item.Action.None,
        localStateSource = VaultItem2.Item.LocalStateSource.PerItem(
            MutableStateFlow(
                VaultItem2.Item.LocalState(
                    openedState = VaultItem2.Item.OpenedState(isOpened = false),
                    selectableItemState = SelectableItemState(
                        selecting = false,
                        selected = false,
                        onClick = null,
                        onLongClick = null,
                    ),
                ),
            ),
        ),
    )

    private inner class Fixture(
        val logs: MutableList<String> = mutableListOf(),
    ) {
        var rebuildCount = 0
            private set

        val cache = VaultRowCache(
            rebuild = { secret ->
                rebuildCount += 1
                CachedRow(
                    fingerprint = 0L,
                    item = dummyItem(secret),
                )
            },
            log = { message -> logs += message },
        )
    }

    @Test
    fun `a kept copy label change rebuilds only its row`() {
        val fixture = Fixture()
        val first = secret("one")
        val other = secret("two")
        val epochs = FingerprintEpochs()
        fixture.cache.reconcile(listOf(first, other), epochs)
        val next = fixture.cache.reconcile(listOf(first.copy(isKeptCopy = !first.isKeptCopy), other), epochs)
        assertEquals(1, next.rebuiltCount)
    }

    @Test
    fun `unchanged inputs rebuild nothing and reuse row instances`() {
        val fixture = Fixture()
        val secrets = (0 until 10).map { secret("id$it") }
        val epochs = FingerprintEpochs()

        val first = fixture.cache.reconcile(secrets, epochs)
        assertEquals(10, first.rebuiltCount)
        assertEquals(10, fixture.rebuildCount)

        val second = fixture.cache.reconcile(secrets, epochs)
        assertEquals(0, second.rebuiltCount)
        assertTrue(second.changedIds.isEmpty())
        assertEquals(10, fixture.rebuildCount)
        for (i in secrets.indices) {
            assertSame(
                first.rows[i], second.rows[i],
                "an unchanged row must be the exact cached instance",
            )
        }
    }

    @Test
    fun `a single field change rebuilds exactly that row`() {
        val fixture = Fixture()
        val secrets = (0 until 10).map { secret("id$it") }
        val epochs = FingerprintEpochs()
        fixture.cache.reconcile(secrets, epochs)

        val mutated = secrets.toMutableList()
        mutated[3] = mutated[3].copy(name = "Renamed")
        val result = fixture.cache.reconcile(mutated, epochs)
        assertEquals(1, result.rebuiltCount)
        assertEquals(setOf("id3"), result.changedIds)
        assertEquals(11, fixture.rebuildCount)
    }

    @Test
    fun `an epoch bump rebuilds every row`() {
        val fixture = Fixture()
        val secrets = (0 until 10).map { secret("id$it") }
        val epochs = FingerprintEpochs()
        fixture.cache.reconcile(secrets, epochs)

        for (bumped in listOf(
            epochs.copy(config = 1L),
            epochs.copy(org = 1L),
            epochs.copy(locale = 1L),
        )) {
            val freshFixture = Fixture()
            freshFixture.cache.reconcile(secrets, epochs)
            val result = freshFixture.cache.reconcile(secrets, bumped)
            assertEquals(10, result.rebuiltCount, "epoch $bumped must rebuild all rows")
            assertEquals(secrets.map { it.id }.toSet(), result.changedIds)
        }
    }

    @Test
    fun `evicted ids are rebuilt when they come back`() {
        val fixture = Fixture()
        val secrets = (0 until 6).map { secret("id$it") }
        val epochs = FingerprintEpochs()
        fixture.cache.reconcile(secrets, epochs)

        val subset = secrets.filter { it.id != "id4" }
        val dropped = fixture.cache.reconcile(subset, epochs)
        assertEquals(0, dropped.rebuiltCount)

        val restored = fixture.cache.reconcile(secrets, epochs)
        assertEquals(setOf("id4"), restored.changedIds)
    }

    @Test
    fun `fingerprints are stable across runs and structurally equal copies`() {
        val epochs = FingerprintEpochs(config = 7L, org = 3L, locale = 1L)
        val a = secret("id0")
        assertEquals(fingerprintOf(a, epochs), fingerprintOf(a, epochs))
        assertEquals(
            fingerprintOf(a, epochs),
            fingerprintOf(a.copy(), epochs),
            "a structurally equal copy must fingerprint identically",
        )
        // Every input has a value, and no value is shared between the two items.
        for ((name, extractor) in vaultRowFingerprintInputs) {
            assertNotNull(extractor(filledSecret()), "the filled item must have a value for '$name'")
            assertEquals(
                extractor(filledSecret()).toString(),
                extractor(filledSecret()).toString(),
                "'$name' must have a stable text",
            )
        }
        assertEquals(fingerprintOf(filledSecret(), epochs), fingerprintOf(filledSecret(), epochs))
        assertNotEquals(
            fingerprintOf(a, epochs),
            fingerprintOf(secret("id1"), epochs),
        )
        assertNotEquals(
            fingerprintOf(a, epochs),
            fingerprintOf(a, epochs.copy(config = 8L)),
        )
    }

    @Test
    fun `fingerprint input names are unique`() {
        val names = vaultRowFingerprintInputs.map { it.first }
        assertEquals(names.size, names.toSet().size)
    }

    @Test
    fun `every documented input field changes the fingerprint`() {
        val epochs = FingerprintEpochs()
        val base = secret("id0")
        val baseFingerprint = fingerprintOf(base, epochs)
        val mutations: List<Pair<String, DSecret>> = listOf(
            "id" to base.copy(id = "id1"),
            "accountId" to base.copy(accountId = "other"),
            "name" to base.copy(name = "Changed"),
            "isKeptCopy" to base.copy(isKeptCopy = true),
            "hasError" to base.copy(
                service = BitwardenService(
                    error = BitwardenService.Error(code = 1, revisionDate = base.revisionDate),
                ),
            ),
            "favorite" to base.copy(favorite = true),
            "reprompt" to base.copy(reprompt = true),
            "synced" to base.copy(synced = false),
            "notes" to base.copy(notes = "A note"),
            "revisionDate" to base.copy(revisionDate = Instant.fromEpochMilliseconds(2_000_000L)),
            "createdDate" to base.copy(createdDate = Instant.fromEpochMilliseconds(500_000L)),
            "deletedDate" to base.copy(deletedDate = Instant.fromEpochMilliseconds(3_000_000L)),
            "archivedDate" to base.copy(archivedDate = Instant.fromEpochMilliseconds(3_000_000L)),
            "folderId" to base.copy(folderId = "folder"),
            "organizationId" to base.copy(organizationId = "org"),
            "collectionIds" to base.copy(collectionIds = setOf("collection")),
            "tags" to base.copy(tags = listOf("tag")),
            "uris" to base.copy(uris = listOf(DSecret.Uri(uri = "https://example.com"))),
            "customIcon" to base.copy(customIcon = KeePassIcon.World),
            "iconImage" to base.copy(iconImage = EntryImage(png = "png")),
            "type" to base.copy(type = DSecret.Type.SecureNote),
            "attachments" to base.copy(
                attachments = listOf(
                    DSecret.Attachment.Local(
                        id = "attachment",
                        url = "file://attachment",
                        fileName = "file.txt",
                        size = 128L,
                    ),
                ),
            ),
        ) + loginFieldMutations(base) + typeFieldMutations(base)
        assertEquals(
            vaultRowFingerprintInputs.map { it.first }.toSet(),
            mutations.map { it.first }.toSet(),
            "every input must have a mutation",
        )
        for ((label, mutated) in mutations) {
            assertNotEquals(
                baseFingerprint,
                fingerprintOf(mutated, epochs),
                "mutating '$label' must change the fingerprint",
            )
        }
    }

    /** A change of each fingerprinted field of the login, by its input name. */
    private fun loginFieldMutations(
        base: DSecret,
    ): List<Pair<String, DSecret>> = listOf(
        "login.username" to base.copy(login = base.login?.copy(username = "other@example.com")),
        "login.password" to base.copy(login = base.login?.copy(password = "hunter2")),
        "login.passwordStrength" to base.copy(
            login = base.login?.copy(
                passwordStrength = PasswordStrength(crackTimeSeconds = 1L, version = 1L),
            ),
        ),
        "login.passwordRevisionDate" to base.copy(
            login = base.login?.copy(
                passwordRevisionDate = Instant.fromEpochMilliseconds(4_000_000L),
            ),
        ),
        "login.totp" to base.copy(login = base.login?.copy(totpUnsupported = "totp")),
        "login.fido2Credentials" to base.copy(
            login = base.login?.copy(fido2Credentials = listOf(fido2Credentials())),
        ),
    )

    /** A change of each fingerprinted field of the item types, by its input name. */
    private fun typeFieldMutations(
        base: DSecret,
    ): List<Pair<String, DSecret>> = listOf(
        "card.brand" to base.copy(card = DSecret.Card(brand = "Visa")),
        "card.number" to base.copy(card = DSecret.Card(number = "4111111111111111")),
        "identity.firstName" to base.copy(identity = DSecret.Identity(firstName = "John")),
        "sshKey.fingerprint" to base.copy(sshKey = DSecret.SshKey(fingerprint = "SHA256:abc")),
        "bankAccount.bankName" to base.copy(bankAccount = DSecret.BankAccount(bankName = "Fixture Savings Bank")),
        "driversLicense.firstName" to base.copy(driversLicense = DSecret.DriversLicense(firstName = "Jane")),
        "driversLicense.lastName" to base.copy(driversLicense = DSecret.DriversLicense(lastName = "Doe")),
        "driversLicense.issuingState" to base.copy(driversLicense = DSecret.DriversLicense(issuingState = "CA")),
        "passport.givenName" to base.copy(passport = DSecret.Passport(givenName = "Fixture")),
        "passport.surname" to base.copy(passport = DSecret.Passport(surname = "Holder")),
        "passport.issuingCountry" to base.copy(passport = DSecret.Passport(issuingCountry = "NL")),
        "gpgKey.fingerprint" to base.copy(gpgKey = DSecret.GpgKey(fingerprint = "ABCD1234")),
        "environment" to base.copy(
            environment = environment(EnvironmentValueSource.Literal("value")),
        ),
    )

    /** An item with a value for every fingerprint input, built from scratch on each call. */
    private fun filledSecret(): DSecret = secret("id0").copy(
        folderId = "folder",
        organizationId = "org",
        collectionIds = setOf("collection"),
        createdDate = Instant.fromEpochMilliseconds(500_000L),
        archivedDate = Instant.fromEpochMilliseconds(3_000_000L),
        deletedDate = Instant.fromEpochMilliseconds(3_000_000L),
        customIcon = KeePassIcon.World,
        iconImage = EntryImage(png = "png"),
        tags = listOf("tag"),
        uris = listOf(DSecret.Uri(uri = "https://example.com")),
        attachments = listOf(
            DSecret.Attachment.Local(id = "attachment", url = "file://attachment", fileName = "file.txt"),
        ),
        login = DSecret.Login(
            username = "user@example.com",
            password = "hunter2",
            passwordStrength = PasswordStrength(crackTimeSeconds = 1L, version = 1L),
            passwordRevisionDate = Instant.fromEpochMilliseconds(4_000_000L),
            fido2Credentials = listOf(fido2Credentials()),
            totpUnsupported = "totp",
        ),
        card = DSecret.Card(brand = "Visa", number = "4111111111111111"),
        identity = DSecret.Identity(firstName = "John"),
        sshKey = DSecret.SshKey(fingerprint = "SHA256:abc"),
        bankAccount = DSecret.BankAccount(bankName = "Fixture Savings Bank"),
        driversLicense = DSecret.DriversLicense(firstName = "Jane", lastName = "Doe", issuingState = "CA"),
        passport = DSecret.Passport(givenName = "Fixture", surname = "Holder", issuingCountry = "NL"),
        gpgKey = DSecret.GpgKey(fingerprint = "ABCD1234"),
        environment = environment(EnvironmentValueSource.Literal("value")),
    )

    private fun fido2Credentials() = DSecret.Login.Fido2Credentials(
        credentialId = "credential",
        keyType = "public-key",
        keyAlgorithm = "ECDSA",
        keyCurve = "P-256",
        keyValue = "key",
        rpId = "example.com",
        rpName = null,
        counter = null,
        userHandle = null,
        userName = "user",
        userDisplayName = "User",
        discoverable = true,
        creationDate = Instant.fromEpochMilliseconds(500_000L),
    )

    private fun environment(
        source: EnvironmentValueSource,
    ) = environmentPayload(
        EnvironmentDefinition(
            variables = listOf(
                EnvironmentVariable(name = "API_KEY", source = source),
            ),
        ),
    )

    @Test
    fun `environment changes hidden by its redacted toString change the fingerprint`() {
        val epochs = FingerprintEpochs()
        val base = secret("id0")
        val cipherId = "00000000-0000-0000-0000-000000000001"
        val pairs: List<Pair<EnvironmentPayload, EnvironmentPayload>> = listOf(
            environment(EnvironmentValueSource.Literal("a")) to
                    environment(EnvironmentValueSource.Literal("b")),
            environment(EnvironmentValueSource.Reference(cipherId, EnvironmentFieldReference.Custom("a"))) to
                    environment(EnvironmentValueSource.Reference(cipherId, EnvironmentFieldReference.Custom("b"))),
            EnvironmentPayload.Unsupported("""{"version":2,"value":"a"}""") to
                    EnvironmentPayload.Unsupported("""{"version":2,"value":"b"}"""),
        )
        for ((a, b) in pairs) {
            // Precondition: the redacted text of the payloads is equal.
            assertEquals(a.toString(), b.toString())
            assertNotEquals(
                fingerprintOf(base.copy(environment = a), epochs),
                fingerprintOf(base.copy(environment = b), epochs),
            )
        }
    }

    @Test
    fun `mass rebuild with unchanged epochs logs the instability warning`() {
        val fixture = Fixture()
        val secrets = (0 until 16).map { secret("id$it") }
        val epochs = FingerprintEpochs()

        // The initial fill is all-new rows, not rebuilt-existing ones:
        // it must stay silent.
        fixture.cache.reconcile(secrets, epochs)
        fixture.cache.reconcile(secrets, epochs)
        assertTrue(fixture.logs.isEmpty(), "steady state must not warn")

        // An epoch bump legitimately rebuilds everything: still silent.
        fixture.cache.reconcile(secrets, epochs.copy(config = 1L))
        assertTrue(fixture.logs.isEmpty(), "an epoch bump must not warn")

        // Every row changing under unchanged epochs is the instability
        // signature the guard exists for.
        val mutated = secrets.map {
            it.copy(revisionDate = Instant.fromEpochMilliseconds(9_000_000L))
        }
        fixture.cache.reconcile(mutated, epochs.copy(config = 1L))
        assertEquals(1, fixture.logs.size)
        assertTrue(fixture.logs.single().contains("VaultRowCache"))
    }
}
