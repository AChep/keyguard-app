package com.artemchep.keyguard.detekt

import dev.detekt.api.Rule
import dev.detekt.api.RuleSetProvider
import org.junit.jupiter.api.Test
import java.io.File
import java.lang.reflect.Modifier
import java.util.ServiceLoader
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class KeyguardRuleSetProviderTest {
    @Test
    fun `registers the keyguard rule set through ServiceLoader`() {
        val provider = ServiceLoader.load(
            RuleSetProvider::class.java,
            KeyguardRuleSetProvider::class.java.classLoader,
        ).firstOrNull { it is KeyguardRuleSetProvider }

        assertNotNull(provider, "KeyguardRuleSetProvider is not registered in META-INF/services")
        assertEquals("keyguard", provider.ruleSetId.value)
    }

    @Test
    fun `provides every Keyguard rule`() {
        val ruleSet = KeyguardRuleSetProvider().instance()

        val rules = ruleSet.rules.keys.map { it.value }
        assertEquals(
            compiledRules().map { it.simpleName }.sorted(),
            rules.sorted(),
            "A rule that is not in the rule set never runs, whatever the config says.",
        )
    }

    /** Every rule class that is compiled next to the provider. */
    private fun compiledRules(): List<Class<*>> {
        val provider = KeyguardRuleSetProvider::class.java
        val root = File(provider.protectionDomain.codeSource.location.toURI())
        return root.walkTopDown()
            .filter { it.extension == "class" }
            .map { file ->
                val name = file.relativeTo(root).invariantSeparatorsPath
                    .removeSuffix(".class")
                    .replace('/', '.')
                Class.forName(name, false, provider.classLoader)
            }
            .filter { Rule::class.java.isAssignableFrom(it) && !Modifier.isAbstract(it.modifiers) }
            .toList()
    }
}
