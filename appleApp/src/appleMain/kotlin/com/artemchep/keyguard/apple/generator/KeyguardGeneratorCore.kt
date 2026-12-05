package com.artemchep.keyguard.apple.generator

import com.artemchep.keyguard.apple.KeyguardCore
import com.artemchep.keyguard.apple.core.CoreControllers
import com.artemchep.keyguard.apple.core.ListSession

/**
 * The generator, its history, email relays and wordlists. Reached through [KeyguardCore.generator].
 */
@Suppress("TooManyFunctions") // One Swift-facing forwarder per bridge action.
class KeyguardGeneratorCore internal constructor(
    private val controllers: CoreControllers,
) {
    private val generatorController get() = controllers.generatorController
    private val emailRelayController get() = controllers.emailRelayController
    private val generatorHistoryController get() = controllers.generatorHistoryController
    private val wordlistController get() = controllers.wordlistController

    fun makeGeneratorSession(): GeneratorSession = generatorController.makeSession()

    fun makeGeneratorHistorySession(): ListSession<GeneratorHistorySnapshot> = generatorHistoryController.makeSession()

    suspend fun loadEmailRelayServices(): List<EmailRelayFormSnapshot> =
        emailRelayController.loadEmailRelayServices()

    /** Null if [id] is unknown or its service is no longer registered. */
    suspend fun loadEmailRelay(id: String): EmailRelayFormSnapshot? =
        emailRelayController.loadEmailRelay(id)

    /** Creates a forwarder when [id] is null, otherwise updates it. [values] is keyed by schema field key. */
    suspend fun saveEmailRelay(
        id: String?,
        type: String,
        name: String,
        values: Map<String, String>,
    ) = emailRelayController.saveEmailRelay(id, type, name, values)

    suspend fun duplicateEmailRelay(id: String) = emailRelayController.duplicateEmailRelay(id)

    suspend fun deleteEmailRelays(ids: List<String>) = emailRelayController.deleteEmailRelays(ids)

    @Throws(Exception::class)
    suspend fun addWordlistFromFile(name: String, uri: String) =
        wordlistController.addWordlistFromFile(name, uri)

    @Throws(Exception::class)
    suspend fun addWordlistFromUrl(name: String, url: String) =
        wordlistController.addWordlistFromUrl(name, url)

    @Throws(Exception::class)
    suspend fun renameWordlist(id: Long, name: String) = wordlistController.renameWordlist(id, name)

    @Throws(Exception::class)
    suspend fun deleteWordlists(ids: List<Long>) = wordlistController.deleteWordlists(ids)

    /** Adds the words of the [text], one per line. A thrown error has a localized message. */
    @Throws(Exception::class)
    suspend fun addWordlistWords(wordlistId: Long, text: String) =
        wordlistController.addWords(wordlistId, text)

    /** Replaces the [from] word with the [to] word. A thrown error has a localized message. */
    @Throws(Exception::class)
    suspend fun editWordlistWord(wordlistId: Long, from: String, to: String) =
        wordlistController.editWord(wordlistId, from, to)

    @Throws(Exception::class)
    suspend fun deleteWordlistWord(wordlistId: Long, word: String) =
        wordlistController.deleteWord(wordlistId, word)
}
