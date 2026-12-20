package com.artemchep.keyguard.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import dev.detekt.test.location
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UnsafeTextFieldInitialValueTest {
    private fun lint(code: String) = UnsafeTextFieldInitialValue(Config.empty)
        .lint(code.trimIndent(), compile = false)

    @Test
    fun `reports direct and nested placeholders in positional arguments`() {
        val findings = lint(
            """
            val title = fields.persistingStateIn(scope, started, TextFieldModel.empty)
            val email = fields.stateIn(scope, started, EditorItem.Text.State(TextFieldModel.empty))
            """,
        )
        assertEquals(listOf(1, 2), findings.map { it.location.source.line })
        assertTrue(findings.all { "fieldStateIn" in it.message })
    }

    @Test
    fun `reports named initial values in any order including qualified and composite models`() {
        val findings = lint(
            """
            val user = fields.persistingStateIn(
                initialValue = EditorItem.Username.State(
                    value = com.artemchep.keyguard.feature.auth.common.TextFieldModel.empty,
                ),
                scope = scope,
                started = started,
            )
            val tags = models.stateIn(scope, started, initialValue = TagsFieldModel.empty)
            """,
        )
        assertEquals(listOf(3, 8), findings.map { it.location.source.line })
    }

    @Test
    fun `allows real seeds and ignores other uses of empty`() {
        val findings = lint(
            """
            val text = fields.persistingStateIn(scope, started, initialValue = state(handle.sink.value))
            val first = fields.persistingStateIn(scope, started)
            val empty = TextFieldModel.empty
            val other = fields.stateIn(scope, started, OtherModel.empty)
            val label = fields.stateIn(scope, started, "TextFieldModel.empty")
            val callback = fields.stateIn(scope, started, Row(onClick = { use(TextFieldModel.empty) }))
            val mapped = fields.map { TextFieldModel.empty }.stateIn(scope, started, current)
            val unrelated = something(scope, started, initialValue = TextFieldModel.empty)
            """,
        )
        assertTrue(findings.isEmpty(), findings.toString())
    }
}
