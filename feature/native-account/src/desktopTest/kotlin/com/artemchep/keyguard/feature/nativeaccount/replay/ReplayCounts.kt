package com.artemchep.keyguard.feature.nativeaccount.replay

// The counts each suite of the replay gives (ReplayFence): the traces are fixed, so these are. A change
// to a judge, or to what it judges, changes them on purpose: each line that changes is accounted for.

/** By suite, the counts of [Tally.counts]. */
val REPLAY_COUNTS: Map<String, String> = mapOf(
    "cex" to """
        suite cex: 137 files, 17037 events, 12736 device snapshots compared
        judged 9 arrive again: whether the format reads the item, by give.mailboxGiver before its statements
        judged 112 arrive: whether the format reads the item, by give.mailboxGiver before its statements
        judged 19 ask: cols, the collections of the items that lack one header, by DeviceAnswers and mayRead
        judged 19 ask: whom, by PeerView.askWhom and the deviceAdd held
        judged 23 bundle of one entry in a mailbox item: give.takeItem, with the removals it named
        judged 250 bundle of one entry: give.takeBundle answers as the offers one after the other
        judged 3 bundle of several entries in a mailbox item: give.takeItem, with the removals it named
        judged 25 bundle of several entries: give.takeBundle answers as the offers one after the other
        judged 10 copy: fixCopy, as copies.Copy holds it
        judged 50 copy: read alone, its verdicts on its collection's entries are the device's when it fixed it
        judged 10 copy: readCopy, as Copy.read
        judged 3450 erase
        judged 26 leave es: an item by give.leaveItems, made as bytes and opened to the same bundle
        judged 26 leave es: hs, kv, names, pl by give (namedClosure, removalsOf)
        judged 108 leave s: PeerView.mayHand
        judged 108 leave s: an item by give.leaveItems, made as bytes and opened to the same bundle
        judged 4 leave, ends alone: an item by give.leaveItems, made as bytes and opened to the same bundle
        judged 19 mailbox state, items: an arrived item that names a removal the device lacks waits
        judged 214 mailbox state, items: what an item waits for, by give.missingRemovals
        judged 109 mailbox state, waits: after an item arrived, give.takeStatements leaves them waiting
        judged 12 mailbox state, waits: after an item arrived, give.takeStatements leaves them waiting, of an item the format does not read
        judged 2 merge field the model does not show: own entries left out, entries it cannot tell
        judged 2 merge field: now, also, with, seen; not received where the copies of the merge erased it at fix
        judged 10 merge field: now, also, with, what, seen
        judged 10 merge: mergedCopy, one device's copies
        judged 58 offer e by give (by id): PeerView, takeObjects
        judged 26 offer e by give (in a mailbox item): PeerView, takeObjects
        judged 483 offer e by give (of a chain): PeerView, takeObjects
        judged 12 offer e by give (routed): PeerView, takeObjects
        judged 57 offer e by id: takeEntry
        judged 474 offer e comes: give.namedClosure, as Run.comes
        judged 28 offer e comes: headers the model hands and who gets what does not
        judged 25 offer e in a mailbox item: takeEntry
        judged 7 offer e notown: by takeObjects
        judged 474 offer e of a chain: takeEntry
        judged 12 offer e routed: may_give by PeerView.mayHand
        judged 16 offer e wait for the giver's removals: by PeerView.removalsOf and takeObjects
        judged 7 offer e: notown, by AccountState.isActiveDeviceOf
        judged 16 offer e: wait for the giver's removals (harness)
        judged 5974 offer s by index: give.takeStatements, as takeStatement
        judged 5974 offer s: takeStatement
        judged 3 sign collectionDelete: by, sig, n, prev
        judged 156 sign create: by, sig, n, prev
        judged 156 sign create: keys
        judged 584 sign deviceAdd: by, sig, n, prev, cosig
        judged 26 sign deviceCut: by, sig, n, prev
        judged 15 sign deviceCut: cuts, by the writer's plan
        judged 26 sign deviceCut: signed through HostStatementWriter.remove, read back
        judged 29 sign deviceRemove: by, sig, n, prev
        judged 1 sign futureKind: by, sig, n, prev
        judged 241 sign grant: by, sig, n, prev
        judged 240 sign grant: keys, by sealableKeys (the sealing rule)
        judged 1 sign grant: the writer refuses (NoSuchCollection) where the model signs
        judged 225 sign personAdd: by, sig, n, prev
        judged 225 sign personAdd: the writer signs it too (hostKindRefusal)
        judged 31 sign personRemove: by, sig, n, prev
        judged 27 sign personRemove: cuts, by the writer's plan
        judged 30 sign personRemove: keys, by the writer's plan
        judged 1 sign personRemove: keys, by the writer's plan (intent overflow as given)
        judged 27 sign personRemove: last, by the writer's plan
        judged 30 sign personRemove: signed through HostStatementWriter.remove, read back
        judged 1 sign personRemove: signed through HostStatementWriter.remove, read back (intent overflow as given)
        judged 7 sign purge: by, sig, n, prev
        judged 26 sign rekey: by, sig, n, prev
        judged 26 sign rekey: keycare, by planRekey
        judged 76 sign revoke: by, sig, n, prev
        judged 25 sign revoke: cuts, by the writer's plan
        judged 75 sign revoke: keys, by the writer's plan
        judged 1 sign revoke: keys, by the writer's plan (intent defer as given)
        judged 1 sign revoke: of a grant the signer does not hold, read off the world (place 7)
        judged 74 sign revoke: signed through HostStatementWriter.remove, read back
        judged 1 sign revoke: signed through HostStatementWriter.remove, read back (intent defer as given)
        judged 1 sign revoke: the writer refuses (NoSuchGrant) where the model signs
        judged 1 sign settings: by, sig, n, prev
        judged 33 state: the mailbox's parts alone, judged by MailboxStateJudge
        judged 2 take e of a chain: takeEntry
        judged 8 write, none made, its place named: refused (NoKey)
        judged 1 write, none made, its place named: refused (Stopped)
        judged 226 write: the plan (dev, key, prev, replaces)
        judged 226 write: what the device holds after, the entry, its payload and tip (the plan's chain)
        applied 4 amend: an object changed by a script
        applied 12 arrive: giver's deviceAdd not held, an item the format does not read, the model takes: a statement
        applied 11 backup: the harness's own
        applied 2 clone: the harness's own
        applied 40 copy: fixed by the module, in a world the model runs without kept copies
        applied 2 copy: payloads of an item deleted for good, erased as it is fixed (Kotlin only)
        applied 584 device: the harness's own
        applied 608 devs: the harness's own
        applied 135 end
        applied 62 hold: a modified app keeps what it likes
        applied 447 hold: a new device starts with another device's store
        applied 722 hold: a script sets what the device holds
        applied 15 hold: a store restored from a backup, or cloned
        applied 570 hold: enrolment, the device's own deviceAdd and id
        applied 1828 obj: the typed values built
        applied 2 offer s: unknown kind refused before judgement
        applied 13 restore: the harness's own
        applied 3 sign create: a modified app's, only judged when offered
        applied 1 sign deviceCut: a modified app's, only judged when offered
        applied 1 sign grant: a modified app's, only judged when offered
        applied 1 sign personAdd: a modified app's, only judged when offered
        applied 1 sign personRemove: a modified app's, only judged when offered
        applied 4 sign rekey: a modified app's, only judged when offered
        applied 46 write: a modified app's entry
    """,
    "run" to """
        suite run: 3 files, 33127 events, 32089 device snapshots compared
        judged 130 bundle of one entry: give.takeBundle answers as the offers one after the other
        judged 20 bundle of several entries: give.takeBundle answers as the offers one after the other
        judged 11 copy: read alone, its verdicts on its collection's entries are the device's when it fixed it
        judged 1652 erase
        judged 105 offer e by give (by id): PeerView, takeObjects
        judged 3016 offer e by give (of a chain): PeerView, takeObjects
        judged 16760 offer e by give (routed): PeerView, takeObjects
        judged 105 offer e by id: takeEntry
        judged 18129 offer e comes: give.namedClosure, as Run.comes
        judged 180 offer e comes: headers the model hands and who gets what does not
        judged 586 offer e notown: by takeObjects
        judged 18129 offer e of a chain: takeEntry
        judged 264 offer e routed: a holder without the header's auth, as the model reads it (place 7)
        judged 16801 offer e routed: may_give by PeerView.mayHand
        judged 228 offer e routed: place 7, which the module does not give
        judged 1061 offer e wait for the giver's removals: by PeerView.removalsOf and takeObjects
        judged 586 offer e: notown, by AccountState.isActiveDeviceOf
        judged 1061 offer e: wait for the giver's removals (harness)
        judged 9635 offer s by index: give.takeStatements, as takeStatement
        judged 9635 offer s: takeStatement
        judged 2 sign collectionDelete: by, sig, n, prev
        judged 10 sign create: by, sig, n, prev
        judged 10 sign create: keys
        judged 40 sign deviceAdd: by, sig, n, prev, cosig
        judged 15 sign deviceCut: by, sig, n, prev
        judged 8 sign deviceCut: cuts, by the writer's plan
        judged 8 sign deviceCut: signed through HostStatementWriter.remove, read back
        judged 7 sign deviceCut: the writer refuses (NoSuchDevice) where the model signs
        judged 9 sign deviceRemove: by, sig, n, prev
        judged 33 sign grant: by, sig, n, prev
        judged 33 sign grant: keys, by sealableKeys (the sealing rule)
        judged 3 sign grant: the writer refuses (GivesNothing) where the model signs
        judged 5 sign grant: the writer refuses (NoSuchCollection) where the model signs
        judged 1 sign grant: the writer refuses (NoSuchPerson) where the model signs
        judged 11 sign personAdd: by, sig, n, prev
        judged 11 sign personAdd: the writer signs it too (hostKindRefusal)
        judged 5 sign personRemove: by, sig, n, prev
        judged 4 sign personRemove: cuts, by the writer's plan
        judged 5 sign personRemove: keys, by the writer's plan
        judged 4 sign personRemove: last, by the writer's plan
        judged 5 sign personRemove: signed through HostStatementWriter.remove, read back
        judged 3 sign purge: by, sig, n, prev
        judged 8 sign rekey: by, sig, n, prev
        judged 8 sign rekey: keycare, by planRekey
        judged 8 sign revoke: by, sig, n, prev
        judged 6 sign revoke: cuts, by the writer's plan
        judged 8 sign revoke: keys, by the writer's plan
        judged 8 sign revoke: signed through HostStatementWriter.remove, read back
        judged 5 write, none made, its place named: refused (NoKey)
        judged 20 write, none made, no place named: every place refused
        judged 105 write, none made, no place named: none to draw
        judged 25 write, none made, no place named: one of several places refused
        judged 442 write: the plan (dev, key, prev, replaces)
        judged 442 write: what the device holds after, the entry, its payload and tip (the plan's chain)
        applied 6 amend: an object changed by a script
        applied 11 copy: fixed by the module, in a world the model runs without kept copies
        applied 43 device: the harness's own
        applied 44 devs: the harness's own
        applied 3 end
        applied 134 hold: a modified app keeps what it likes
        applied 37 hold: a new device starts with another device's store
        applied 46 hold: a script sets what the device holds
        applied 5 hold: a store restored from a backup, or cloned
        applied 33 hold: enrolment, the device's own deviceAdd and id
        applied 728 obj: the typed values built
        applied 2 sign collectionDelete: a modified app's, only judged when offered
        applied 3 sign deviceAdd: a modified app's, only judged when offered
        applied 3 sign deviceRemove: a modified app's, only judged when offered
        applied 6 sign grant: a modified app's, only judged when offered
        applied 3 sign personRemove: a modified app's, only judged when offered
        applied 5 sign purge: a modified app's, only judged when offered
        applied 2 sign rekey: a modified app's, only judged when offered
        applied 115 write: a modified app's entry
    """,
    "private" to """
        suite private: 2 files, 10193 events, 9757 device snapshots compared
        judged 4 ask: cols, the collections of the items that lack one header, by DeviceAnswers and mayRead
        judged 4 ask: whom, by PeerView.askWhom and the deviceAdd held
        judged 9 bundle of one entry: give.takeBundle answers as the offers one after the other
        judged 6 bundle of several entries: give.takeBundle answers as the offers one after the other
        judged 9 copy: read alone, its verdicts on its collection's entries are the device's when it fixed it
        judged 470 erase
        judged 21 offer e by give (by id): PeerView, takeObjects
        judged 7701 offer e by give (of a chain): PeerView, takeObjects
        judged 21 offer e by id: takeEntry
        judged 7255 offer e comes: give.namedClosure, as Run.comes
        judged 948 offer e comes: headers the model hands and who gets what does not
        judged 256 offer e notown: by takeObjects
        judged 7255 offer e of a chain: takeEntry
        judged 190 offer e wait for the giver's removals: by PeerView.removalsOf and takeObjects
        judged 256 offer e: notown, by AccountState.isActiveDeviceOf
        judged 190 offer e: wait for the giver's removals (harness)
        judged 1185 offer s by index: give.takeStatements, as takeStatement
        judged 1185 offer s: takeStatement
        judged 6 sign create: by, sig, n, prev
        judged 6 sign create: keys
        judged 11 sign deviceAdd: by, sig, n, prev, cosig
        judged 3 sign deviceCut: by, sig, n, prev
        judged 3 sign deviceCut: cuts, by the writer's plan
        judged 3 sign deviceCut: signed through HostStatementWriter.remove, read back
        judged 4 sign deviceRemove: by, sig, n, prev
        judged 1 sign purge: by, sig, n, prev
        judged 63 write, none made, no place named: none to draw
        judged 262 write: the plan (dev, key, prev, replaces)
        judged 262 write: what the device holds after, the entry, its payload and tip (the plan's chain)
        applied 2 amend: an object changed by a script
        applied 9 copy: fixed by the module, in a world the model runs without kept copies
        applied 11 device: the harness's own
        applied 11 devs: the harness's own
        applied 2 end
        applied 34 hold: a modified app keeps what it likes
        applied 9 hold: a new device starts with another device's store
        applied 13 hold: a script sets what the device holds
        applied 9 hold: enrolment, the device's own deviceAdd and id
        applied 330 obj: the typed values built
        applied 2 sign grant: a modified app's, only judged when offered
        applied 2 sign personAdd: a modified app's, only judged when offered
        applied 1 sign purge: a modified app's, only judged when offered
        applied 2 sign rekey: a modified app's, only judged when offered
        applied 2 sign settings: a modified app's, only judged when offered
        applied 32 write: a modified app's entry
    """,
    "mail" to """
        suite mail: 4 files, 16513 events, 15193 device snapshots compared
        judged 141 arrive again: whether the format reads the item, by give.mailboxGiver before its statements
        judged 280 arrive: whether the format reads the item, by give.mailboxGiver before its statements
        judged 24 bundle of one entry in a mailbox item: give.takeItem, with the removals it named
        judged 25 bundle of one entry: give.takeBundle answers as the offers one after the other
        judged 58 bundle of several entries in a mailbox item: give.takeItem, with the removals it named
        judged 73 bundle of several entries: give.takeBundle answers as the offers one after the other
        judged 5 copy: read alone, its verdicts on its collection's entries are the device's when it fixed it
        judged 1224 erase
        judged 8 leave es: an item by give.leaveItems, made as bytes and opened to the same bundle
        judged 8 leave es: hs, kv, names, pl by give (namedClosure, removalsOf)
        judged 243 leave s: PeerView.mayHand
        judged 243 leave s: an item by give.leaveItems, made as bytes and opened to the same bundle
        judged 2 leave, ends alone: an item by give.leaveItems, made as bytes and opened to the same bundle
        judged 12 mailbox state, items: an arrived item that names a removal the device lacks waits
        judged 5946 mailbox state, items: what an item waits for, by give.missingRemovals
        judged 345 mailbox state, waits: after an item arrived, give.takeStatements leaves them waiting
        judged 76 mailbox state, waits: after an item arrived, give.takeStatements leaves them waiting, of an item the format does not read
        judged 1 offer e by give (by id): PeerView, takeObjects
        judged 254 offer e by give (in a mailbox item): PeerView, takeObjects
        judged 2945 offer e by give (of a chain): PeerView, takeObjects
        judged 1 offer e by id: takeEntry
        judged 2294 offer e comes: give.namedClosure, as Run.comes
        judged 388 offer e comes: headers the model hands and who gets what does not
        judged 171 offer e in a mailbox item: takeEntry
        judged 602 offer e notown: by takeObjects
        judged 2294 offer e of a chain: takeEntry
        judged 132 offer e wait for the giver's removals: by PeerView.removalsOf and takeObjects
        judged 602 offer e: notown, by AccountState.isActiveDeviceOf
        judged 132 offer e: wait for the giver's removals (harness)
        judged 10528 offer s by index: give.takeStatements, as takeStatement
        judged 10528 offer s: takeStatement
        judged 2 sign collectionDelete: by, sig, n, prev
        judged 20 sign create: by, sig, n, prev
        judged 20 sign create: keys
        judged 92 sign deviceAdd: by, sig, n, prev, cosig
        judged 4 sign deviceCut: by, sig, n, prev
        judged 4 sign deviceCut: cuts, by the writer's plan
        judged 4 sign deviceCut: the writer refuses (NoSuchDevice) where the model signs
        judged 7 sign deviceRemove: by, sig, n, prev
        judged 28 sign grant: by, sig, n, prev
        judged 28 sign grant: keys, by sealableKeys (the sealing rule)
        judged 5 sign grant: the writer refuses (NoSuchCollection) where the model signs
        judged 18 sign grant: the writer refuses (NoSuchPerson) where the model signs
        judged 12 sign personAdd: by, sig, n, prev
        judged 12 sign personAdd: the writer signs it too (hostKindRefusal)
        judged 2 sign personRemove: by, sig, n, prev
        judged 2 sign personRemove: cuts, by the writer's plan
        judged 2 sign personRemove: keys, by the writer's plan
        judged 2 sign personRemove: last, by the writer's plan
        judged 2 sign personRemove: signed through HostStatementWriter.remove, read back
        judged 1 sign purge: by, sig, n, prev
        judged 10 sign rekey: by, sig, n, prev
        judged 10 sign rekey: keycare, by planRekey
        judged 4 sign revoke: by, sig, n, prev
        judged 4 sign revoke: cuts, by the writer's plan
        judged 2 sign revoke: keys, by the writer's plan
        judged 2 sign revoke: keys, by the writer's plan (intent defer as given)
        judged 2 sign revoke: of a grant the signer does not hold, read off the world (place 7)
        judged 1 sign revoke: signed through HostStatementWriter.remove, read back
        judged 1 sign revoke: signed through HostStatementWriter.remove, read back (intent defer as given)
        judged 2 sign revoke: the writer refuses (NoSuchGrant) where the model signs
        judged 19 state: the mailbox's parts alone, judged by MailboxStateJudge
        judged 3 write, none made, no place named: every place refused
        judged 105 write, none made, no place named: none to draw
        judged 94 write: the plan (dev, key, prev, replaces)
        judged 94 write: what the device holds after, the entry, its payload and tip (the plan's chain)
        applied 4 arrive again: giver's deviceAdd found void, an item the format does not read, the model takes: a statement
        applied 15 arrive again: giver's deviceAdd not held, an item the format does not read, the model takes: a statement
        applied 12 arrive: giver's deviceAdd found void, an item the format does not read, the model takes: a statement
        applied 1 arrive: giver's deviceAdd found void, an item the format does not read, the model takes: entries
        applied 44 arrive: giver's deviceAdd not held, an item the format does not read, the model takes: a statement
        applied 12 backup: the harness's own
        applied 14 bundle in a mailbox item the format does not read: as the model's, by give.takeBundle
        applied 5 copy: fixed by the module, in a world the model runs without kept copies
        applied 28 device: the harness's own
        applied 32 devs: the harness's own
        applied 4 end
        applied 4 hold: a modified app keeps what it likes
        applied 24 hold: a new device starts with another device's store
        applied 32 hold: a script sets what the device holds
        applied 4 hold: a store restored from a backup, or cloned
        applied 28 hold: enrolment, the device's own deviceAdd and id
        applied 24 leave: a modified app's item
        applied 284 obj: the typed values built
        applied 4 restore: the harness's own
        applied 4 write: a modified app's entry
    """,
    "copies" to """
        suite copies: 6 files, 2652 events, 2164 device snapshots compared
        judged 4 bundle of one entry: give.takeBundle answers as the offers one after the other
        judged 1 bundle of several entries: give.takeBundle answers as the offers one after the other
        judged 13 copy: fixCopy, as copies.Copy holds it
        judged 13 copy: read alone, its verdicts on its collection's entries are the device's when it fixed it
        judged 13 copy: readCopy, as Copy.read
        judged 419 erase
        judged 17 merge field the model does not show: own entries left out, entries it cannot tell
        judged 2 merge field: now, also, with, seen; not received where the copies of the merge erased it at fix
        judged 50 merge field: now, also, with, what, seen
        judged 13 merge: mergedCopy, one device's copies
        judged 6 offer e by give (by id): PeerView, takeObjects
        judged 459 offer e by give (of a chain): PeerView, takeObjects
        judged 6 offer e by id: takeEntry
        judged 337 offer e comes: give.namedClosure, as Run.comes
        judged 4 offer e comes: headers the model hands and who gets what does not
        judged 337 offer e of a chain: takeEntry
        judged 122 offer e wait for the giver's removals: by PeerView.removalsOf and takeObjects
        judged 122 offer e: wait for the giver's removals (harness)
        judged 1011 offer s by index: give.takeStatements, as takeStatement
        judged 1011 offer s: takeStatement
        judged 3 sign collectionDelete: by, sig, n, prev
        judged 6 sign create: by, sig, n, prev
        judged 6 sign create: keys
        judged 30 sign deviceAdd: by, sig, n, prev, cosig
        judged 8 sign deviceCut: by, sig, n, prev
        judged 8 sign deviceCut: cuts, by the writer's plan
        judged 8 sign deviceCut: signed through HostStatementWriter.remove, read back
        judged 18 sign grant: by, sig, n, prev
        judged 18 sign grant: keys, by sealableKeys (the sealing rule)
        judged 4 sign grant: the writer refuses (NoSuchCollection) where the model signs
        judged 2 sign grant: the writer refuses (NoSuchPerson) where the model signs
        judged 12 sign personAdd: by, sig, n, prev
        judged 12 sign personAdd: the writer signs it too (hostKindRefusal)
        judged 2 sign personRemove: by, sig, n, prev
        judged 2 sign personRemove: cuts, by the writer's plan
        judged 2 sign personRemove: keys, by the writer's plan
        judged 2 sign personRemove: last, by the writer's plan
        judged 2 sign personRemove: signed through HostStatementWriter.remove, read back
        judged 6 sign purge: by, sig, n, prev
        judged 7 sign rekey: by, sig, n, prev
        judged 7 sign rekey: keycare, by planRekey
        judged 7 sign revoke: by, sig, n, prev
        judged 7 sign revoke: cuts, by the writer's plan
        judged 7 sign revoke: keys, by the writer's plan
        judged 7 sign revoke: signed through HostStatementWriter.remove, read back
        judged 63 write, none made, no place named: every place refused
        judged 10 write, none made, no place named: none to draw
        judged 149 write: the plan (dev, key, prev, replaces)
        judged 149 write: what the device holds after, the entry, its payload and tip (the plan's chain)
        applied 4 copy: payloads of an item deleted for good, erased as it is fixed (Kotlin only)
        applied 30 device: the harness's own
        applied 30 devs: the harness's own
        applied 6 end
        applied 24 hold: a new device starts with another device's store
        applied 36 hold: a script sets what the device holds
        applied 30 hold: enrolment, the device's own deviceAdd and id
        applied 32 merge field: the person's own entries left out, also there
        applied 254 obj: the typed values built
    """,
)

/** By suite, the counts of [PassCount.counts]. */
val PASS_COUNTS: Map<String, String> = mapOf(
    "cex" to """
        suite cex: 4713 device events by a pass, 4902 by a rebuild, 19221 facts compared
        598 pass: headers arrived
        4046 pass: nothing a pass reads changed
        16 pass: payloads arrived
        53 pass: payloads erased
        2 rebuild: a header went or changed
        599 rebuild: a new device
        1 rebuild: a payload went, not erased
        3 rebuild: statements kept beside a header
        3698 rebuild: statements taken or dropped
        599 rebuild: the device itself changed
        123 payloads found due by row Replaced
        67 payloads found due by row Purged
        106 payloads found due by row VoidOfAnotherPerson
        5 payloads found due by row CollectionDeleted
    """,
    "run" to """
        suite run: 3546 device events by a pass, 939 by a rebuild, 304885 facts compared
        1349 pass: headers arrived
        1933 pass: nothing a pass reads changed
        62 pass: payloads arrived
        202 pass: payloads erased
        6 rebuild: a header went or changed
        43 rebuild: a new device
        4 rebuild: statements kept beside a header
        843 rebuild: statements taken or dropped
        43 rebuild: the device itself changed
        1609 payloads found due by row Replaced
        10915 payloads found due by row Purged
        3920 payloads found due by row VoidOfAnotherPerson
        18 payloads found due by row CollectionDeleted
    """,
    "private" to """
        suite private: 1210 device events by a pass, 110 by a rebuild, 129126 facts compared
        656 pass: headers arrived
        406 pass: nothing a pass reads changed
        33 pass: payloads arrived
        115 pass: payloads erased
        2 rebuild: a header went or changed
        11 rebuild: a new device
        86 rebuild: statements taken or dropped
        11 rebuild: the device itself changed
        1151 payloads found due by row Replaced
        1476 payloads found due by row Purged
    """,
    "mail" to """
        suite mail: 1665 device events by a pass, 1191 by a rebuild, 34870 facts compared
        221 pass: headers arrived
        1422 pass: nothing a pass reads changed
        2 pass: payloads arrived
        20 pass: payloads erased
        32 rebuild: a new device
        1127 rebuild: statements taken or dropped
        32 rebuild: the device itself changed
        87 payloads found due by row Replaced
        201 payloads found due by row Purged
        3 payloads found due by row CollectionDeleted
    """,
    "copies" to """
        suite copies: 683 device events by a pass, 424 by a rebuild, 8898 facts compared
        230 pass: headers arrived
        414 pass: nothing a pass reads changed
        4 pass: payloads arrived
        35 pass: payloads erased
        30 rebuild: a new device
        364 rebuild: statements taken or dropped
        30 rebuild: the device itself changed
        222 payloads found due by row Replaced
        524 payloads found due by row Purged
        10 payloads found due by row VoidOfAnotherPerson
        18 payloads found due by row CollectionDeleted
    """,
)
