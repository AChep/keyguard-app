package com.artemchep.keyguard.detekt

import com.intellij.psi.PsiElement
import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtPackageDirective
import org.jetbrains.kotlin.psi.KtUserType

/**
 * Keeps a source file free of Compose (`androidx.compose.*`) references.
 *
 * Domain models and the screen-state producer scope must compile without Compose, so that
 * they can later move into a Compose-free module. The rule's `includes`/`excludes` config
 * selects the files this applies to.
 *
 * Imports are reported, and so are fully qualified references in expressions and types, so
 * spelling out the name does not get around the check. Compose Multiplatform resources
 * (`org.jetbrains.compose.resources`) are not Compose UI and stay allowed.
 *
 * The check is syntactic and needs no type resolution.
 */
class ComposeFreeSource(
    config: Config,
) : Rule(
    config,
    description = "Reports references to androidx.compose in files that must stay Compose-free.",
) {

    override fun visitImportDirective(importDirective: KtImportDirective) {
        // No super call: the imported name is a qualified expression too, and would be
        // reported a second time.
        val name = importDirective.importedFqName?.asString() ?: return
        if (name == COMPOSE || name.startsWith("$COMPOSE.")) {
            reportReference(importDirective, name)
        }
    }

    override fun visitPackageDirective(directive: KtPackageDirective) {
        // A package name declares a name rather than referencing one.
    }

    override fun visitDotQualifiedExpression(expression: KtDotQualifiedExpression) {
        super.visitDotQualifiedExpression(expression)

        // `androidx.compose.ui.Modifier` nests to the left, so each reference holds exactly
        // one innermost `androidx.compose`.
        val receiver = expression.receiverExpression as? KtNameReferenceExpression ?: return
        val selector = expression.selectorExpression as? KtNameReferenceExpression ?: return
        if (receiver.getReferencedName() != ROOT || selector.getReferencedName() != PACKAGE) {
            return
        }

        // Widen to the whole qualified name, ending at the first call: in
        // `androidx.compose.ui.input.key.KeyEvent(event)` that is `KeyEvent`.
        var outermost: KtDotQualifiedExpression = expression
        val segments = mutableListOf(ROOT, PACKAGE)
        while (true) {
            val parent = outermost.parent as? KtDotQualifiedExpression ?: break
            if (parent.receiverExpression != outermost) break
            val next = parent.selectorExpression
            segments += next?.referencedName() ?: break
            outermost = parent
            if (next is KtCallExpression) break
        }
        reportReference(outermost, segments.joinToString("."))
    }

    override fun visitUserType(type: KtUserType) {
        super.visitUserType(type)

        // A type `androidx.compose.runtime.State<T>` is a chain of user types whose innermost
        // qualifier is `androidx`.
        val qualifier = type.qualifier ?: return
        if (qualifier.qualifier != null ||
            qualifier.referencedName != ROOT ||
            type.referencedName != PACKAGE
        ) {
            return
        }

        var outermost: KtUserType = type
        val segments = mutableListOf(ROOT, PACKAGE)
        while (true) {
            val parent = outermost.parent as? KtUserType ?: break
            if (parent.qualifier != outermost) break
            segments += parent.referencedName ?: break
            outermost = parent
        }
        reportReference(outermost, segments.joinToString("."))
    }

    private fun KtExpression.referencedName(): String? = when (this) {
        is KtNameReferenceExpression -> getReferencedName()
        is KtCallExpression -> (calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
        else -> null
    }

    private fun reportReference(element: PsiElement, name: String) {
        report(
            Finding(
                Entity.from(element),
                "This file must stay Compose-free, but it references $name. Put the code " +
                    "that needs Compose in a separate adapter file. The Compose-free files are " +
                    "set by ComposeFreeSource in config/detekt/detekt-custom-rules.yml.",
            ),
        )
    }

    private companion object {
        const val ROOT = "androidx"
        const val PACKAGE = "compose"
        const val COMPOSE = "$ROOT.$PACKAGE"
    }
}
