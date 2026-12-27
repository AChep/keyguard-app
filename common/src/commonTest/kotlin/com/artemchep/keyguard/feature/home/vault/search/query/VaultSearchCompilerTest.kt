package com.artemchep.keyguard.feature.home.vault.search.query

import com.artemchep.keyguard.feature.home.vault.VaultRoute
import com.artemchep.keyguard.feature.home.vault.search.engine.DefaultSearchTokenizer
import com.artemchep.keyguard.feature.home.vault.search.query.compiler.DefaultVaultSearchQueryCompiler
import com.artemchep.keyguard.feature.home.vault.search.query.compiler.CompiledColdTextClause
import com.artemchep.keyguard.feature.home.vault.search.query.compiler.CompiledHotTextClause
import com.artemchep.keyguard.feature.home.vault.search.query.compiler.VaultTextField
import com.artemchep.keyguard.feature.home.vault.search.query.parser.DefaultVaultSearchParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class VaultSearchCompilerTest {
    private val parser = DefaultVaultSearchParser()
    private val compiler = DefaultVaultSearchQueryCompiler(DefaultSearchTokenizer())

    @Test
    fun `keeps unknown qualifiers as plain text clause`() {
        val parsed = parser.parse("unknown:alpha")
        val plan = compiler.compile(parsed, VaultRoute.Args.SearchBy.ALL)

        assertEquals(1, plan.positiveClauses.size)
        val clause = assertIs<CompiledHotTextClause>(plan.positiveClauses.single())
        assertTrue(VaultTextField.Title in clause.fields)
        assertEquals(listOf("unknown", "alpha"), clause.tokenization.terms)
    }

    @Test
    fun `keeps unknown qualifiers in password search as password clause`() {
        val parsed = parser.parse("unknown:alpha")
        val plan = compiler.compile(parsed, VaultRoute.Args.SearchBy.PASSWORD)

        assertEquals(1, plan.positiveClauses.size)
        val clause = assertIs<CompiledColdTextClause>(plan.positiveClauses.single())
        assertEquals(VaultTextField.Password, clause.field)
        assertEquals(listOf("unknown", "alpha"), clause.tokenization.terms)
    }

    @Test
    fun `keeps url-like free text queries intact`() {
        val parsed = parser.parse("https://example.com")
        val plan = compiler.compile(parsed, VaultRoute.Args.SearchBy.ALL)

        assertEquals(1, plan.positiveClauses.size)
        val clause = assertIs<CompiledHotTextClause>(plan.positiveClauses.single())
        assertTrue(VaultTextField.Url in clause.fields)
        assertEquals(
            listOf("https", "example", "com"),
            clause.tokenization.terms,
        )
    }

    @Test
    fun `keeps host qualifier as domain alias`() {
        val parsed = parser.parse("host:example.com")
        val plan = compiler.compile(parsed, VaultRoute.Args.SearchBy.ALL)

        val clause = assertIs<CompiledHotTextClause>(plan.positiveClauses.single())
        assertEquals(
            setOf(
                VaultTextField.Host,
                VaultTextField.PasskeyRpId,
            ),
            clause.fields,
        )
    }

    @Test
    fun `text qualifiers search only their own fields`() {
        val fieldsByQualifier = mapOf(
            "attachment" to setOf(VaultTextField.AttachmentName),
            "passkey" to setOf(VaultTextField.PasskeyRpId, VaultTextField.PasskeyDisplayName),
            "card-brand" to setOf(VaultTextField.CardBrand),
        )
        fieldsByQualifier.forEach { (qualifier, fields) ->
            val parsed = parser.parse("$qualifier:alpha")
            val plan = compiler.compile(parsed, VaultRoute.Args.SearchBy.ALL)

            val clause = assertIs<CompiledHotTextClause>(plan.positiveClauses.single())
            assertEquals(fields, clause.fields, qualifier)
        }
    }

    @Test
    fun `removed qualifiers fall back to plain text clauses`() {
        val parsed = parser.parse("type:login favorite:true reprompt:true otp:true attachments:true passkeys:true")
        val plan = compiler.compile(parsed, VaultRoute.Args.SearchBy.ALL)

        assertEquals(6, plan.positiveClauses.size)
        plan.positiveClauses.forEach { clause ->
            assertIs<CompiledHotTextClause>(clause)
        }
    }
}
