package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.codec.CollectionKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.bytes
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionKey
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeyDeclaration
import com.artemchep.keyguard.feature.nativeaccount.model.Keybox
import com.artemchep.keyguard.feature.nativeaccount.model.KeysPart
import com.artemchep.keyguard.feature.nativeaccount.model.Rekey
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.model.StatementBase
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A grant whose keys do not all fit one statement ([HostStatementWriter.grantKeys]): it seals those
 * that fit and leaves the others to a `rekey`.
 */
class GrantFittingTest {
    @Test
    fun `a grant too large for every key seals those it is said to and the plan of a revoke after it is the same`() {
        val fixture = HostFixture()
        val collection = fixture.create()
        val ann = fixture.guest("Ann")
        val edit = fixture.grant(collection, ann).statement.statement.id
        // Every key by one statement the host's device holds, which no one statement could.
        val codec = CollectionKeys(fixture.primitives)
        val many = List(MANY_KEYS) { index ->
            val secret = bytes(index % 256, 32).also { it[0] = (index / 256).toByte() }
            val key = CollectionKey(collection, codec.keyId(collection, codec.commitment(secret), emptyList()))
            key.also { fixture.secrets[it] = secret }
        }
        val declaring = Rekey(
            StatementBase(Id.of(fixture.fresh()), fixture.acct, n = 100uL, prev = emptySet(), personSigned = true),
            KeysPart(
                declarations = many.map { KeyDeclaration(collection, it.key, emptySet()) },
                boxes = listOf(Keybox(fixture.acct, many.mapTo(HashSet()) { it.key })),
            ),
        )
        val holds = { statement: Statement ->
            fixture.holdings.let { it.copy(statements = it.statements + (statement.id to statement)) }
        }
        fixture.holdings = holds(declaring)

        val all = sealableKeys(fixture.held, fixture.keys(), collection, ann.id)
        assertEquals(many.toSet(), all.toSet())
        val said = fixture.hosts.grantKeys(fixture.held, collection, ann.id, GrantLevel.View, fixture.secrets.keys)
        assertTrue(said.size in 1..<all.size)
        val view = assertIs<Signed.Done<Granted>>(fixture.tryGrant(collection, ann.id, GrantLevel.View)).value
        assertEquals(said, view.sealed)
        assertEquals(all.drop(said.size), view.leftToRekey)

        // What the grant seals changes whether a rekey follows, and nothing of the revoke.
        val grant = assertIs<Grant>(view.statement.statement)
        val after = listOf(said, all).map { sealed ->
            val box = Keybox(ann.id, sealed.mapTo(HashSet()) { it.key })
            holds(grant.copy(keys = KeysPart(emptyList(), listOf(box))))
        }
        assertEquals(
            listOf(true, false),
            after.map { isRekeyNeeded(StatementsHeld.of(it), fixture.secrets.keys) },
        )
        val plans = after.map { fixture.hosts.plan(fixture.questions(it), RemovalTarget.Revoke(edit)).ready() }
        assertEquals(plans.last(), plans.first())
        assertEquals(1, plans.first().keys.newKeys.size)
    }

    private companion object {
        /** More keys than one statement holds in a keybox: each takes 66 bytes of it. */
        const val MANY_KEYS = 4_200
    }
}
