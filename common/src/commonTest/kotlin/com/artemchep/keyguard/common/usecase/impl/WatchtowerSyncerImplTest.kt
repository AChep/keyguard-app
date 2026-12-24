package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.model.CheckPasswordSetLeakRequest
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.PasswordPwnage
import com.artemchep.keyguard.common.model.PasswordStrength
import com.artemchep.keyguard.common.usecase.CheckPasswordSetLeak
import com.artemchep.keyguard.common.usecase.GetBreachesLatestDate
import com.artemchep.keyguard.test.TEST_INSTANT
import com.artemchep.keyguard.test.TestGetCheckPinPasswords
import com.artemchep.keyguard.test.TestGetCheckPwnedPasswords
import com.artemchep.keyguard.test.createSecret
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

@OptIn(ExperimentalCoroutinesApi::class)
class WatchtowerSyncerImplTest {
    @Test
    fun `processors receive only active ciphers and clear excluded reports`() = runTest {
        val active = createSecret("active")
        val archived = active.copy(id = "archived", archivedDate = TEST_INSTANT)
        val trashed = active.copy(id = "trashed", deletedDate = TEST_INSTANT)
        val calls = mutableListOf<List<DSecret>>()
        val processor = object : WatchtowerClientTyped {
            override val type = 1L
            override fun version() = flowOf("1")
            override suspend fun process(ciphers: List<DSecret>): List<WatchtowerClientResult> {
                calls += ciphers
                // A cross-item check that flags an item only if it has a peer.
                return ciphers.map { WatchtowerClientResult(threat = ciphers.size > 1, cipher = it) }
            }
        }

        val results = processor.processActiveCiphers(listOf(active, archived, trashed))
        assertEquals(listOf(listOf(active)), calls)
        assertEquals(
            mapOf("active" to false, "archived" to false, "trashed" to false),
            results.associate { it.cipher.id to it.threat },
        )

        val restored = processor.processActiveCiphers(
            listOf(active, archived.copy(archivedDate = null), trashed),
        )
        assertEquals(
            mapOf("active" to true, "archived" to true, "trashed" to false),
            restored.associate { it.cipher.id to it.threat },
        )

        processor.processActiveCiphers(listOf(archived, trashed))
        assertEquals(2, calls.size, "An excluded-only batch must not call the processor")
    }

    @Test
    fun `pwned password processing flags every positive occurrence count`() = runTest {
        val ciphers = listOf(
            passwordSecret(id = "safe", password = "safe-password"),
            passwordSecret(id = "pwned-once", password = "pwned-once-password"),
            passwordSecret(id = "pwned-twice", password = "pwned-twice-password"),
        )
        val client = WatchtowerPasswordPwned(
            checkPasswordSetLeak = TestCheckPasswordSetLeak(
                occurrences = mapOf(
                    "safe-password" to 0,
                    "pwned-once-password" to 1,
                    "pwned-twice-password" to 2,
                ),
            ),
            getBreachesLatestDate = TestGetBreachesLatestDate,
            getCheckPwnedPasswords = TestGetCheckPwnedPasswords,
            getCheckPinPasswords = TestGetCheckPinPasswords(true),
        )

        val result = client.process(ciphers)
            .associate { it.cipher.id to it.threat }

        assertEquals(
            mapOf(
                "safe" to false,
                "pwned-once" to true,
                "pwned-twice" to true,
            ),
            result,
        )
    }

    @Test
    fun `weak pin passwords are threats only when pins are checked`() = runTest {
        val ciphers = listOf(
            passwordSecret(id = "weak-pin", password = "1234", strength = weakStrength),
            passwordSecret(id = "weak-text", password = "abcd", strength = weakStrength),
            passwordSecret(id = "strong-pin", password = "123456789012", strength = strongStrength),
        )

        suspend fun threats(checkPins: Boolean) = WatchtowerPasswordStrength(TestGetCheckPinPasswords(checkPins))
            .process(ciphers)
            .associate { it.cipher.id to it.threat }

        assertEquals(
            mapOf("weak-pin" to true, "weak-text" to true, "strong-pin" to false),
            threats(checkPins = true),
        )
        assertEquals(
            mapOf("weak-pin" to false, "weak-text" to true, "strong-pin" to false),
            threats(checkPins = false),
        )
    }

    @Test
    fun `pin setting changes the password strength version`() = runTest {
        fun client(checkPins: Boolean) = WatchtowerPasswordStrength(
            getCheckPinPasswords = TestGetCheckPinPasswords(checkPins),
        )

        assertNotEquals(
            client(checkPins = true).version().first(),
            client(checkPins = false).version().first(),
        )
    }

    @Test
    fun `pin setting changes the pwned password version`() = runTest {
        fun client(checkPins: Boolean) = WatchtowerPasswordPwned(
            checkPasswordSetLeak = TestCheckPasswordSetLeak(occurrences = emptyMap()),
            getBreachesLatestDate = TestGetBreachesLatestDate,
            getCheckPwnedPasswords = TestGetCheckPwnedPasswords,
            getCheckPinPasswords = TestGetCheckPinPasswords(checkPins),
        )

        assertNotEquals(
            client(checkPins = true).version().first(),
            client(checkPins = false).version().first(),
        )
    }

    @Test
    fun `initial empty sync set permits immediate processing`() = runTest {
        val syncs = MutableStateFlow<Set<String>>(emptySet())
        val values = mutableListOf<Boolean>()

        backgroundScope.launch {
            syncs
                .watchtowerProcessingAllowedFlow()
                .toList(values)
        }
        runCurrent()

        assertEquals(listOf(true), values)
    }

    @Test
    fun `active sync pauses processing`() = runTest {
        val syncs = MutableStateFlow(setOf("account"))
        val values = mutableListOf<Boolean>()

        backgroundScope.launch {
            syncs
                .watchtowerProcessingAllowedFlow()
                .toList(values)
        }
        runCurrent()

        assertEquals(listOf(false), values)
    }

    @Test
    fun `processing resumes after sync cooldown`() = runTest {
        val syncs = MutableStateFlow(setOf("account"))
        val values = mutableListOf<Boolean>()

        backgroundScope.launch {
            syncs
                .watchtowerProcessingAllowedFlow()
                .toList(values)
        }
        runCurrent()

        syncs.value = emptySet()
        runCurrent()
        advanceTimeBy(1_999L)
        runCurrent()

        assertEquals(listOf(false), values)

        advanceTimeBy(1L)
        runCurrent()

        assertEquals(listOf(false, true), values)
    }

    @Test
    fun `new sync during cooldown cancels pending resume`() = runTest {
        val syncs = MutableStateFlow(setOf("account-1"))
        val values = mutableListOf<Boolean>()

        backgroundScope.launch {
            syncs
                .watchtowerProcessingAllowedFlow()
                .toList(values)
        }
        runCurrent()

        syncs.value = emptySet()
        runCurrent()
        advanceTimeBy(1_000L)
        runCurrent()
        syncs.value = setOf("account-2")
        runCurrent()
        syncs.value = emptySet()
        runCurrent()
        advanceTimeBy(1_999L)
        runCurrent()

        assertEquals(listOf(false), values)

        advanceTimeBy(1L)
        runCurrent()

        assertEquals(listOf(false, true), values)
    }

    @Test
    fun `active sync cancels request debounce and restarts it after resume`() = runTest {
        val allowed = MutableStateFlow(true)
        val requests = MutableStateFlow(1)
        val values = mutableListOf<Int>()

        backgroundScope.launch {
            requests
                .mapLatestWhenAllowed(
                    allowedFlow = allowed,
                    debounceMs = 1_000L,
                ) { value ->
                    values += value
                }
                .toList()
        }
        runCurrent()

        advanceTimeBy(500L)
        allowed.value = false
        runCurrent()
        advanceTimeBy(1_000L)
        runCurrent()

        assertEquals(emptyList(), values)

        allowed.value = true
        runCurrent()
        advanceTimeBy(999L)
        runCurrent()

        assertEquals(emptyList(), values)

        advanceTimeBy(1L)
        runCurrent()

        assertEquals(listOf(1), values)
    }

    @Test
    fun `new request cancels active watchtower processing`() = runTest {
        val allowed = MutableStateFlow(true)
        val requests = MutableStateFlow(1)
        val started = mutableListOf<Int>()
        val cancelled = mutableListOf<Int>()
        val completed = mutableListOf<Int>()

        backgroundScope.launch {
            requests
                .mapLatestWhenAllowed(
                    allowedFlow = allowed,
                    debounceMs = 0L,
                ) { value ->
                    started += value
                    try {
                        delay(1_000L)
                        completed += value
                    } finally {
                        if (value !in completed) {
                            cancelled += value
                        }
                    }
                }
                .toList()
        }
        runCurrent()

        assertEquals(listOf(1), started)

        requests.value = 2
        runCurrent()

        assertEquals(listOf(1, 2), started)
        assertEquals(listOf(1), cancelled)
        assertEquals(emptyList(), completed)

        advanceTimeBy(1_000L)
        runCurrent()

        assertEquals(listOf(2), completed)
    }
}

private val weakStrength = PasswordStrength(
    crackTimeSeconds = 1L,
    version = 1L,
)

private val strongStrength = PasswordStrength(
    crackTimeSeconds = Long.MAX_VALUE,
    version = 1L,
)

private fun passwordSecret(
    id: String,
    password: String,
    strength: PasswordStrength? = null,
): DSecret = createSecret(
    id = id,
    login = DSecret.Login(
        password = password,
        passwordStrength = strength,
    ),
)

private class TestCheckPasswordSetLeak(
    private val occurrences: Map<String, Int>,
) : CheckPasswordSetLeak {
    override fun invoke(
        request: CheckPasswordSetLeakRequest,
    ): IO<Map<String, PasswordPwnage?>> = io(
        request.passwords.associateWith { password ->
            occurrences[password]?.let(::PasswordPwnage)
        },
    )
}

private object TestGetBreachesLatestDate : GetBreachesLatestDate {
    override fun invoke(): Flow<LocalDate?> = flowOf(null)
}
