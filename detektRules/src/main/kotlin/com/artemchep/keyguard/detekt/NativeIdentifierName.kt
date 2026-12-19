package com.artemchep.keyguard.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtNamedDeclaration

/**
 * Reports declaration names that Kotlin/Native rejects with "Name contains illegal
 * characters", such as a test name with a comma. The JVM accepts them, so the error only
 * shows up once a native target compiles the file.
 *
 * The characters mirror `FirNativeIdentifierChecker` of Kotlin 2.4.21. The rule needs no type
 * resolution; the config's `includes` limit it to the source sets that compile for native.
 */
class NativeIdentifierName(
    config: Config,
) : Rule(
    config,
    description = "Reports declaration names with characters that Kotlin/Native rejects.",
) {
    override fun visitNamedDeclaration(declaration: KtNamedDeclaration) {
        super.visitNamedDeclaration(declaration)

        val identifier = declaration.nameIdentifier ?: return
        val name = declaration.name ?: return
        val illegal = name.filter { it in ILLEGAL_CHARS }.toSet()
        if (illegal.isEmpty()) return
        report(
            Finding(
                Entity.from(identifier),
                "Kotlin/Native rejects the characters " +
                    illegal.joinToString(" ") { "'$it'" } +
                    " in names. Remove or replace them.",
            ),
        )
    }

    private companion object {
        const val ILLEGAL_CHARS = ".;,()[]{}/<>:\\$&~*?#|§%@"
    }
}
