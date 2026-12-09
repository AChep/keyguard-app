package com.artemchep.keyguard.autofillsites

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.util.Log
import android.widget.TextView
import app.keemobile.kotpass.constants.BasicField
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Meta
import com.artemchep.keyguard.Main
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetVaultSession
import com.artemchep.keyguard.common.usecase.PutVaultLockAfterScreenOff
import com.artemchep.keyguard.common.usecase.PutVaultLockAfterTimeout
import com.artemchep.keyguard.di.resolve
import com.artemchep.keyguard.provider.bitwarden.usecase.internal.AddKeePassAccount
import com.artemchep.keyguard.provider.bitwarden.usecase.internal.AddKeePassAccountParams
import kotlin.time.Duration
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Debug-only entry point of the autofill-sites harness (`integration/autofillSites/`):
 * adds a KeePass account that holds the logins passed in [EXTRA_ENTRIES], a base64
 * JSON list of [SeedEntry]. The vault must already be unlocked.
 */
class AutofillSitesSeedActivity : Activity() {
    @Serializable
    data class SeedEntry(
        val title: String,
        val username: String,
        val password: String,
        val urls: List<String>,
        /** An `otpauth://` URI, kept in the field KeePassXC uses. */
        val otp: String? = null,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val statusView = TextView(this)
        setContentView(statusView)

        scope.launch {
            val status = runCatching {
                val entries = readEntries()
                seed(entries)
                "$STATUS_COMPLETE${entries.size}"
            }.getOrElse { e ->
                Log.e(TAG, "Could not seed the vault.", e)
                "$STATUS_FAILED${e::class.simpleName}: ${e.message}"
            }
            Log.i(TAG, status)
            statusView.text = status
            statusView.contentDescription = status
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun readEntries(): List<SeedEntry> {
        val encoded = requireNotNull(intent.getStringExtra(EXTRA_ENTRIES)) {
            "Missing '$EXTRA_ENTRIES' extra."
        }
        val json = Base64.decode(encoded, Base64.DEFAULT).decodeToString()
        return Json.decodeFromString<List<SeedEntry>>(json)
            .also { require(it.isNotEmpty()) { "No entries to seed." } }
    }

    private suspend fun seed(entries: List<SeedEntry>) {
        val koin = (application as Main).koin
        // A locked vault offers only an unlock suggestion: keep it open for the run.
        koin.get<PutVaultLockAfterTimeout>()(Duration.INFINITE).bind()
        koin.get<PutVaultLockAfterScreenOff>()(false).bind()

        val session = koin
            .get<GetVaultSession>()()
            .filterIsInstance<MasterSession.Key>()
            .first()
        val getCiphers = checkNotNull(session.session.resolve { get<GetCiphers>() }) {
            "Vault session retired"
        }
        val existing = getCiphers().first().size
        if (existing == entries.size) {
            return // seeded by an earlier call
        }
        require(existing == 0) {
            "Expected an empty vault or ${entries.size} items, found $existing."
        }

        val databaseFile = filesDir.resolve("autofill-sites/vault.kdbx")
        withContext(Dispatchers.Default) {
            databaseFile.parentFile?.mkdirs()
            databaseFile.writeBytes(createDatabase(entries).encode())
        }
        checkNotNull(session.session.resolve { get<AddKeePassAccount>() }) {
            "Vault session retired"
        }(
            AddKeePassAccountParams(
                mode = AddKeePassAccountParams.Mode.Open,
                dbUri = Uri.fromFile(databaseFile).toString(),
                dbFileName = databaseFile.name,
                managedByApp = true,
                keyUri = null,
                password = DATABASE_PASSWORD,
                syncMode = AddKeePassAccountParams.SyncMode.Direct,
            ),
        ).bind()

        withTimeout(CIPHER_LOAD_TIMEOUT_MS) {
            getCiphers().first { it.size == entries.size }
        }
    }

    private fun createDatabase(entries: List<SeedEntry>): KeePassDatabase {
        val database = KeePassDatabase.Ver4x.create(
            rootName = "Autofill sites",
            meta = Meta(generator = "Keyguard autofill-sites harness"),
            credentials = Credentials.from(EncryptedValue.fromString(DATABASE_PASSWORD)),
        )
        val items = entries.map { entry ->
            val urls = entry.urls.mapIndexed { index, url ->
                val key = if (index == 0) BasicField.Url() else "URL ${index + 1}"
                key to EntryValue.Plain(url)
            }
            Entry(
                uuid = Uuid.random(),
                fields = EntryFields.createDefault() + listOf(
                    BasicField.Title() to EntryValue.Plain(entry.title),
                    BasicField.UserName() to EntryValue.Plain(entry.username),
                    BasicField.Password() to EntryValue.Encrypted(
                        EncryptedValue.fromString(entry.password),
                    ),
                ) + urls + listOfNotNull(
                    entry.otp?.let { otp ->
                        OTP_FIELD to EntryValue.Encrypted(EncryptedValue.fromString(otp))
                    },
                ),
            )
        }
        return database.copy(
            content = database.content.copy(
                group = database.content.group.copy(entries = items),
            ),
        )
    }

    companion object {
        const val EXTRA_ENTRIES = "entries"
        const val STATUS_COMPLETE = "autofill-sites:seed-complete:"
        const val STATUS_FAILED = "autofill-sites:seed-failed:"

        private const val TAG = "AutofillSitesSeed"
        private const val OTP_FIELD = "otp"
        private const val DATABASE_PASSWORD = "autofill-sites-database-password"
        private const val CIPHER_LOAD_TIMEOUT_MS = 120_000L
    }
}
