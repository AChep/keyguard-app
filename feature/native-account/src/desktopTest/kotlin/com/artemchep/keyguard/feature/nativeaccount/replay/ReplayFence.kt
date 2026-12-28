package com.artemchep.keyguard.feature.nativeaccount.replay

/**
 * Why a part of a trace is applied, not judged (the replay inventory). A part a rule of the
 * module decides is judged by it, so no reason here says that its rule is missing.
 */
enum class Verdict(val label: String) {
    /** A script set it directly, or it is the model's bookkeeping, which no device decides. */
    HarnessOwn("the harness's own"),

    /** A modified app's choice: nothing honest decides it. */
    ModifiedApp("a modified app's choice"),

    /**
     * The model has no such rule, or no history has the case.
     */
    NotInModel("not in the model or not in a history"),
}

/** A reason to apply a part, with its [verdict] and [why]. */
class Applied(
    val verdict: Verdict,
    val why: String,
)

/**
 * The fence around the replay: every reason it may apply a part for, and the counts it must
 * print for each suite ([REPLAY_COUNTS], and the pass's [PASS_COUNTS]), which are fixed since
 * the traces are. A judge that stops running, or a part applied for a new reason, fails the
 * replay.
 */
object ReplayFence {
    private val SIGNED = listOf(
        "collectionDelete", "create", "deviceAdd", "deviceCut", "deviceRemove", "futureKind", "grant",
        "personAdd", "personRemove", "purge", "rekey", "rename", "revoke", "settings",
    )

    private val harness = Verdict.HarnessOwn
    private val modified = Verdict.ModifiedApp
    private val notInModel = Verdict.NotInModel

    /** Every reason to apply a part, with its verdict. */
    val APPLIED: Map<String, Applied> = buildMap {
        fun put(
            what: String,
            verdict: Verdict,
            why: String,
        ) = put(what, Applied(verdict, why))

        // Objects and devices: what the harness makes.
        put(
            "offer s: unknown kind refused before judgement",
            harness,
            "The synthetic futureKind has no typed statement. StatementsTest checks the decoder refusal.",
        )
        put("obj: the typed values built", harness, "An object enters the world; the codec's tests read real bytes.")
        put("amend: an object changed by a script", harness, "A real id is a hash: only a script changes an object.")
        put("device: the harness's own", harness, "A device is made, holding nothing yet.")
        put("restore: the harness's own", harness, "A device restored onto itself from a backup.")
        put("clone: the harness's own", harness, "A device cloned from a backup to a second machine.")
        put("backup: the harness's own", harness, "A backup of a device's store.")
        put("devs: the harness's own", harness, "The devices of the world, which an ask's whom is judged against.")
        put("end", harness, "The history ended: every device is compared.")
        // What a device holds, changed outside the rules (`hold`).
        put("hold: a script sets what the device holds", harness, "A history's script.")
        put("hold: a store restored from a backup, or cloned", harness, "restore, clone, a_branch.")
        put("hold: a modified app keeps what it likes", modified, "Its holdings are its own choice.")
        put(
            "hold: enrolment, the device's own deviceAdd and id",
            notInModel,
            "Pairing is not in the model; the pair package's tests judge it.",
        )
        put(
            "hold: a new device starts with another device's store",
            notInModel,
            "The model copies a store where the Kotlin implementation pairs and then syncs.",
        )
        // The writer.
        put("write: a modified app's entry", modified, "What it writes and holds after.")
        put("write: a modified app wrote nothing", modified, "What it writes.")
        SIGNED.forEach { put("sign $it: a modified app's, only judged when offered", modified, "What it signs.") }
        // Offers and bundles.
        put("offer e by index: not judged, a modified app's device takes from anyone", modified, "It takes anyway.")
        put("offer e by index: not judged, a device not enrolled", notInModel, "In no history.")
        for (size in listOf("of one entry", "of several entries")) {
            put(
                "bundle $size: not judged, a modified app's device, or one not enrolled, or offers to two devices",
                modified,
                "A modified app's device takes anyway; the other two are in no history.",
            )
            put("bundle $size: not judged, the holders the model looks through", harness, "In no history (place 3).")
            put("bundle $size: not judged, more than one giver", harness, "In no history: not one hand-over.")
        }
        // The mailbox.
        put("leave: a modified app's item", modified, "What it leaves, and for whom.")
        put("leave: a receiver not enrolled", notInModel, "In no history.")
        put("leave, ends alone: no ends toward the receiver", notInModel, "In no history.")
        for (again in listOf("arrive", "arrive again")) {
            put("$again: not judged, a giver or a receiver not enrolled", notInModel, "In no history.")
            for (why in listOf("found void", "not held")) {
                for (held in listOf("a statement", "entries", "ends alone")) {
                    put(
                        "$again: giver's deviceAdd $why, an item the format does not read, the model takes: $held",
                        notInModel,
                        "The item is not read; the model has no such rule and takes it.",
                    )
                }
            }
        }
        put(
            "bundle in a mailbox item the format does not read: as the model's, by give.takeBundle",
            notInModel,
            "The model takes the unread item through takeBundle.",
        )
        put("ask: for a private part, which no rule asks for", notInModel, "In no history (PeerView.mayAskFor).")
        // The kept copies.
        put(
            "copy: fixed by the module, in a world the model runs without kept copies",
            notInModel,
            "No copy event to compare with; each copy is still read alone against the device's verdicts.",
        )
        put(
            "copy: a host's device's, which the model does not fix",
            notInModel,
            "In no history.",
        )
        put("copy: fixed on a statement a script took outside a delivery", harness, "In no history.")
        put(
            "copy: payloads of an item deleted for good, erased as it is fixed (Kotlin only)",
            notInModel,
            "The copy erases them, the model's keeps them; the rest of the copy is judged.",
        )
        put(
            "merge field: the person's own entries left out, also there",
            notInModel,
            "The model does not show them; judged against one device's verdicts.",
        )
        put(
            "merge field: entries it cannot tell, with the item",
            notInModel,
            "The model does not show them; judged against one device's verdicts.",
        )
    }

    /** The lines that differ between the replay's counts of [suite] and [computed], or null where none. */
    fun difference(
        suite: String,
        computed: String,
    ): String? = difference("suite $suite counts", REPLAY_COUNTS.getValue(suite), computed)

    /** The lines that differ between the pass's counts of [suite] and [computed], or null where none. */
    fun passDifference(
        suite: String,
        computed: String,
    ): String? = difference("suite $suite, the pass's counts", PASS_COUNTS.getValue(suite), computed)

    private fun difference(
        what: String,
        expected: String,
        computed: String,
    ): String? {
        val lines = expected.trimIndent().lines().toSet()
        val now = computed.trim().lines().toSet()
        if (lines == now) return null
        return "$what differ: only expected ${(lines - now).sorted()}, only computed ${(now - lines).sorted()}"
    }
}
