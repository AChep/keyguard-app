package com.artemchep.keyguard.feature.nativeaccount.model

/**
 * Everything one device holds of one account, and what it recorded when it took it. Every
 * rule of this module is a function of it, and a rule looks up an object only here.
 *
 * @property account the account the device belongs to.
 * @property person the device's person: the statement that made them.
 * @property device the device's own `deviceAdd`; null before it is enrolled.
 * @property statements the statements it took and keeps, by id.
 * @property keptBeside void `deviceAdd` statements it keeps as bytes beside a header of their
 * device. They never count.
 * @property headers the entry headers it holds, as entries of their chain or by id alone.
 * @property payloads the entries whose payload it holds.
 * @property erased the entries whose payload it erased.
 * @property foundVoid the statements it was offered and found void, which it does not keep.
 */
data class Holdings(
    val account: Account,
    val person: Id,
    val device: Id?,
    val statements: Map<Id, Statement>,
    val keptBeside: Map<Id, Statement>,
    val headers: Map<Id, EntryHeader>,
    val payloads: Set<Id>,
    val erased: Set<Id>,
    val foundVoid: Set<Id>,
) {
    val host: Id get() = account.host

    /** The statement [id], if the device holds it: one it keeps, or one kept beside a header. */
    fun statement(id: Id): Statement? = statements[id] ?: keptBeside[id]

    /** `true` if the device holds the statement [id], see [statement]. */
    fun holdsStatement(id: Id): Boolean = id in statements || id in keptBeside
}

/** The answer of a taking rule, and what the device holds after it. */
data class Taken<out A>(
    val answer: A,
    val holdings: Holdings,
)
