package com.artemchep.keyguard.feature.detail

import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.transformShapes

/** One collector's last layout. An ID alone cannot tell whether a row's actions changed. */
internal class DetailRowShapes {
    private var source = emptyList<VaultViewItem>()
    private var shaped = emptyList<VaultViewItem>()

    fun apply(rows: List<VaultViewItem>): List<VaultViewItem> {
        if (rows.size == source.size && rows.indices.all { rows[it] === source[it] }) return shaped
        // The first sync timestamp or a delayed section can shift all the rows below it.
        val positions = if (rows.size == source.size) null else source.indices.associateBy { source[it].id }
        shaped = rows.transformShapes { index, shape ->
            val oldIndex = positions?.get(rows[index].id) ?: index
            if (rows[index] === source.getOrNull(oldIndex)) {
                shaped[oldIndex].takeIf { (it as? VaultViewItem.Groupable<*>)?.shapeState == shape }
            } else {
                null
            }
        }
        source = rows
        return shaped
    }
}
