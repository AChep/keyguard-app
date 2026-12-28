package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSecretDuplicateGroup
import com.artemchep.keyguard.common.model.DWatchtowerAlertType
import com.artemchep.keyguard.common.model.fileName
import com.artemchep.keyguard.common.model.fileSize
import com.artemchep.keyguard.common.model.ignores
import com.artemchep.keyguard.common.model.isWatchtowerEligible
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.crypto.normalizeSshFingerprint
import com.artemchep.keyguard.common.service.gpgagent.normalizeGpgFingerprint
import com.artemchep.keyguard.common.service.logging.LogLevel
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.similarity.SimilarityService
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.usecase.CipherDuplicatesCheck
import com.artemchep.keyguard.feature.environments.EnvironmentPayload
import com.artemchep.keyguard.feature.environments.EnvironmentResolver
import com.artemchep.keyguard.feature.environments.EnvironmentValueSource
import com.artemchep.keyguard.platform.LeSystem
import com.artemchep.keyguard.platform.util.isRelease
import kotlin.math.absoluteValue
import kotlin.time.measureTimedValue

/**
 * @author Artem Chepurnyi
 */
class CipherDuplicatesCheckImpl(
    private val cryptoGenerator: CryptoGenerator,
    private val base64Service: Base64Service,
    private val similarityService: SimilarityService,
    private val logRepository: LogRepository,
    private val includeDebugSummary: Boolean = !isRelease,
) : CipherDuplicatesCheck {
    companion object {
        private const val TAG = "CipherDuplicatesCheck"
        private const val COMMON_SCORE_COUNT = 5
        private const val NAME_WEIGHT = 1f
        private const val NOTES_WEIGHT = 0.6f
        private const val MIN_EXTRAS_FOR_DIFFERENT_USERNAMES = 4
        private const val MIN_EXTRAS_FOR_DIFFERENT_CREDENTIALS = 8

        private val REGEX_SYMBOLS = "\\W".toRegex()
        private val REGEX_DIGITS = "\\d".toRegex()

        // Find a schema of a URI string, for
        // example https:// or androidapp://
        private val REGEX_SCHEMA = "^.+://".toRegex()

        private val ignoredWords = setOf(
            // prepositions
            "about",
            "along",
            "amid",
            "among",
            "anti",
            "as",
            "at",
            "but",
            "by",
            "for",
            "from",
            "in",
            "into",
            "like",
            "minus",
            "near",
            "of",
            "off",
            "on",
            "onto",
            "over",
            "past",
            "per",
            "plus",
            "save",
            "since",
            "than",
            "to",
            "up",
            "upon",
            "via",
            "with",
            "within",
            "without",
        )
    }

    // Comparisons are serial. Most logins are ruled out by exact fields,
    // so only normalize their name and notes if a score needs them.
    internal inner class ProcessedSecret(
        val source: DSecret,
    ) {
        private var normalizedName: String? = null
        private var normalizedNotes: String? = null

        val name: String
            get() = normalizedName ?: processString(source.name)
                .replace("copy", "")
                .replace("clone", "")
                .replace("duplicate", "")
                .let { name ->
                    if (name.all { it in 'a'..'z' || it == '_' }) name else name.replace(REGEX_DIGITS, "")
                }
                .also { normalizedName = it }

        val notes: String
            get() = normalizedNotes ?: processString(source.notes).also { normalizedNotes = it }

        val uris = source.uris.map { uri ->
            val regex = uri.match == DSecret.Uri.MatchType.RegularExpression
            val value = if (regex) {
                uri.uri
            } else {
                comparisonHost(uri.uri)
            }
            ProcessedUri(value, regex)
        }
        val fields = if (source.fields.isEmpty()) {
            emptyList()
        } else {
            source.fields.map { field ->
                field.copy(
                    name = field.name?.let(::processString),
                    value = field.value?.trim(),
                )
            }
        }
        val username = source.login?.username?.trim()
        val password = source.login?.password?.takeUnless { it.isBlank() }
        val maxExtraScore = source.login?.let {
            (uris.size + fields.size + it.fido2Credentials.size) * 3 + source.attachments.size * 2 +
                if (it.totpRaw.isNullOrBlank()) 0 else 5
        } ?: 0
        val card = source.card?.let(::processCard)
        val identity = source.identity?.let(::processIdentity)
        val sshKey = source.sshKey?.let(::processSshKey)
        val gpgKey = source.gpgKey?.let(::processGpgKey)
        val environmentSources = EnvironmentDuplicateComparison.process(source.environment)
    }

    internal class ProcessedUri(
        val value: String,
        val regex: Boolean,
    ) {
        private val start = value.indexOf('.') + 1

        fun sameDomain(other: ProcessedUri): Boolean {
            val length = value.length - start
            return length == other.value.length - other.start &&
                value.regionMatches(start, other.value, other.start, length)
        }
    }

    override fun invoke(
        ciphers: List<DSecret>,
        sensitivity: CipherDuplicatesCheck.Sensitivity,
    ): List<DSecretDuplicateGroup> = measureTimedValue {
        val existingGroupIds = mutableSetOf<String>()
        // Only compare within the same type. Keep one group of normalized
        // fields in memory at a time and skip types with no possible pair.
        ciphers.asSequence()
            .filter { it.isWatchtowerEligible && !it.ignores(DWatchtowerAlertType.DUPLICATE) }
            .groupBy { it.type }
            .flatMap { (type, groupItems) ->
                if (groupItems.size < 2) return@flatMap emptyList()
                val src = groupItems.map(::ProcessedSecret)
                val out = mutableListOf<DSecretDuplicateGroup>()
                val consumed = BooleanArray(src.size)
                val index = if (type == DSecret.Type.Login) {
                    LoginIndex(src, includeUsernames = sensitivity.threshold < 0f)
                } else {
                    null
                }
                val comparison = FuzzyComparisonAccumulator(
                    includeDebugSummary = includeDebugSummary,
                    fuzzy = ComparisonStrategy.Fuzzy(similarityService),
                )
                for (i in src.lastIndex downTo 0) {
                    if (consumed[i]) continue
                    var sum = 0.0
                    var summary: MutableList<String>? = null
                    var group: MutableList<DSecret>? = null
                    val target = src[i]
                    val candidates = index?.candidates(i)
                    val count = candidates?.size ?: i
                    for (k in count - 1 downTo 0) {
                        val j = candidates?.indices?.get(k) ?: k
                        if (consumed[j]) continue
                        val candidate = src[j]
                        comparison.reset()
                        compare2(
                            a = target,
                            b = candidate,
                            result = comparison,
                            threshold = sensitivity.threshold,
                        )
                        val comparisonValue = comparison.value()
                        if (comparisonValue > sensitivity.threshold) {
                            sum += comparisonValue
                            if (includeDebugSummary) {
                                if (summary == null) {
                                    summary = mutableListOf<String>()
                                }
                                summary.add(comparison.summary())
                            }
                            if (group == null) {
                                group = mutableListOf()
                                group.add(target.source)
                            }
                            group.add(candidate.source)
                            // remove the potential duplicate from a list
                            consumed[j] = true
                        }
                    }
                    if (group != null) {
                        val groupId = group
                            .joinToString(separator = "") { it.id }
                            .let {
                                val data = it.encodeToByteArray()
                                val hash = cryptoGenerator.hashSha256(data)
                                base64Service.encodeToString(hash)
                            }
                        val finalGroupId = if (groupId in existingGroupIds) {
                            // We happen to have a collision, so
                            // resort to generating a completely random
                            // identifier.
                            cryptoGenerator.uuid()
                        } else {
                            groupId
                        }
                        existingGroupIds += finalGroupId

                        val finalAccuracy = (sum / (group.size - 1)).toFloat()
                        out += DSecretDuplicateGroup(
                            id = finalGroupId,
                            accuracy = finalAccuracy,
                            summary = summary
                                ?.joinToString(separator = LeSystem.lineSeparator),
                            ciphers = group,
                        )
                    }
                }
                out
            }
    }.let { timedValue ->
        val logMessage = "Found ${timedValue.value.size} duplicates in ${timedValue.duration}"
        logRepository.post(TAG, logMessage, LogLevel.INFO)

        timedValue.value
    }

    /**
     * With different nonblank passwords and no matching URI, field,
     * attachment, TOTP or passkey, even perfect name, notes and username
     * scores give at most (1 + .6 + .5 - 3 + .01) / 9 < 0. At Normal or
     * stricter sensitivities we only have to score the remaining pairs.
     * For lower thresholds also include matching nonblank usernames.
     * Without one, the upper bound drops to (1 + .6 + .01 - 3 + .01) / 9,
     * below even the minimum threshold of -.15.
     */
    private class LoginIndex(
        private val items: List<ProcessedSecret>,
        private val includeUsernames: Boolean,
    ) {
        // Most keys occur only once. Store each position directly, linking
        // repetitions in index order without a list and boxed indices per key.
        private class Position(val index: Int, val next: Position?)

        private val byKey = HashMap<Any, Position>()
        private var unindexed: Position? = null
        private val stamps = IntArray(items.size)
        // Reuse the same positions for each target. The target index serves
        // as a generation number so that we only visit each candidate once.
        val indices = IntArray(items.size)
        var size = 0
            private set

        // A key shared across different fields only adds a comparison. The
        // original scorer still decides which items belong together.
        private inline fun ProcessedSecret.visitKeys(visit: (Any) -> Unit): Boolean {
            val login = source.login
            if (login == null || password == null) return false
            visit(password)
            if (includeUsernames && !username.isNullOrBlank()) visit(username)
            for (uri in uris) visit(uri.value)
            for (field in fields) visit(field)
            val totp = login.totpRaw
            if (!totp.isNullOrBlank()) visit(totp)
            for (attachment in source.attachments) visit(attachment.fileName())
            for (credential in login.fido2Credentials) visit(credential.credentialId)
            return true
        }

        init {
            for (i in items.lastIndex downTo 0) {
                val indexed = items[i].visitKeys { key ->
                    val positions = byKey[key]
                    if (positions?.index != i) byKey[key] = Position(i, positions)
                }
                if (!indexed) unindexed = Position(i, unindexed)
            }
        }

        // The order matters. Each successful match removes an item from
        // consideration for all subsequent groups.
        fun candidates(target: Int): LoginIndex? {
            size = 0
            val indexed = items[target].visitKeys { key ->
                include(byKey.getValue(key), target)
            }
            if (indexed) include(unindexed, target)
            if (!indexed || size == target) return null
            indices.sort(0, size)
            return this
        }

        private fun include(group: Position?, target: Int) {
            var cursor = group
            while (cursor != null && cursor.index < target) {
                val i = cursor.index
                if (stamps[i] != target) {
                    stamps[i] = target
                    indices[size++] = i
                }
                cursor = cursor.next
            }
        }
    }

    private class FuzzyComparisonAccumulator(
        includeDebugSummary: Boolean,
        val fuzzy: ComparisonStrategy.Fuzzy,
    ) {
        private val summary = if (includeDebugSummary) StringBuilder() else null
        private var sum = 0.0f
        private var count = 0

        fun reset() {
            summary?.setLength(0)
            sum = 0f
            count = 0
        }

        fun add(
            value: Float,
            type: String,
        ) {
            summary?.append("$type=$value, ")
            sum += value
            count += 1
        }

        fun add(event: FuzzyComparisonEvent) {
            add(
                value = event.value,
                type = event.type,
            )
        }

        fun summary(): String = summary?.toString().orEmpty()

        fun value(): Float = if (count == 0) Float.NaN else sum / count
    }

    private data class FuzzyComparisonEvent(
        val type: String,
        val value: Float,
    )

    // A list can contribute at most its shorter length times its weight.
    // With different usernames the best score is 1 + .6 - 6 + 1 + .01
    // plus the extras. Different nonblank passwords lower it by another 4.
    private fun usernamesRuleOutMatch(a: ProcessedSecret, b: ProcessedSecret): Boolean {
        if (a.username.isNullOrEmpty() || b.username.isNullOrEmpty() || a.username == b.username) return false
        val minimum = if (a.password != null && b.password != null && a.password != b.password) {
            MIN_EXTRAS_FOR_DIFFERENT_CREDENTIALS
        } else {
            MIN_EXTRAS_FOR_DIFFERENT_USERNAMES
        }
        return minOf(a.maxExtraScore, b.maxExtraScore) < minimum
    }

    private fun compare2(
        a: ProcessedSecret,
        b: ProcessedSecret,
        result: FuzzyComparisonAccumulator,
        threshold: Float,
    ) {
        if (a.source.type == DSecret.Type.Environment) {
            EnvironmentDuplicateComparison.compare(a, b) { x, y ->
                compareStringsFuzzy(
                    a = x,
                    b = y,
                    strategy = result.fuzzy,
                    ifOneEmpty = -1f,
                    ifBothEmpty = 0f,
                )
            }?.let { result.add(it, type = "environment") }
            return
        }
        // GPG key
        if (
            a.gpgKey != null &&
            b.gpgKey != null &&
            a.source.type == DSecret.Type.GpgKey
        ) {
            val aGpgKey = a.gpgKey
            val bGpgKey = b.gpgKey
            when {
                !aGpgKey.fingerprint.isNullOrBlank() &&
                        !bGpgKey.fingerprint.isNullOrBlank() -> {
                    compareGpgKeyStrings(
                        a = aGpgKey.fingerprint,
                        b = bGpgKey.fingerprint,
                        type = "gpg_fingerprint",
                        weight = 8f,
                    )?.let(result::add)
                }

                !aGpgKey.publicKeyArmored.isNullOrBlank() &&
                        !bGpgKey.publicKeyArmored.isNullOrBlank() -> {
                    compareGpgKeyStrings(
                        a = aGpgKey.publicKeyArmored,
                        b = bGpgKey.publicKeyArmored,
                        type = "gpg_public_key",
                        weight = 5f,
                    )?.let(result::add)
                }

                !aGpgKey.privateKeyArmored.isNullOrBlank() &&
                        !bGpgKey.privateKeyArmored.isNullOrBlank() -> {
                    compareGpgKeyStrings(
                        a = aGpgKey.privateKeyArmored,
                        b = bGpgKey.privateKeyArmored,
                        type = "gpg_private_key",
                        weight = 5f,
                    )?.let(result::add)
                }

                else -> {
                    val aKeyIdentities = aGpgKey.keyIdentities()
                    val bKeyIdentities = bGpgKey.keyIdentities()
                    if (aKeyIdentities.isNotEmpty() && bKeyIdentities.isNotEmpty()) {
                        val value = if (aKeyIdentities.any { it in bKeyIdentities }) {
                            5f
                        } else {
                            -5f
                        }
                        result.add(value, type = "gpg_key_identity")
                    }
                }
            }
            return
        }

        if (threshold >= 0f && a.source.type == DSecret.Type.Login && usernamesRuleOutMatch(a, b)) return

        // Urls
        val urls = compareListsFuzzy(
            a = a.uris,
            b = b.uris,
        ) { a, b ->
            when {
                a.value == b.value -> 1f
                a.regex || b.regex -> -1f
                a.sameDomain(b) -> -0.5f
                else -> -1f
            }
        }.times(3f)

        // Fields
        val fields = compareListsFuzzy(
            a = a.fields,
            b = b.fields,
        ) { a, b ->
            if (a == b) 1f else -1f
        }.times(3f)

        // Attachments
        val attachments = compareListsFuzzy(
            a = a.source.attachments,
            b = b.source.attachments,
        ) { a, b ->
            val aFileName = a.fileName()
            val bFileName = b.fileName()
            val aFileSize = a.fileSize()
            val bFileSize = b.fileSize()
            if (aFileName == bFileName && aFileSize == bFileSize) 1f else -1f
        }.times(2f)

        // Login
        if (
            a.source.login != null &&
            b.source.login != null &&
            a.source.type == DSecret.Type.Login
        ) {
            val aLogin = a.source.login
            val bLogin = b.source.login
            val username = compareStringsFuzzy(
                a = a.username,
                b = b.username,
                // If username is not exactly matched, then we
                // give it a very low score.
                min = -6f,
                strategy = ComparisonStrategy.Exact,
                weight = 0.5f,
            )
            val password = compareStringsFuzzy(
                a = aLogin.password,
                b = bLogin.password,
                min = -3f,
                strategy = ComparisonStrategy.Exact,
                weight = 1f,
            )
            val totp = compareStringsFuzzy(
                a = aLogin.totpRaw,
                b = bLogin.totpRaw,
                min = -4f,
                strategy = ComparisonStrategy.Exact,
                weight = 5f,
            )
            // Passkeys
            val passkeys = compareListsFuzzy(
                a = aLogin.fido2Credentials,
                b = bLogin.fido2Credentials,
            ) { a, b ->
                if (a.credentialId == b.credentialId) 1f else -3f
            }.times(3f)
            // The only scores still unknown are the fuzzy name and notes.
            // Use their maxima in the same order as the nine additions below
            // to keep floating-point rounding identical at the threshold.
            val best = (NAME_WEIGHT + NOTES_WEIGHT + urls + fields + attachments +
                    username + password + totp + passkeys) / 9
            if (best <= threshold) return

            compareCommon(a, b, result, urls, fields, attachments, threshold)
            result.add(username, type = "username")
            result.add(password, type = "password")
            result.add(totp, type = "totp")
            result.add(passkeys, type = "passkeys")
            return
        }

        compareCommon(a, b, result, urls, fields, attachments, threshold)
        // Card
        if (
            a.card != null &&
            b.card != null &&
            a.source.type == DSecret.Type.Card
        ) {
            val aCard = a.card
            val bCard = b.card
            compareStringsFuzzy(
                a = aCard.number,
                b = bCard.number,
                strategy = ComparisonStrategy.Exact,
                weight = 5f,
            ).let { result.add(it, type = "number") }
            return
        }

        // Identity
        if (
            a.identity != null &&
            b.identity != null &&
            a.source.type == DSecret.Type.Identity
        ) {
            val aIdentity = a.identity
            val bIdentity = b.identity
            compareStringsFuzzy(
                a = aIdentity.title,
                b = bIdentity.title,
                strategy = ComparisonStrategy.Exact,
                weight = 0.7f,
            ).let { result.add(it, "title") }
            compareStringsFuzzy(
                a = aIdentity.firstName,
                b = bIdentity.firstName,
                strategy = ComparisonStrategy.Exact,
                weight = 0.7f,
            ).let { result.add(it, "first_name") }
            compareStringsFuzzy(
                a = aIdentity.middleName,
                b = bIdentity.middleName,
                strategy = ComparisonStrategy.Exact,
                weight = 0.7f,
            ).let { result.add(it, type = "middle_name") }
            compareStringsFuzzy(
                a = aIdentity.lastName,
                b = bIdentity.lastName,
                strategy = ComparisonStrategy.Exact,
                weight = 0.7f,
            ).let { result.add(it, type = "last_name") }
            compareStringsFuzzy(
                a = aIdentity.email,
                b = bIdentity.email,
                strategy = ComparisonStrategy.Exact,
                weight = 0.7f,
            ).let { result.add(it, type = "email") }
            compareStringsFuzzy(
                a = aIdentity.phone,
                b = bIdentity.phone,
                strategy = ComparisonStrategy.Exact,
                weight = 0.7f,
            ).let { result.add(it, type = "phone") }
            compareStringsFuzzy(
                a = aIdentity.username,
                b = bIdentity.username,
                strategy = ComparisonStrategy.Exact,
                weight = 0.7f,
            ).let { result.add(it, type = "username") }
            return
        }

        // SSH key
        if (
            a.sshKey != null &&
            b.sshKey != null &&
            a.source.type == DSecret.Type.SshKey
        ) {
            val aSshKey = a.sshKey
            val bSshKey = b.sshKey
            compareStringsFuzzy(
                a = aSshKey.privateKey,
                b = bSshKey.privateKey,
                strategy = ComparisonStrategy.Exact,
                weight = 5f,
            ).let { result.add(it, type = "private_key") }
            compareStringsFuzzy(
                a = aSshKey.publicKey,
                b = bSshKey.publicKey,
                strategy = ComparisonStrategy.Exact,
                weight = 5f,
            ).let { result.add(it, type = "public_key") }
            compareStringsFuzzy(
                a = aSshKey.fingerprint,
                b = bSshKey.fingerprint,
                strategy = ComparisonStrategy.Exact,
                weight = 5f,
            ).let { result.add(it, type = "fingerprint") }
            return
        }
    }

    private fun compareCommon(
        a: ProcessedSecret,
        b: ProcessedSecret,
        result: FuzzyComparisonAccumulator,
        urls: Float,
        fields: Float,
        attachments: Float,
        threshold: Float,
    ) {
        val secureNote = a.source.type == DSecret.Type.SecureNote
        val notes = compareStringsFuzzy(
            a = a.notes,
            b = b.notes,
            strategy = result.fuzzy,
            weight = if (secureNote) 2f else NOTES_WEIGHT,
            ifOneEmpty = if (secureNote) -2f else -0.2f,
        )
        // Secure notes have only five scores. A title cannot rescue a
        // pair whose other scores are already too low.
        if (secureNote && (NAME_WEIGHT + notes + urls + fields + attachments) / COMMON_SCORE_COUNT <= threshold) return
        compareStringsFuzzy(
            a = a.name,
            b = b.name,
            strategy = result.fuzzy,
            weight = NAME_WEIGHT,
        ).let { result.add(it, type = "name") }
        result.add(notes, type = "notes")
        result.add(urls, type = "uris")
        result.add(fields, type = "fields")
        result.add(attachments, type = "attachments")
    }

    private sealed interface ComparisonStrategy {
        data object Exact : ComparisonStrategy

        class Fuzzy(
            service: SimilarityService,
            val threshold: Float = 0.9f,
        ) : ComparisonStrategy {
            val service = service.forBatch(threshold)
        }
    }

    // Avoid boxing a Float for every element pair in the inner loop.
    private fun interface ElementScore<T> {
        operator fun invoke(a: T, b: T): Float
    }

    private fun <T> compareListsFuzzy(
        a: List<T>,
        b: List<T>,
        areEqual: ElementScore<T>,
    ): Float {
        val sizeScore = -(a.size - b.size).toFloat().absoluteValue * 0.2f / 3f
        if (a.isEmpty() || b.isEmpty()) {
            return sizeScore
        }
        if (a.size == 1 && b.size == 1) {
            return areEqual(a[0], b[0])
        }
        // We want to start from a smaller list.
        val s: List<T>
        val l: List<T>
        if (a.size > b.size) {
            s = b
            l = a
        } else {
            s = a
            l = b
        }
        // Greedily consume only positive matches. Most lists fit in one word.
        val large = if (l.size > Long.SIZE_BITS) BooleanArray(l.size) else null
        var matched = 0L
        var contentScore = 0f
        for (j in s.indices) {
            val x = s[j]
            var index = -1
            var max = Float.NEGATIVE_INFINITY
            for (i in l.indices) {
                if (large?.get(i) ?: (matched and (1L shl i) != 0L)) continue
                val score = areEqual(x, l[i])
                if (score > max) {
                    index = i
                    max = score
                }
            }
            if (max > 0f) {
                if (large != null) {
                    large[index] = true
                } else {
                    matched = matched or (1L shl index)
                }
            }
            contentScore += max
        }
        return sizeScore + contentScore
    }

    private fun compareStringsFuzzy(
        a: String?,
        b: String?,
        strategy: ComparisonStrategy,
        weight: Float = 1f,
        min: Float = -weight,
        max: Float = +weight,
        // If one of the arguments are empty,
        // but the other one is not.
        ifOneEmpty: Float = -0.2f,
        // If both of the arguments are empty.
        ifBothEmpty: Float = 0.01f,
        ifExactMatch: Float = max,
    ): Float {
        val score = when {
            a == null || b == null || a.isBlank() || b.isBlank() ->
                if (a == b) ifBothEmpty else ifOneEmpty

            a == b -> ifExactMatch
            else -> kotlin.run fuzzy@{
                when (strategy) {
                    is ComparisonStrategy.Exact -> {
                        // Continue.
                    }

                    is ComparisonStrategy.Fuzzy -> {
                        // Do not compare strings fuzzily if
                        // they are too long, as it might take
                        // too much processing power.
                        val sumLength = a.length + b.length
                        if (sumLength <= 100) {
                            val score = strategy.service.score(a, b)
                                .coerceIn(0f, 1f)
                            return@fuzzy if (score < strategy.threshold) {
                                min
                            } else {
                                val distance = max - min
                                score * distance - min
                            }
                        }
                    }
                }
                min
            }
        }.coerceIn(
            minimumValue = min,
            maximumValue = max,
        )
        return score
    }

    //
    // Pre-Processing
    //

    private fun comparisonHost(value: String): String {
        val start = when {
            value.startsWith("https://") -> "https://".length
            value.startsWith("http://") -> "http://".length
            else -> 0
        }
        // Preserve the greedy pattern for embedded URLs and custom schemes.
        if (value.indexOf("://", start) >= 0) {
            return value.replace(REGEX_SCHEMA, "").substringBefore(":").substringBefore("/").trim()
        }
        var end = start
        while (end < value.length && value[end] != ':' && value[end] != '/') end++
        return value.substring(start, end).trim()
    }

    private fun processCard(card: DSecret.Card): DSecret.Card {
        val processedNumber = card.number?.let(::processString)
        return card.copy(
            number = processedNumber,
        )
    }

    private fun processIdentity(identity: DSecret.Identity): DSecret.Identity {
        return identity.copy(
            title = identity.title?.let(::processString),
            firstName = identity.firstName?.let(::processString),
            middleName = identity.middleName?.let(::processString),
            lastName = identity.lastName?.let(::processString),
            address1 = identity.address1?.let(::processString),
            address2 = identity.address2?.let(::processString),
            address3 = identity.address3?.let(::processString),
            city = identity.city?.let(::processString),
            state = identity.state?.let(::processString),
            postalCode = identity.postalCode?.let(::processString),
            country = identity.country?.let(::processString),
            company = identity.company?.let(::processString),
            email = identity.email?.let(::processString),
            phone = identity.phone?.let(::processString),
            ssn = identity.ssn?.let(::processString),
            username = identity.username?.let(::processString),
            passportNumber = identity.passportNumber?.let(::processString),
            licenseNumber = identity.licenseNumber?.let(::processString),
        )
    }

    private fun processSshKey(sshKey: DSecret.SshKey): DSecret.SshKey {
        return sshKey.copy(
            fingerprint = sshKey.fingerprint?.normalizeSshFingerprint(),
        )
    }

    private fun processGpgKey(gpgKey: DSecret.GpgKey): DSecret.GpgKey {
        return gpgKey.copy(
            privateKeyArmored = gpgKey.privateKeyArmored.normalizeGpgArmor(),
            publicKeyArmored = gpgKey.publicKeyArmored.normalizeGpgArmor(),
            fingerprint = gpgKey.fingerprint
                ?.normalizeGpgFingerprint()
                ?.takeIf(String::isNotEmpty),
            // Metadata is a derived local cache and is not part of the key's identity.
            metadata = null,
        )
    }

    private fun compareGpgKeyStrings(
        a: String?,
        b: String?,
        type: String,
        weight: Float,
    ): FuzzyComparisonEvent? {
        if (a.isNullOrBlank() && b.isNullOrBlank()) {
            return null
        }
        val value = compareStringsFuzzy(
            a = a,
            b = b,
            strategy = ComparisonStrategy.Exact,
            weight = weight,
            min = -weight,
        )
        return FuzzyComparisonEvent(
            type = type,
            value = value,
        )
    }

    private fun DSecret.GpgKey.keyIdentities(): List<String> =
        buildList {
            fingerprint
                ?.takeIf(String::isNotBlank)
                ?.let { add("fingerprint:$it") }
        }.distinct()

    private fun String?.normalizeGpgArmor(): String? = this
        ?.trim()
        ?.replace("\r\n", "\n")
        ?.takeIf(String::isNotBlank)

    private fun processString(str: String): String {
        if (str.isEmpty()) return str
        val lower = str.lowercase()
        val words = if (' ' !in lower) {
            if (lower in ignoredWords) "" else lower
        } else {
            lower.split(" ").filter { it !in ignoredWords }.joinToString(separator = "")
        }
        // Keep the platform's regex semantics for all non-ASCII text.
        return if (words.all { it in 'a'..'z' || it in '0'..'9' || it == '_' }) {
            words
        } else {
            words.replace(REGEX_SYMBOLS, "")
        }
    }
}

private object EnvironmentDuplicateComparison {
    private const val CONTENT_WEIGHT = 0.85f
    private const val NAME_WEIGHT = 0.1f
    private const val NOTES_WEIGHT = 0.05f
    private const val CONFLICT_SCORE = -2

    fun process(payload: EnvironmentPayload?): Map<String, EnvironmentValueSource>? =
        (payload as? EnvironmentPayload.Decoded)?.definition
            ?.takeIf { it.variables.isNotEmpty() && EnvironmentResolver.validate(it).isEmpty() }
            ?.variables
            ?.associate { it.name to it.source }

    fun compare(
        a: CipherDuplicatesCheckImpl.ProcessedSecret,
        b: CipherDuplicatesCheckImpl.ProcessedSecret,
        compareMetadata: (String, String) -> Float,
    ): Float? {
        val aSources = a.environmentSources
        val bSources = b.environmentSources
        if (aSources == null || bSources == null) return null
        var sum = 0
        var count = aSources.size
        for ((name, aSource) in aSources) {
            val bSource = bSources[name]
            // A reference takes its account context from the environment.
            val sameAccount = aSource !is EnvironmentValueSource.Reference ||
                a.source.accountId == b.source.accountId
            sum += when {
                bSource == null -> -1
                aSource == bSource && sameAccount -> 1
                else -> CONFLICT_SCORE
            }
        }
        for (name in bSources.keys) {
            if (name !in aSources) {
                sum -= 1
                count += 1
            }
        }
        // Normalize by the union of names so large environments do not outweigh
        // conflicts. A changed source is stronger evidence than a missing variable.
        val contentScore = (sum.toFloat() / count).coerceIn(-1f, 1f)
        val nameScore = compareMetadata(a.name, b.name)
        val notesScore = compareMetadata(a.notes, b.notes)
        return CONTENT_WEIGHT * contentScore + NAME_WEIGHT * nameScore + NOTES_WEIGHT * notesScore
    }
}
