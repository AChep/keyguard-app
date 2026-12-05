package com.artemchep.keyguard.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import dev.detekt.test.location
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ComposeFreeSourceTest {
    // The snippets name Compose types that are not on the test classpath, so they are parsed
    // but never compiled. The rule is syntactic, so that is all it needs.
    private fun lint(code: String) = ComposeFreeSource(Config.empty)
        .lint(code, compile = false)

    @Test
    fun `reports a Compose import`() {
        val findings = lint(
            """
            package com.example

            import androidx.compose.runtime.Immutable

            @Immutable
            class Model(val name: String)
            """.trimIndent(),
        )

        assertEquals(1, findings.size, findings.map { it.message }.toString())
        val finding = findings.single()
        assertEquals(3, finding.location.source.line)
        assertEquals(1, finding.location.source.column)
        assertTrue(finding.message.contains("androidx.compose.runtime.Immutable"))
        assertTrue(finding.message.contains("Compose-free"))
    }

    @Test
    fun `reports aliased and star Compose imports`() {
        val findings = lint(
            """
            import androidx.compose.ui.graphics.Color as ComposeColor
            import androidx.compose.runtime.*
            """.trimIndent(),
        )

        assertEquals(2, findings.size, findings.map { it.message }.toString())
        assertEquals(listOf(1, 2), findings.map { it.location.source.line })
        assertTrue(findings[0].message.contains("androidx.compose.ui.graphics.Color"))
        assertTrue(findings[1].message.contains("androidx.compose.runtime"))
    }

    @Test
    fun `reports a fully qualified call`() {
        val findings = lint(
            """
            fun convert(event: Any) =
                androidx.compose.ui.input.key.KeyEvent(event)
            """.trimIndent(),
        )

        assertEquals(1, findings.size, findings.map { it.message }.toString())
        val finding = findings.single()
        assertEquals(2, finding.location.source.line)
        assertEquals(5, finding.location.source.column)
        assertTrue(finding.message.contains("androidx.compose.ui.input.key.KeyEvent"))
    }

    @Test
    fun `reports fully qualified types`() {
        val findings = lint(
            """
            @androidx.compose.runtime.Immutable
            class Holder(
                val state: androidx.compose.runtime.State<String>,
            )

            typealias Paint = androidx.compose.ui.graphics.painter.Painter
            """.trimIndent(),
        )

        assertEquals(3, findings.size, findings.map { it.message }.toString())
        assertEquals(listOf(1, 3, 6), findings.map { it.location.source.line })
        assertTrue(findings[0].message.contains("androidx.compose.runtime.Immutable"))
        assertTrue(findings[1].message.contains("androidx.compose.runtime.State"))
        assertTrue(findings[2].message.contains("androidx.compose.ui.graphics.painter.Painter"))
        // The location spans the qualified name, starting at `androidx`.
        assertEquals(16, findings[1].location.source.column)
    }

    @Test
    fun `reports each reference once`() {
        val findings = lint(
            """
            import androidx.compose.ui.graphics.Color

            fun tint(
                color: androidx.compose.runtime.State<androidx.compose.ui.graphics.Color>,
            ) = androidx.compose.ui.graphics.Color.Red.copy(alpha = 0.5f)
            """.trimIndent(),
        )

        assertEquals(4, findings.size, findings.map { it.message }.toString())
        assertTrue(findings.last().message.contains("androidx.compose.ui.graphics.Color.Red.copy"))
    }

    @Test
    fun `reports class literals and callable references`() {
        val findings = lint(
            """
            val type = androidx.compose.ui.graphics.Color::class
            val reference = androidx.compose.runtime.State<String>::value
            """.trimIndent(),
        )

        assertEquals(2, findings.size, findings.map { it.message }.toString())
    }

    @Test
    fun `accepts Compose Multiplatform resources`() {
        val findings = lint(
            """
            import org.jetbrains.compose.resources.StringResource

            class Text(val res: StringResource)

            fun other(res: org.jetbrains.compose.resources.StringResource) = res
            """.trimIndent(),
        )

        assertEquals(0, findings.size, findings.map { it.message }.toString())
    }

    @Test
    fun `accepts ordinary code`() {
        val findings = lint(
            """
            package com.artemchep.keyguard.common.model

            import kotlinx.coroutines.flow.StateFlow
            import androidx.collection.ArrayMap

            /** Compose adapters live in [androidx.compose.ui.graphics.Color] extensions. */
            class Model(
                val state: StateFlow<String>,
                val map: ArrayMap<String, String>,
            ) {
                // androidx.compose.ui.graphics.Color in a comment is not a reference.
                val text = "androidx.compose.ui.graphics.Color"
            }
            """.trimIndent(),
        )

        assertEquals(0, findings.size, findings.map { it.message }.toString())
    }

    @Test
    fun `accepts names that only start like Compose`() {
        val findings = lint(
            """
            import androidx.composex.Thing
            import com.example.androidx.compose.Thing as Other

            val value = compose.androidx.Thing
            """.trimIndent(),
        )

        assertEquals(0, findings.size, findings.map { it.message }.toString())
    }
}
