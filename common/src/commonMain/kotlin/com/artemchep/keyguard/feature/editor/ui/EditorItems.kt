package com.artemchep.keyguard.feature.editor.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.getShapeState
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.filepicker.FileDrop
import com.artemchep.keyguard.feature.filepicker.FileDropTargetBox
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.ui.skeleton.SkeletonText
import com.artemchep.keyguard.ui.skeleton.SkeletonTextField
import com.artemchep.keyguard.ui.theme.Dimens

private const val SKELETON_TITLE_WIDTH = 0.75f
private const val SKELETON_SUBTITLE_WIDTH = 0.4f

internal val editorFieldPadding = PaddingValues(
    horizontal = 8.dp,
)

context(editorScope: EditorScreenScope)
fun LazyListScope.editorSkeletonItems() {
    item("items.skeleton.1") {
        SkeletonTextField(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimens.horizontalPadding),
        )
    }
    item("items.skeleton.2") {
        SkeletonTextField(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimens.horizontalPadding),
        )
    }
    item("items.skeleton.3") {
        SkeletonText(
            modifier = Modifier
                .fillMaxWidth(SKELETON_TITLE_WIDTH)
                .padding(horizontal = Dimens.horizontalPadding),
            style = MaterialTheme.typography.labelMedium,
        )
    }
    item("items.skeleton.4") {
        SkeletonText(
            modifier = Modifier
                .fillMaxWidth(SKELETON_SUBTITLE_WIDTH)
                .padding(horizontal = Dimens.horizontalPadding),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

fun editorItemShapeState(
    list: List<EditorItem>,
    index: Int,
): Int {
    val group = list[index].shapeGroup()
    return getShapeState(list, index) { item, _ -> group != null && group == item.shapeGroup() }
}

private fun EditorItem.shapeGroup() = when (this) {
    is EditorItem.Username, is EditorItem.Password -> EditorItem.Username::class

    is EditorItem.Text, is EditorItem.Date -> EditorItem.Text::class

    is EditorItem.Title, is EditorItem.Totp, is EditorItem.Passkey,
    is EditorItem.Attachment, is EditorItem.Url, is EditorItem.Link,
    is EditorItem.CustomField, is EditorItem.Tags,
    -> this::class

    else -> null
}

@Composable
context(editorScope: EditorScreenScope)
fun EditorItemContent(
    modifier: Modifier = Modifier,
    item: EditorItem,
    shapeState: Int,
) = when (item) {
    is EditorItem.Title -> {
        TitleTextField(
            modifier = modifier,
            item = item,
            shapeState = shapeState,
        )
    }

    is EditorItem.Username -> {
        UsernameTextField(
            modifier = modifier,
            item = item,
            shapeState = shapeState,
        )
    }

    is EditorItem.Password -> {
        PasswordTextField(
            modifier = modifier,
            item = item,
            shapeState = shapeState,
        )
    }

    is EditorItem.Totp -> {
        TotpTextField(
            modifier = modifier,
            item = item,
            shapeState = shapeState,
        )
    }

    is EditorItem.Url -> {
        UrlTextField(
            modifier = modifier,
            item = item,
            shapeState = shapeState,
        )
    }

    is EditorItem.Link -> {
        LinkField(
            modifier = modifier,
            item = item,
            shapeState = shapeState,
        )
    }

    // A stored Send file and its replacement share a row ID but have independent name buffers.
    is EditorItem.Attachment -> key(item.state) {
        AttachmentTextField(
            modifier = modifier,
            item = item,
            shapeState = shapeState,
        )
    }

    is EditorItem.Passkey -> {
        PasskeyField(
            modifier = modifier,
            item = item,
            shapeState = shapeState,
        )
    }

    is EditorItem.Note -> {
        NoteTextField(
            modifier = modifier,
            item = item,
            shapeState = shapeState,
        )
    }

    is EditorItem.SshKey -> {
        SshKeyField(
            modifier = modifier,
            item = item,
            shapeState = shapeState,
        )
    }

    is EditorItem.GpgKey -> {
        GpgKeyField(
            modifier = modifier,
            item = item,
            shapeState = shapeState,
        )
    }

    is EditorItem.Text -> {
        EditorTextField(
            modifier = modifier,
            item = item,
            shapeState = shapeState,
        )
    }

    is EditorItem.DateMonthYear -> {
        DateMonthYearField(
            modifier = modifier,
            item = item,
        )
    }

    is EditorItem.Date -> {
        DateField(
            modifier = modifier,
            item = item,
            shapeState = shapeState,
        )
    }

    is EditorItem.DateTime -> {
        DateTimeField(
            modifier = modifier,
            item = item,
        )
    }

    is EditorItem.Switch -> {
        SwitchField(
            modifier = modifier,
            item = item,
            shapeState = shapeState,
        )
    }

    is EditorItem.Suggestion -> {
        SuggestionItem(
            modifier = modifier,
            item = item,
        )
    }

    is EditorItem.Enum -> {
        EnumItem(
            modifier = modifier,
            item = item,
        )
    }

    is EditorItem.CustomField -> {
        CustomFieldContent(
            modifier = modifier,
            item = item,
            shapeState = shapeState,
        )
    }

    is EditorItem.Tags -> {
        TagsField(
            modifier = modifier,
            item = item,
            shapeState = shapeState,
        )
    }

    is EditorItem.Section -> {
        SectionItem(
            modifier = modifier,
            item = item,
        )
    }

    is EditorItem.AddRow -> {
        AddRowItem(
            modifier = modifier,
            item = item,
        )
    }
}

@Composable
internal fun FileDropField(
    modifier: Modifier = Modifier,
    containerPadding: PaddingValues = PaddingValues(0.dp),
    fileDrop: FileDrop?,
    content: @Composable BoxScope.() -> Unit,
) {
    FileDropTargetBox(
        modifier = modifier,
        text = fileDrop?.text.orEmpty(),
        onFileDrop = fileDrop?.onFileDrop,
        overlayPadding = containerPadding,
    ) {
        Box(
            modifier = Modifier
                .padding(containerPadding),
            content = content,
        )
    }
}
