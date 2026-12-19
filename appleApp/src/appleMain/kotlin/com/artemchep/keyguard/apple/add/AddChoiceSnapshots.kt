package com.artemchep.keyguard.apple.add

import com.artemchep.keyguard.feature.editor.model.EditorItem

internal fun AddFormSnapshotBuilder.enumSnapshot(item: EditorItem.Enum): AddItemSnapshot {
    val st = item.state.value
    return snapshot(
        item.id,
        AddItemKind.ENUM_FIELD,
        title = item.label,
        enumValue = st.value,
        options = actionList("${item.id}:enum", st.dropdown),
    )
}

internal fun AddFormSnapshotBuilder.switchSnapshot(item: EditorItem.Switch): AddItemSnapshot {
    val m = item.state.value
    m.onChange?.let { switchHandlers[item.id] = it }
    return snapshot(
        item.id,
        AddItemKind.SWITCH_FIELD,
        title = item.title,
        text = item.text,
        switchValue = m.checked,
        switchEnabled = m.onChange != null,
        switchId = item.id,
    )
}

internal fun AddFormSnapshotBuilder.dateMonthYearSnapshot(item: EditorItem.DateMonthYear): AddItemSnapshot {
    val st = item.state.value
    actionHandlers["${item.id}:pick"] = st.onClick
    return snapshot(
        item.id,
        AddItemKind.DATE_MONTH_YEAR,
        title = item.label,
        fields = listOf(
            textField("${item.id}:month", st.month, null, false, false),
            textField("${item.id}:year", st.year, null, false, false),
        ),
        actions = listOf(AddActionSnapshot("${item.id}:pick", "", false)),
    )
}

internal fun AddFormSnapshotBuilder.dateSnapshot(item: EditorItem.Date): AddItemSnapshot {
    val st = item.state.value
    actionHandlers["${item.id}:pick"] = st.onClick
    return snapshot(
        item.id,
        AddItemKind.DATE_MONTH_YEAR,
        title = item.label,
        fields = listOf(
            textField(item.id, st.value, null, false, false),
        ),
        actions = listOf(AddActionSnapshot("${item.id}:pick", "", false)),
    )
}

internal fun AddFormSnapshotBuilder.dateTimeSnapshot(item: EditorItem.DateTime): AddItemSnapshot {
    val st = item.state.value
    actionHandlers["${item.id}:date"] = st.onSelectDate
    actionHandlers["${item.id}:time"] = st.onSelectTime
    return snapshot(
        item.id,
        AddItemKind.DATE_TIME,
        dateText = st.date,
        timeText = st.time,
        actions = listOf(
            AddActionSnapshot("${item.id}:date", st.date, false),
            AddActionSnapshot("${item.id}:time", st.time, false),
        ),
    )
}

internal fun AddFormSnapshotBuilder.addSnapshot(item: EditorItem.AddRow): AddItemSnapshot = snapshot(
    item.id,
    AddItemKind.ADD,
    title = item.text,
    options = actionList("${item.id}:add", item.actions),
)

internal fun AddFormSnapshotBuilder.suggestionSnapshot(item: EditorItem.Suggestion): AddItemSnapshot {
    val st = item.state.value
    val opts = st.items.mapIndexed { index, s ->
        val id = "${item.id}:sugg:$index"
        s.onClick?.let { actionHandlers[id] = it }
        AddActionSnapshot(id = id, title = s.text, selected = s.selected)
    }
    return snapshot(item.id, AddItemKind.SUGGESTION, options = opts)
}
