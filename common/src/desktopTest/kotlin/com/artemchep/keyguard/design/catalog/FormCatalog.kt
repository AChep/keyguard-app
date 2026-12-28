package com.artemchep.keyguard.design.catalog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.home.vault.component.ItemGroup
import com.artemchep.keyguard.ui.DefaultFab
import com.artemchep.keyguard.ui.EmailFlatTextField
import com.artemchep.keyguard.ui.ExpandedIfNotEmpty
import com.artemchep.keyguard.ui.FabState
import com.artemchep.keyguard.ui.FlatTextField
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.MutableFabScope
import com.artemchep.keyguard.ui.PasswordFlatTextField
import com.artemchep.keyguard.ui.UrlFlatTextField
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha

private const val GROUP = "forms"

internal val formEntries = listOf(
    CatalogEntry("text-field", GROUP, "Plain text input, and its states.") { TextFieldSample() },
    CatalogEntry("text-field-types", GROUP, "Input of a URL, an email or a secret.") { TextFieldTypesSample() },
    CatalogEntry("buttons", GROUP, "One main action per screen, the rest quieter.") { ButtonsSample() },
    CatalogEntry("expanded", GROUP, "Content that appears with a value or a choice.") { ExpandedSample() },
)

/** An editable field. A `null` onChange in the model disables the field. */
internal fun sampleField(
    text: String = "",
    hint: String? = null,
    error: String? = null,
    enabled: Boolean = true,
) = TextFieldModel(
    text = text,
    hint = hint,
    error = error,
    onChange = { _: String -> }.takeIf { enabled },
)

@Composable
private fun TextFieldSample() = CatalogPage {
    val modifier = Modifier.padding(horizontal = Dimens.fieldHorizontalPadding)
    FlatTextField(modifier = modifier, label = "Empty", value = sampleField())
    Spacer(Modifier.height(16.dp))
    FlatTextField(
        modifier = modifier,
        label = "With an error",
        value = sampleField(text = "my bucket", error = "Remove the spaces"),
    )
    Spacer(Modifier.height(16.dp))
    FlatTextField(modifier = modifier, label = "Disabled", value = sampleField(text = "us-east-1", enabled = false))
    Spacer(Modifier.height(16.dp))
    ItemGroup {
        item {
            FlatTextField(
                modifier = modifier,
                label = "First of a group",
                value = sampleField(text = "keyguard-backups"),
                singleLine = true,
            )
        }
        item {
            // Fields have 3 dp between them, like the rows of a list.
            Spacer(Modifier.height(3.dp))
            FlatTextField(
                modifier = modifier,
                label = "Last of a group",
                value = sampleField(text = "vaults/personal.kdbx"),
                singleLine = true,
                trailing = {
                    IconButton(onClick = {}) {
                        Icon(Icons.Outlined.FolderOpen, contentDescription = "Browse")
                    }
                },
            )
        }
    }
    FieldNote("A note under a field explains it, in bodyMedium.")
}

@Composable
private fun TextFieldTypesSample() = CatalogPage {
    val modifier = Modifier.padding(horizontal = Dimens.fieldHorizontalPadding)
    UrlFlatTextField(modifier = modifier, value = sampleField(text = "https://vault.example.com"))
    Spacer(Modifier.height(16.dp))
    ItemGroup {
        item {
            EmailFlatTextField(modifier = modifier, value = sampleField(text = "alice@example.com"))
        }
        item {
            Spacer(Modifier.height(3.dp))
            PasswordFlatTextField(modifier = modifier, value = sampleField(text = "correct horse"))
        }
    }
}

/** Secondary text below a field, aligned with bare text. */
@Composable
internal fun FieldNote(text: String) {
    Text(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimens.textHorizontalPadding, vertical = 8.dp),
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = LocalContentColor.current.combineAlpha(MediumEmphasisAlpha),
    )
}

@Composable
private fun ButtonsSample() = CatalogPage {
    ButtonSample("Button: the main action of the content") {
        Button(onClick = {}) { Text("Sign in") }
        Button(onClick = {}, enabled = false) { Text("Disabled") }
    }
    ButtonSample("FilledTonalButton: an action that matters less") {
        FilledTonalButton(onClick = {}) { Text("Choose a folder") }
    }
    ButtonSample("OutlinedButton: rare, next to a filled one") {
        OutlinedButton(onClick = {}) { Text("Try another way") }
    }
    ButtonSample("TextButton: dialog actions, links to help") {
        TextButton(onClick = {}) { Text("Cancel") }
        TextButton(onClick = {}) { Text("OK") }
    }
    ButtonSample("IconButton: toolbar and trailing actions") {
        IconButton(onClick = {}) { Icon(Icons.Outlined.Edit, contentDescription = "Edit") }
        IconButton(onClick = {}) { Icon(Icons.Outlined.Settings, contentDescription = "Settings") }
    }
    ButtonSample("DefaultFab: the main action of the screen") {
        val scope = remember {
            MutableFabScope(
                state = mutableStateOf(FabState(onClick = {}, model = null)),
                expanded = mutableStateOf(true),
            )
        }
        scope.DefaultFab(
            icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
            text = { Text("Add") },
        )
    }
}

@Composable
private fun ColumnScope.ButtonSample(
    title: String,
    buttons: @Composable () -> Unit,
) {
    FieldNote(title)
    Row(
        modifier = Modifier.padding(horizontal = Dimens.buttonHorizontalPadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        buttons()
    }
}

@Composable
private fun ExpandedSample() = CatalogPage {
    FieldNote("null hides the content")
    ExpandedIfNotEmpty(valueOrNull = null as String?) { FieldNote("Never drawn: $it") }
    FieldNote("A value expands it")
    ExpandedIfNotEmpty(valueOrNull = "The value") { value ->
        Column(Modifier.padding(horizontal = Dimens.fieldHorizontalPadding)) {
            FlatTextField(label = "Shown while there is a value", value = sampleField(text = value))
        }
    }
}
