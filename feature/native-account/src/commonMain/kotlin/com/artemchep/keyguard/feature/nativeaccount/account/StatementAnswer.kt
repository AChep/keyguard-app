package com.artemchep.keyguard.feature.nativeaccount.account

/** A device's answer to a statement it is offered. */
enum class StatementAnswer {
    /** Taken. */
    Take,

    /** Held already, or kept beside a header. */
    Have,

    /** Void, and kept as bytes beside a header of its device. */
    Keep,

    /** A guest's statement whose `personAdd` it lacks. */
    Wait,

    /** The statement fails signature, authority or account checks. */
    Refuse,

    /** A removal invalidates this statement. */
    Void,
}
