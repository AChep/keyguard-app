package com.artemchep.keyguard.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import dev.detekt.test.location
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NativeIdentifierNameTest {
    // The rule is syntactic, so the snippets are parsed but never compiled.
    private fun lint(code: String) = NativeIdentifierName(Config.empty)
        .lint(code, compile = false)

    @Test
    fun `reports a test name with a comma`() {
        val findings = lint(
            """
            class SampleTest {
                fun `on Windows, installs a connector`() = Unit
            }
            """.trimIndent(),
        )

        assertEquals(1, findings.size, findings.map { it.message }.toString())
        val finding = findings.single()
        assertEquals(2, finding.location.source.line)
        assertEquals(9, finding.location.source.column)
        assertTrue(finding.message.contains("','"), finding.message)
    }

    @Test
    fun `reports every kind of named declaration`() {
        val findings = lint(
            """
            class `a.b`<`T:U`>(val `c;d`: Int) {
                val `e(f)`: Int = 0
                fun g(`h[i]`: Int) = Unit
            }

            object `j{k}`

            enum class Kind { `l/m` }

            typealias `n<o>` = Int

            fun p() {
                val (`q@r`, `s#t`) = 1 to 2
                listOf(1).forEach { `u%v` -> }
            }
            """.trimIndent(),
        )

        assertEquals(11, findings.size, findings.map { it.message }.toString())
    }

    @Test
    fun `lists each illegal character once`() {
        val findings = lint(
            """
            fun `a, b, c? ${'$'}d`() = Unit
            """.trimIndent(),
        )

        val message = findings.single().message
        assertTrue(message.contains("',' '?' '${'$'}'"), message)
    }

    @Test
    fun `reports every character Kotlin Native rejects`() {
        val illegal = ".;,()[]{}/<>:\\${'$'}&~*?#|§%@"
        val code = illegal.mapIndexed { index, char ->
            "fun `name$index $char`() = Unit"
        }.joinToString("\n")

        val findings = lint(code)

        assertEquals(illegal.length, findings.size, findings.map { it.message }.toString())
    }

    @Test
    fun `accepts names Kotlin Native allows`() {
        val findings = lint(
            """
            class SampleTest {
                fun `on Windows installs a connector`() = Unit
                fun `both sides' highest version - if the app speaks it!`() = Unit
                fun `a "quoted" name + 1 = 2 ^ 3`() = Unit
                fun plainName(`in`: Int) = Unit
            }
            """.trimIndent(),
        )

        assertEquals(0, findings.size, findings.map { it.message }.toString())
    }

    @Test
    fun `ignores references and strings`() {
        val findings = lint(
            """
            // `a, b`
            fun f(value: Any) = "x, y: ${'$'}value"
            """.trimIndent(),
        )

        assertEquals(0, findings.size, findings.map { it.message }.toString())
    }
}
