package com.artemchep.keyguard.feature.nativeaccount.chain

/** A device's answer to an entry, a header by id, or a payload it is offered. */
enum class EntryAnswer {
    /** The header taken, and its payload if one came with it. */
    Take,

    /** Held already, and no payload taken. */
    Have,

    /** It held the header; now the payload too. */
    Payload,

    /** A payload it erased, taken again. */
    Refetch,

    /** Missing signing or authorization statements, access, or the preceding `prev` header. */
    Wait,

    /** Invalid signature or write authority, or a private header offered by id. */
    Refuse,

    /** Of a covered chain, and no cut-off lets it in. */
    Outside,

    /** It holds no key `gen` names, of the entry's collection. */
    NoKey,

    /** The device has stopped, or the payload is of a collection it no longer reads. */
    Stopped,
}
