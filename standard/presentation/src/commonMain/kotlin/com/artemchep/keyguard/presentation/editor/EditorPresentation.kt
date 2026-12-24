package com.artemchep.keyguard.presentation.editor

/** Describe what is being entered. Keyboard and display formatting belong to each renderer. */
enum class EditorTextPurpose { Text, Code, Digits, Email, Phone, CardNumber }

enum class EditorDecoration { Terminal, Visibility, Deletion, Expiration }

enum class EditorActionIcon { MoveUp, MoveDown, Remove, Link, Apps, Placeholder, Visibility, Reprompt }

/** Stable identity and localized content shared by menus, toolbar actions and repeatable rows. */
data class EditorAction(
    val id: String,
    val title: String,
    val text: String? = null,
    val icon: EditorActionIcon? = null,
    val indicator: Indicator? = null,
    val selected: Boolean = false,
    val danger: Boolean = false,
    val startsSection: Boolean = false,
    val onToggle: ((Boolean) -> Unit)? = null,
    val onClick: (() -> Unit)?,
) {
    enum class Indicator { Radio, Checkbox, Chevron }
}
