package com.artemchep.keyguard.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

/**
 * An empty placeholder and the first real text can have the same revision. Once the UI
 * has mounted the placeholder, it treats that first value as an echo of a keystroke.
 * Check only the initial argument, including models nested in a row constructor.
 */
class UnsafeTextFieldInitialValue(config: Config) :
    Rule(
        config,
        description = "Reports empty text field placeholders used to seed a shared state flow.",
    ) {
    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val name = (expression.calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
        if (name != "persistingStateIn" && name != "stateIn") return

        val arguments = expression.valueArguments
        val initial = arguments.firstOrNull { it.getArgumentName()?.asName?.asString() == "initialValue" }
            ?: arguments.getOrNull(INITIAL_VALUE_INDEX)?.takeUnless { it.isNamed() }
            ?: return

        val placeholders = initial.collectDescendantsOfType<KtDotQualifiedExpression>(
            canGoInside = { it !is KtLambdaExpression },
        ) { reference ->
            val selector = reference.selectorExpression as? KtNameReferenceExpression
            val receiver = reference.receiverExpression
            val model = (receiver as? KtDotQualifiedExpression)?.selectorExpression ?: receiver
            selector?.getReferencedName() == "empty" &&
                (model as? KtNameReferenceExpression)?.getReferencedName() in FIELD_MODELS
        }
        for (placeholder in placeholders) {
            report(
                Finding(
                    Entity.from(placeholder),
                    "An empty placeholder can hide the first value at the same text revision. " +
                        "Seed the field from its current TextCell with fieldStateIn or await the first real model.",
                ),
            )
        }
    }

    private companion object {
        const val INITIAL_VALUE_INDEX = 2
        val FIELD_MODELS = setOf("TextFieldModel", "TagsFieldModel")
    }
}
