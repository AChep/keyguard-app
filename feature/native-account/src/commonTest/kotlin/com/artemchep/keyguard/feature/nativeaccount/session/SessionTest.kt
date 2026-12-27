package com.artemchep.keyguard.feature.nativeaccount.session

import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.BundleEntry
import com.artemchep.keyguard.feature.nativeaccount.codec.BundleNaming
import com.artemchep.keyguard.feature.nativeaccount.codec.CborBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.CborList
import com.artemchep.keyguard.feature.nativeaccount.codec.CborUInt
import com.artemchep.keyguard.feature.nativeaccount.codec.CodecFixture
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.FakeCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.FrameWriter
import com.artemchep.keyguard.feature.nativeaccount.codec.MessageBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.NamedHeader
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.OBJECT_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.Parts
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessages
import com.artemchep.keyguard.feature.nativeaccount.codec.TableNaming
import com.artemchep.keyguard.feature.nativeaccount.codec.bytes
import com.artemchep.keyguard.feature.nativeaccount.codec.cborMap
import com.artemchep.keyguard.feature.nativeaccount.codec.encodeCbor
import com.artemchep.keyguard.feature.nativeaccount.codec.endsOf
import com.artemchep.keyguard.feature.nativeaccount.codec.id
import com.artemchep.keyguard.feature.nativeaccount.codec.rowOf
import com.artemchep.keyguard.feature.nativeaccount.give.BUNDLE_PARTS_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A session's machine: its messages, its limits, and a removal acting at once. */
class SessionTest {
    private val primitives = CodecFixture().primitives
    private val naming = BundleNaming.of(primitives)
    private val ends = endsOf(mapOf(id(1) to listOf(id(2))))
    private val view = SessionView(peerActive = true, ends = ends, digest = ends.digest(primitives))

    /** Two sessions with their Hellos exchanged, in sync. */
    private fun opened(
        primitives: Primitives = this.primitives,
        naming: BundleNaming = BundleNaming.of(primitives),
    ): Pair<Session, Session> {
        val a = Session(primitives = primitives, naming = naming)
        val b = Session(primitives = primitives, naming = naming)
        val helloA = a.open(view, now = 0).frames()
        val helloB = b.open(view, now = 0).frames()
        // Equal digests: no Ends, and a hand-over of the asks alone.
        val handOvers = helloA.flatMap { b.receiveFrame(it, now = 1) } + helloB.flatMap { a.receiveFrame(it, now = 1) }
        assertEquals(listOf(SessionOut.HandOver(view.ends, emptyList())), handOvers.distinct())
        return a to b
    }

    private fun List<SessionOut>.frames(): List<ByteArray> = filterIsInstance<SessionOut.Send>().flatMap { it.frames }

    private fun Session.feed(frames: List<ByteArray>): List<SessionOut> = frames.flatMap { receiveFrame(it, now = 2) }

    @Test
    fun `a bundle that needs several parts is judged once whole`() {
        val (a, b) = opened()
        val big = (0 until 6).map { PublicBytes(bytes(it, OBJECT_LIMIT)) }
        val bundle = Bundle(statements = big)
        val sent = a.send(listOf(bundle), emptyList())
        assertTrue(sent.size > 1, "it went in ${sent.size} parts")
        val out = b.feed(sent.frames())
        val judged = out.filterIsInstance<SessionOut.Judge>().single()
        assertEquals(bundle, judged.bundle)
        judged.bundle.statements.zip(big).forEach { (got, was) ->
            assertContentEquals(was.toByteArray(), got.toByteArray())
        }
    }

    @Test
    fun `a bundle whose last part finishes first is judged once its first part is whole with its removals`() {
        val (_, b) = opened()
        val writer = FrameWriter()
        // The peer's writer numbered its Hello 1; these go on from 2.
        writer.frames(SessionMessages.write(SessionMessage.Hello(listOf(1uL), listOf(1uL), view.digest), naming))
        val removals = mapOf(id(1) to listOf(id(5)))
        val first = Bundle(removals = removals, statements = listOf(PublicBytes(bytes(1, 70_000))))
        val last = Bundle(payloads = listOf(PublicBytes(bytes(2, 32))))
        val one = writer.frames(SessionMessages.write(SessionMessage.BundlePart(first, more = true), naming))
        val two = writer.frames(SessionMessages.write(SessionMessage.BundlePart(last, more = false), naming))
        assertTrue(one.size > 1)
        // The last part is whole while the first is still under way: nothing is judged.
        assertEquals(emptyList(), b.feed(one.take(1) + two))
        val judged = b.feed(one.drop(1)).filterIsInstance<SessionOut.Judge>().single()
        assertEquals(first + last, judged.bundle)
        assertEquals(removals, judged.bundle.removals)
    }

    @Test
    fun `with equal ends a device asks for what it lacks and on each change of the state`() {
        val a = Session(primitives = primitives)
        a.open(view, now = 0)
        val hello = Session(primitives = primitives).open(view, now = 0).frames()
        assertEquals(listOf<SessionOut>(SessionOut.HandOver(view.ends, emptyList())), a.feed(hello))
        val changed = a.stateChanged(view)
        assertEquals(listOf<SessionOut>(SessionOut.HandOver(view.ends, emptyList())), changed)
    }

    @Test
    fun `a row whose headers do not fit a part goes as several rows of its entry`() {
        val named = (0 until 6).map {
            NamedHeader(PublicBytes(bytes(20 + it, OBJECT_LIMIT)), PublicBytes(bytes(40, 64)))
        }
        // The headers here are not the format's bytes: each names the one deviceAdd, which each part carries.
        val names = named.associate { it.header to checkNotNull(it.deviceAdd) }
        val (a, b) = opened(naming = TableNaming(primitives, names))
        val row = BundleEntry(PublicBytes(bytes(1, 300)), payload = PublicBytes(bytes(2, 300)), named = named)
        val judged = b.feed(a.send(listOf(Bundle(entries = listOf(row))), emptyList()).frames())
            .filterIsInstance<SessionOut.Judge>().single().bundle
        assertTrue(judged.entries.size > 1)
        assertTrue(judged.entries.all { it.header == row.header })
        assertEquals(listOf(row.payload) + List(judged.entries.size - 1) { null }, judged.entries.map { it.payload })
        assertEquals(named, judged.entries.flatMap { it.named })
    }

    @Test
    fun `an object of 256 KiB goes whole`() {
        val (a, b) = opened()
        val one = PublicBytes(bytes(9, OBJECT_LIMIT))
        val out = b.feed(a.send(listOf(Bundle(payloads = listOf(one))), emptyList()).frames())
        assertEquals(listOf(one), out.filterIsInstance<SessionOut.Judge>().single().bundle.payloads)
    }

    @Test
    fun `more parts than a bundle may have end the session`() {
        val (_, b) = opened()
        val writer = FrameWriter()
        // The peer's writer numbered its Hello 1; these go on from 2.
        writer.frames(SessionMessages.write(SessionMessage.Hello(listOf(1uL), listOf(1uL), view.digest), naming))
        val part = SessionMessage.BundlePart(Bundle(statements = listOf(PublicBytes(bytes(1, 32)))), more = true)
        val frames = (0..BUNDLE_PARTS_LIMIT).flatMap { writer.frames(SessionMessages.write(part, naming)) }
        assertEquals(SessionOut.Close(CloseWhy.Limit), b.feed(frames).last())
    }

    @Test
    fun `parts of ends or of a bundle whose row of a person differs in its count or digest end the session`() {
        val row = rowOf(tips = listOf(id(2), id(3)), held = listOf(id(2), id(3), id(4)))
        val first = Ends.of(mapOf(id(1) to row.copy(tips = listOf(id(2)))), emptyMap())
        val agrees = Ends.of(mapOf(id(1) to row.copy(tips = listOf(id(3)))), emptyMap())
        val differs = Ends.of(mapOf(id(1) to row.copy(tips = listOf(id(3)), count = 4uL)), emptyMap())
        fun session(vararg parts: SessionMessage): List<SessionOut> {
            val (_, b) = opened()
            val writer = FrameWriter()
            // The peer's writer numbered its Hello 1; these go on from 2.
            writer.frames(SessionMessages.write(SessionMessage.Hello(listOf(1uL), listOf(1uL), view.digest), naming))
            return b.feed(parts.flatMap { writer.frames(SessionMessages.write(it, naming)) })
        }

        val joined = session(SessionMessage.EndsPart(first, more = true), SessionMessage.EndsPart(agrees, more = false))
        assertEquals(first + agrees, (joined.single() as SessionOut.HandOver).peerEnds)
        val ends = session(SessionMessage.EndsPart(first, more = true), SessionMessage.EndsPart(differs, more = false))
        assertEquals(SessionOut.Close(CloseWhy.Malformed), ends.last())
        val bundles = session(
            SessionMessage.BundlePart(Bundle(ends = first), more = true),
            SessionMessage.BundlePart(Bundle(ends = differs), more = false),
        )
        assertEquals(SessionOut.Close(CloseWhy.Malformed), bundles.last())
        assertTrue(bundles.none { it is SessionOut.Judge })
    }

    @Test
    fun `a fifth message under way ends the session`() {
        val (_, b) = opened()
        // Frames of five messages, each cut before its last frame.
        val writer = FrameWriter()
        writer.frames(SessionMessages.write(SessionMessage.Hello(listOf(1uL), listOf(1uL), view.digest), naming))
        val bundle = Bundle(payloads = listOf(PublicBytes(bytes(2, 70_000))))
        val large = SessionMessages.write(SessionMessage.BundlePart(bundle, more = false), naming)
        val firsts = (0 until 5).map { writer.frames(large).first() }
        val out = b.feed(firsts)
        assertEquals(SessionOut.Close(CloseWhy.Framing), out.last())
        assertEquals(CloseWhy.Framing, b.closedWhy)
    }

    @Test
    fun `a frame of another stream ends the session`() {
        val (_, b) = opened()
        val other = FrameWriter().frames(SessionMessages.write(SessionMessage.Bye(0uL), naming))
        assertEquals(SessionOut.Close(CloseWhy.Framing), b.feed(other).last())
    }

    @Test
    fun `blob data nobody asked for ends the session and asked data is let through in order`() {
        val (a, b) = opened()
        val transfer = PublicBytes(bytes(3, 16))
        val ask = b.askBlob(id(9), transfer, from = 0uL, length = 10uL)
        val asked = a.feed(ask.frames()).filterIsInstance<SessionOut.BlobAsked>().single()
        assertEquals(transfer, asked.transfer)
        val piece = a.sendBlob(transfer, 0uL, PublicBytes(bytes(4, 6)))
        assertIs<SessionOut.BlobPiece>(b.feed(piece.frames()).single())
        val rest = a.sendBlob(transfer, 6uL, PublicBytes(bytes(5, 4)))
        assertIs<SessionOut.BlobPiece>(b.feed(rest.frames()).single())
        // The transfer is done: more data for it is data nobody asked for.
        val more = a.sendBlob(transfer, 10uL, PublicBytes(bytes(6, 1)))
        assertEquals(SessionOut.Close(CloseWhy.Unasked), b.feed(more.frames()).last())
    }

    @Test
    fun `a removal closes the session before anything more is sent`() {
        val (a, _) = opened()
        val out = a.stateChanged(view.copy(peerActive = false))
        assertEquals(listOf<SessionOut>(SessionOut.Close(CloseWhy.Removed)), out)
        assertEquals(emptyList(), a.send(listOf(Bundle(statements = listOf(PublicBytes(bytes(1, 32))))), emptyList()))
    }

    @Test
    fun `a bundle that removed the peer closes the session without a Bye whatever was refused`() {
        val (a, _) = opened()
        val out = a.judged(view.copy(peerActive = false), refused = REFUSED_LIMIT + 1)
        assertEquals(listOf<SessionOut>(SessionOut.Close(CloseWhy.Removed)), out)
        assertEquals(CloseWhy.Removed, a.closedWhy)
    }

    @Test
    fun `a peer that keeps sending what is refused ends the session with a Bye`() {
        val (a, _) = opened()
        assertEquals(listOf<SessionOut>(SessionOut.HandOver(view.ends, emptyList())), a.judged(view, 1))
        val out = a.judged(view, refused = REFUSED_LIMIT)
        assertIs<SessionMessage.Bye>((out.first() as SessionOut.Send).message)
        assertEquals(SessionOut.Close(CloseWhy.Refused), out.last())
    }

    @Test
    fun `a session keeps of its asks only what is still lacked and ends past the bound`() {
        val (a, _) = opened()
        val asks = (1..3).map { Ask(AskKind.Header, id(100 + it)) }
        a.send(listOf(Bundle(asks = asks.take(2))), lacking = emptyList())
        assertEquals(asks.take(2).toSet(), a.asksSent)
        // The first was answered: the next hand-over lacks the second and the third.
        a.send(listOf(Bundle(asks = asks.drop(2))), lacking = asks.drop(1))
        assertEquals(asks.drop(1).toSet(), a.asksSent)
        val many = (0..ASKS_LIMIT).map { n ->
            Ask(AskKind.Payload, Id.of(ByteArray(32) { (n shr (8 * (it % 4))).toByte() }))
        }
        assertEquals(SessionOut.Close(CloseWhy.Limit), a.send(listOf(Bundle(asks = many)), many).last())
    }

    /** The available request capacity must match what [Session.send] accepts. */
    @Test
    fun `the room for asks is the bound less those still open and a send within it goes`() {
        val (a, _) = opened()
        val many = (0..ASKS_LIMIT).map { n -> Ask(AskKind.Payload, distinctId(n)) }
        assertEquals(ASKS_LIMIT, a.askRoom(many))
        // A page of all but one, unanswered.
        val first = many.take(ASKS_LIMIT - 1)
        assertIs<SessionOut.Send>(a.send(listOf(Bundle(asks = first)), many).last())
        assertEquals(1, a.askRoom(many))
        // Ten answered, or lacked no more, leave room; those still lacked do not.
        assertEquals(1 + 10, a.askRoom(many.drop(10)))
        assertIs<SessionOut.Send>(a.send(listOf(Bundle(asks = many.drop(ASKS_LIMIT - 1).take(1))), many).last())
        assertEquals(0, a.askRoom(many))
        assertEquals(SessionOut.Close(CloseWhy.Limit), a.send(listOf(Bundle(asks = many.takeLast(1))), many).last())
    }

    @Test
    fun `only a transport version the build speaks is offered and the one agreed is kept`() {
        val a = Session(primitives = primitives, transports = listOf(1uL, 2uL, 3uL))
        val hello = a.open(view, now = 0).filterIsInstance<SessionOut.Send>().single().message
        assertEquals(listOf(1uL), assertIs<SessionMessage.Hello>(hello).transports)
        a.feed(Session(primitives = primitives).open(view, now = 0).frames())
        assertEquals(1uL, a.transport)
    }

    @Test
    fun `with no transport in common a device says Bye and closes`() {
        val a = Session(primitives = primitives, transports = listOf(2uL))
        val b = Session(primitives = primitives)
        a.open(view, now = 0)
        val hello = b.open(view, now = 0).frames()
        val out = a.feed(hello)
        assertIs<SessionMessage.Bye>((out.first() as SessionOut.Send).message)
        assertEquals(SessionOut.Close(CloseWhy.NoTransport), out.last())
    }

    @Test
    fun `the two use the highest transport version both list and none where there is none`() {
        val hello = SessionMessage.Hello(listOf(1uL, 2uL, 3uL), listOf(1uL), view.digest)
        assertEquals(2uL, hello.sharedTransport(listOf(1uL, 2uL)))
        assertEquals(1uL, hello.sharedTransport(listOf(1uL)))
        assertEquals(null, hello.sharedTransport(listOf(4uL)))
    }

    @Test
    fun `with no transport in common the session ends as no fault of the peer nothing refused`() {
        val a = Session(primitives = primitives, transports = listOf(2uL))
        a.open(view, now = 0)
        val out = a.feed(Session(primitives = primitives).open(view, now = 0).frames())
        assertEquals(SessionOut.Close(CloseWhy.NoTransport), out.last())
        assertEquals(CloseWhy.NoTransport, a.closedWhy)
        assertTrue(out.none { it is SessionOut.Judge || it is SessionOut.HandOver })
    }

    /**
     * A session of a build that reads formats 1 and 2 that heard a peer's Hello listing [formats],
     * the format versions the peer reads: one with a format in common stays open.
     */
    private fun withPeerReading(formats: List<ULong>): Session {
        val a = Session(formats = listOf(1uL, 2uL), primitives = primitives)
        a.open(view, now = 0)
        val hello = SessionMessages.write(SessionMessage.Hello(listOf(1uL), formats, view.digest), naming)
            .let(FrameWriter()::frames)
        a.feed(hello)
        return a
    }

    @Test
    fun `a peer that reads no format this build writes ends the session at Hello as with no transport in common`() {
        val a = Session(primitives = primitives)
        a.open(view, now = 0)
        val hello = SessionMessage.Hello(listOf(1uL), listOf(2uL), view.digest)
        val out = a.feed(FrameWriter().frames(SessionMessages.write(hello, naming)))
        assertIs<SessionMessage.Bye>((out.first() as SessionOut.Send).message)
        assertEquals(SessionOut.Close(CloseWhy.NoTransport), out.last())
        assertEquals(CloseWhy.NoTransport, a.closedWhy)
        assertEquals(null, a.transport, "A transport is agreed with a peer nothing can pass to.")
        assertTrue(out.none { it is SessionOut.Judge || it is SessionOut.HandOver })
        // A peer that reads format 1 beside a later one goes on.
        val b = Session(primitives = primitives)
        b.open(view, now = 0)
        val both = SessionMessage.Hello(listOf(1uL), listOf(1uL, 2uL), view.digest)
        b.feed(FrameWriter().frames(SessionMessages.write(both, naming)))
        assertEquals(null, b.closedWhy)
    }

    @Test
    fun `a peer that does not list format 1 is handed no object and one that does is`() {
        val later = PublicBytes(
            encodeCbor(CborList(listOf(CborBytes(encodeCbor(cborMap(1 to CborUInt(2uL)))), CborBytes(ByteArray(64))))),
        )
        val statement = PublicBytes(
            encodeCbor(CborList(listOf(CborBytes(encodeCbor(cborMap(1 to CborUInt(1uL)))), CborBytes(ByteArray(64))))),
        )
        val ask = Ask(AskKind.Header, id(7))
        val bundle = Bundle(
            statements = listOf(statement, later),
            entries = listOf(BundleEntry(statement, payload = PublicBytes(bytes(2, 40)), deviceAdd = statement)),
            payloads = listOf(PublicBytes(bytes(3, 40))),
            asks = listOf(ask),
            names = listOf(PublicBytes(bytes(4, 40))),
            boxes = listOf(statement),
        )
        fun sent(session: Session) = session.send(listOf(bundle), listOf(ask))
            .filterIsInstance<SessionOut.Send>()
            .map { (it.message as SessionMessage.BundlePart).bundle }
            .reduce(Bundle::plus)
        // Format 2 alone: only the asks go, and the object of format 2.
        assertEquals(Bundle(statements = listOf(later), asks = listOf(ask)), sent(withPeerReading(listOf(2uL))))
        // Format 1: every object of format 1 goes, and the one of format 2 does not.
        assertEquals(bundle.copy(statements = listOf(statement)), sent(withPeerReading(listOf(1uL))))
        assertEquals(bundle, sent(withPeerReading(listOf(1uL, 2uL))))
    }

    @Test
    fun `what waited is no refusal and stays available to later hand-overs`() {
        val (a, _) = opened()
        val waited = setOf(id(8), id(9))
        val expected = listOf<SessionOut>(SessionOut.HandOver(view.ends, emptyList()))
        assertEquals(expected, a.judged(view, refused = 0, waiting = waited))
        assertEquals(waited, a.waiting)
        a.send(emptyList(), emptyList())
        assertEquals(expected, a.stateChanged(view))
        assertEquals(waited, a.waiting)
        assertEquals(null, a.closedWhy)
    }

    @Test
    fun `a message before Hello ends the session and a type the build does not know is skipped`() {
        val a = Session(primitives = primitives)
        a.open(view, now = 0)
        val writer = FrameWriter()
        val unknown = writer.frames(MessageBytes(0x7f, bytes(1, 8)))
        assertEquals(emptyList(), a.feed(unknown))
        val ends = writer.frames(SessionMessages.write(Parts.ends(ends).single(), naming))
        assertEquals(SessionOut.Close(CloseWhy.Protocol), a.feed(ends).last())
    }

    @Test
    fun `differing digests exchange ends and ask for a hand-over`() {
        val a = Session(primitives = primitives)
        val b = Session(primitives = primitives)
        val other = endsOf(mapOf(id(1) to listOf(id(3))))
        val helloA = a.open(view, now = 0).frames()
        val helloB = b.open(SessionView(true, other, other.digest(primitives)), now = 0).frames()
        val endsFromB = b.feed(helloA).frames()
        val endsFromA = a.feed(helloB).frames()
        val handOver = a.feed(endsFromB).filterIsInstance<SessionOut.HandOver>().single()
        assertEquals(other, handOver.peerEnds)
        assertEquals(view.ends, b.feed(endsFromA).filterIsInstance<SessionOut.HandOver>().single().peerEnds)
    }

    @Test
    fun `a session is settled with equal ends once nothing is under way`() {
        val (a, b) = opened()
        // Each owes the hand-over its Hello asked for.
        assertFalse(a.settled)
        a.send(emptyList(), emptyList())
        assertTrue(a.settled)
        // A bundle of the peer's is not settled until it is judged, and the hand-over after it sent.
        b.send(emptyList(), emptyList())
        val judge = a.feed(b.send(listOf(Bundle(statements = listOf(PublicBytes(bytes(1, 32))))), emptyList()).frames())
        assertIs<SessionOut.Judge>(judge.single())
        assertFalse(a.settled)
        val after = a.judged(view, refused = 0)
        assertEquals(listOf<SessionOut>(SessionOut.HandOver(view.ends, emptyList())), after)
        assertFalse(a.settled)
        a.send(emptyList(), emptyList())
        assertTrue(a.settled)
        // A change of the state asks for a hand-over again.
        a.stateChanged(view)
        assertFalse(a.settled)
        a.send(emptyList(), emptyList())
        assertTrue(a.settled)
    }

    @Test
    fun `a session is not settled between two frames of one message`() {
        val (a, b) = opened()
        a.send(emptyList(), emptyList())
        b.send(emptyList(), emptyList())
        assertTrue(a.settled)
        val frames = b.send(listOf(Bundle(statements = listOf(PublicBytes(bytes(1, 70_000))))), emptyList()).frames()
        assertTrue(frames.size > 1)
        assertEquals(emptyList(), a.feed(frames.take(1)))
        assertFalse(a.settled, "The first frame of a bundle came, and the rest did not.")
        assertIs<SessionOut.Judge>(a.feed(frames.drop(1)).single())
    }

    @Test
    fun `a session is not settled while a send said more of its hand-over follows`() {
        val (a, _) = opened()
        val bundle = Bundle(statements = listOf(PublicBytes(bytes(1, 32))))
        assertTrue(a.send(listOf(bundle), emptyList(), peerShowsMore = false, more = true).frames().isNotEmpty())
        assertFalse(a.settled)
        // A slice that holds nothing still tells the session; the last says no more follows.
        assertTrue(a.send(emptyList(), emptyList(), peerShowsMore = false, more = true).frames().isEmpty())
        assertFalse(a.settled)
        assertTrue(a.send(emptyList(), emptyList(), peerShowsMore = false, more = false).frames().isEmpty())
        assertTrue(a.settled)
    }

    @Test
    fun `a giver ahead of its peer is settled once it handed all the peer lacks and the peer shows nothing more`() {
        val ahead = endsOf(mapOf(id(1) to listOf(id(3))))
        val aheadView = SessionView(peerActive = true, ends = ahead, digest = ahead.digest(primitives))
        val a = Session(primitives = primitives)
        val b = Session(primitives = primitives)
        val helloA = a.open(aheadView, now = 0).frames()
        val helloB = b.open(view, now = 0).frames()
        // Different digests: each sends its Ends, and is asked for a hand-over once it has the other's.
        val endsA = helloB.flatMap { a.receiveFrame(it, now = 1) }.frames()
        val endsB = helloA.flatMap { b.receiveFrame(it, now = 1) }.frames()
        assertIs<SessionOut.HandOver>(endsB.flatMap { a.receiveFrame(it, now = 1) }.single())
        assertIs<SessionOut.HandOver>(endsA.flatMap { b.receiveFrame(it, now = 1) }.single())
        // The ends differ: A is settled only where it handed all, and the peer shows nothing it lacks.
        a.send(listOf(Bundle(statements = listOf(PublicBytes(bytes(3, 32))))), emptyList(), peerShowsMore = true)
        assertFalse(a.settled)
        a.stateChanged(aheadView)
        a.send(emptyList(), emptyList(), peerShowsMore = false)
        assertTrue(a.settled)
        // Its state moves on: not settled until a hand-over is sent against it.
        val further = endsOf(mapOf(id(1) to listOf(id(4))))
        a.stateChanged(SessionView(peerActive = true, ends = further, digest = further.digest(primitives)))
        assertFalse(a.settled)
        // B, behind and with nothing for A, is not settled while its ends differ from A's.
        b.send(emptyList(), emptyList(), peerShowsMore = true)
        assertFalse(b.settled)
    }

    @Test
    fun `a session is not settled while an open ask of its own is within its grace and is after it`() {
        val (a, b) = opened()
        b.send(emptyList(), emptyList())
        val ask = Ask(AskKind.Payload, id(9))
        assertTrue(a.send(listOf(Bundle(asks = listOf(ask))), listOf(ask), now = 10).frames().isNotEmpty())
        assertEquals(setOf(ask), a.asksSent)
        assertFalse(a.settled, "An answer to the ask may be on its way.")
        assertEquals(10 + ASK_GRACE_MILLIS, a.graceEndsAt)
        a.tick(now = 10 + ASK_GRACE_MILLIS - 1)
        assertFalse(a.settled)
        // A peer that does not hold what was asked sends nothing: settled once the grace passed.
        a.tick(now = 10 + ASK_GRACE_MILLIS)
        assertTrue(a.settled)
        assertEquals(null, a.graceEndsAt)
        // An answer within the grace settles it too: the ask is lacked no more.
        val (c, d) = opened()
        d.send(emptyList(), emptyList())
        c.send(listOf(Bundle(asks = listOf(ask))), listOf(ask), now = 10)
        assertFalse(c.settled)
        c.stateChanged(view)
        c.send(emptyList(), emptyList(), now = 20)
        assertTrue(c.settled)
        // Every ask sent is remembered, answered or not.
        assertEquals(setOf(ask), c.asksEverSent)
        assertEquals(emptySet(), c.asksSent)
    }

    @Test
    fun `a name record icon or recovery box the peer handed does not go back to it`() {
        val (a, b) = opened()
        val name = PublicBytes(bytes(1, 40))
        val box = PublicBytes(bytes(2, 40))
        val other = PublicBytes(bytes(3, 40))
        val icon = PublicBytes(bytes(4, 40))
        val incoming = Bundle(names = listOf(name), boxes = listOf(box), icons = listOf(icon))
        val judged = a.feed(b.send(listOf(incoming), emptyList()).frames())
        assertIs<SessionOut.Judge>(judged.single())
        a.judged(view, refused = 0)
        val outgoing = incoming.copy(names = listOf(name, other), icons = listOf(icon, other))
        val sent = a.send(listOf(outgoing), emptyList())
        val bundle = (sent.filterIsInstance<SessionOut.Send>().single().message as SessionMessage.BundlePart).bundle
        assertEquals(listOf(other), bundle.names)
        assertEquals(emptyList(), bundle.boxes)
        assertEquals(listOf(other), bundle.icons)
        assertTrue(a.send(listOf(outgoing), emptyList()).frames().isEmpty())
    }

    @Test
    fun `a record is remembered by the hash of the primitives the session is given`() {
        val name = PublicBytes(bytes(1, 40))
        val other = PublicBytes(bytes(3, 40))
        // Under the module's hash two records of the same length are two.
        val (a, b) = opened(Primitives(FakeCrypto()))
        a.feed(b.send(listOf(Bundle(names = listOf(name))), emptyList()).frames())
        a.judged(view, refused = 0)
        val sent = a.send(listOf(Bundle(names = listOf(name, other))), emptyList())
        val bundle = (sent.filterIsInstance<SessionOut.Send>().single().message as SessionMessage.BundlePart).bundle
        assertEquals(listOf(other), bundle.names)
        // Under a hash that gives every record the same value, the second counts as the first:
        // the session keeps what its primitives hash, and nothing of its own.
        val same = object : NativeAccountCrypto by FakeCrypto() {
            override fun sha256(data: ByteArray): ByteArray = ByteArray(32)
        }
        val (c, d) = opened(Primitives(same))
        c.feed(d.send(listOf(Bundle(names = listOf(name))), emptyList()).frames())
        c.judged(view, refused = 0)
        assertTrue(c.send(listOf(Bundle(names = listOf(other))), emptyList()).frames().isEmpty())
    }

    @Test
    fun `what the session remembers of records is counted one entry for each however large`() {
        val (a, b) = opened()
        // Records of 256 KiB each: the session keeps a digest of each, and counts them.
        val records = (1..4).map { PublicBytes(bytes(it, OBJECT_LIMIT)) }
        val judged = a.feed(b.send(listOf(Bundle(boxes = records)), emptyList()).frames())
        assertIs<SessionOut.Judge>(judged.single())
        a.judged(view, refused = 0)
        assertEquals(4, a.recordsRemembered)
        // Each still does not go back to the peer that handed it.
        val sent = a.send(listOf(Bundle(boxes = records + PublicBytes(bytes(9, 40)))), emptyList())
        val bundle = (sent.filterIsInstance<SessionOut.Send>().single().message as SessionMessage.BundlePart).bundle
        assertEquals(listOf(PublicBytes(bytes(9, 40))), bundle.boxes)
        assertEquals(5, a.recordsRemembered)
    }

    @Test
    fun `an end that waits beside an ask - the session holds what waits after the judging past the hand-over`() {
        val (a, b) = opened()
        val ask = Ask(AskKind.Header, id(7))
        val outs = a.feed(b.send(listOf(Bundle(asks = listOf(ask))), emptyList()).frames())
        val before = outs.filterIsInstance<SessionOut.HandOver>().single()
        assertEquals(listOf(ask), before.peerAsks)
        assertTrue(a.waiting.isEmpty())
        val after = a.judged(view, refused = 0, waiting = setOf(id(8)))
        assertEquals(SessionOut.HandOver(view.ends, emptyList()), after.single())
        assertEquals(setOf(id(8)), a.waiting)
    }

    @Test
    fun `more objects that wait than the session keeps end it and none is forgotten while it runs`() {
        val (a, _) = opened()
        val many = (0 until ASKS_LIMIT).map(::distinctId).toSet()
        a.judged(view, refused = 0, waiting = many)
        assertEquals(null, a.closedWhy)
        assertEquals(ASKS_LIMIT, a.waiting.size)
        // The same again is no more.
        a.judged(view, refused = 0, waiting = many)
        assertEquals(null, a.closedWhy)
        val out = a.judged(view, refused = 0, waiting = setOf(distinctId(ASKS_LIMIT + 1)))
        assertEquals(SessionOut.Close(CloseWhy.Limit), out.last())
        assertEquals(CloseWhy.Limit, a.closedWhy)
    }

    @Test
    fun `repeating an open ask keeps its first deadline and expiry leaves it open`() {
        val (a, _) = opened()
        val first = Ask(AskKind.Header, id(7))
        val second = Ask(AskKind.Payload, id(8))
        val both = listOf(first, second)
        a.send(listOf(Bundle(asks = listOf(first))), both, now = 10)
        a.send(listOf(Bundle(asks = both)), both, now = 20)
        assertEquals(10 + ASK_GRACE_MILLIS, a.graceEndsAt)
        a.tick(10 + ASK_GRACE_MILLIS)
        assertEquals(20 + ASK_GRACE_MILLIS, a.graceEndsAt)
        assertFalse(a.settled)
        a.tick(20 + ASK_GRACE_MILLIS)
        assertTrue(a.settled)
        assertEquals(both.toSet(), a.asksSent)
        // An answer closes an ask. Asking again later starts a fresh grace period.
        a.send(emptyList(), listOf(second))
        assertEquals(setOf(second), a.asksSent)
        assertEquals(both.toSet(), a.asksEverSent)
        a.send(listOf(Bundle(asks = listOf(first))), both, now = 3_000)
        assertEquals(3_000 + ASK_GRACE_MILLIS, a.graceEndsAt)
    }

    @Test
    fun `ends in a bundle without asks need judgment and a fresh final send`() {
        val (a, _) = opened()
        a.send(emptyList(), emptyList(), peerShowsMore = false)
        assertTrue(a.settled)
        val changed = endsOf(mapOf(id(1) to listOf(id(3))))
        val bundle = Bundle(ends = changed, statements = listOf(PublicBytes(bytes(1, 32))))
        assertIs<SessionOut.Judge>(a.receive(SessionMessage.BundlePart(bundle, more = false)).single())
        assertFalse(a.settled)
        val next = a.judged(view, refused = 0)
        assertEquals(changed, assertIs<SessionOut.HandOver>(next.single()).peerEnds)
        assertFalse(a.settled)
        a.send(emptyList(), emptyList(), peerShowsMore = false)
        assertTrue(a.settled)
        // Standalone Ends also invalidate the last send, even when the two sides now agree.
        a.receive(SessionMessage.EndsPart(view.ends, more = false))
        assertFalse(a.settled)
        a.send(emptyList(), emptyList())
        assertTrue(a.settled)
    }

    @Test
    fun `judgment keeps the asks open on arrival when a later send prunes them`() {
        val (a, _) = opened()
        val ask = Ask(AskKind.Header, id(7))
        a.send(listOf(Bundle(asks = listOf(ask))), listOf(ask))
        val bundle = Bundle(asks = listOf(Ask(AskKind.Payload, id(9))))
        val out = a.receive(SessionMessage.BundlePart(bundle, more = false))
        val judge = out.filterIsInstance<SessionOut.Judge>().single()
        a.send(emptyList(), emptyList())
        assertEquals(emptySet(), a.asksSent)
        assertEquals(setOf(ask), judge.asked)
        assertFalse(a.settled)
    }

    @Test
    fun `idle closes only past the last frame deadline and Bye codes stay fixed`() {
        val (a, _) = opened()
        // The peer's Hello arrived at 1.
        assertTrue(a.tick(1 + IDLE_LIMIT_MILLIS).isEmpty())
        val out = a.tick(2 + IDLE_LIMIT_MILLIS)
        assertEquals(SessionOut.Close(CloseWhy.Idle), out.last())
        assertEquals(SessionMessage.Bye(8uL), assertIs<SessionOut.Send>(out.first()).message)
        assertEquals(9uL, CloseWhy.Turn.code)
        assertEquals(10uL, CloseWhy.Protocol.code)
    }

    /** An id for each [n], all of them distinct. */
    private fun distinctId(n: Int): Id = Id.of(
        ByteArray(32) { index -> if (index < 4) (n shr (24 - 8 * index)).toByte() else 0 },
    )
}
