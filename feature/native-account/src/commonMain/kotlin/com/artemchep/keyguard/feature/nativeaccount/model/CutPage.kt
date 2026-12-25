package com.artemchep.keyguard.feature.nativeaccount.model

/** A required reference, independent of the optional predecessor hints in StatementBase. */
data class CutReference(
    val tail: Id,
    val count: ULong,
)

@Suppress("MagicNumber") // Statement kinds assigned by the wire format.
enum class CutScope(val kind: ULong) {
    Person(4uL),
    Grant(8uL),
    Device(14uL),
}

data class CutFragment(
    val chain: ChainId,
    val ends: List<Id>,
)

/** An inert host statement. Only a removal naming the complete sequence applies its evidence. */
data class CutPage(
    override val base: StatementBase,
    val scope: CutScope,
    val target: Id,
    val index: ULong,
    val previous: Id?,
    val last: List<Id>,
    val fragments: List<CutFragment>,
) : Statement
