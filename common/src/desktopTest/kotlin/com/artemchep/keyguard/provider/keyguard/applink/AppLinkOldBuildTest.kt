package com.artemchep.keyguard.provider.keyguard.applink

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DAppLinkSyncCategory
import com.artemchep.keyguard.common.service.appsync.AppSyncRecorder
import com.artemchep.keyguard.feature.p2psync.model.EntryKind
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Three linked apps, of which C runs a build from before some kinds were added: it does not
 * hold back the others, and catches up once it updates.
 */
class AppLinkOldBuildTest {
    private companion object {
        const val BROWSER = "com.example.browser"
        const val STORE = "com.example.store"

        /** The kinds the build of C does not know. */
        val NEW_KINDS = arrayOf(EntryKind.URL_BLOCK, EntryKind.PRIVILEGED_APP, EntryKind.WATCHTOWER_READ)
    }

    private suspend fun trioWithOldBuild(): Triple<AppLinkTestDevice, AppLinkTestDevice, AppLinkTestDevice> =
        linkedTrio().also { (a, b, c) ->
            c.forgetKinds(*NEW_KINDS)
            // B made the object key of the link already: A must not make another one.
            a.receive(b)
            a.receive(c)
            b.receive(a)
        }

    @Test
    fun `an old device passes on the changes of a kind it does not know`() = runTest {
        val (a, b, c) = trioWithOldBuild()
        a.addPrivilegedApp(BROWSER)
        a.addUrlBlock("Bank", uri = "bank.example")
        // B hears of A only through C.
        c.receiveWithout(a, *NEW_KINDS)
        b.receive(c)
        assertEquals(listOf(BROWSER), b.privilegedAppList().map { it.packageName })
        assertEquals("bank.example", b.urlBlock("Bank").uri)
        assertTrue(c.privilegedAppList().isEmpty())
        assertTrue(c.urlBlockList().isEmpty())

        // An edit and a delete too: B must not keep trusting an app removed on A.
        a.time += 1_000
        a.removePrivilegedApp(a.privilegedApp(BROWSER))
        a.editUrlBlock(a.urlBlock("Bank"), uri = "new-bank.example")
        c.receiveWithout(a, *NEW_KINDS)
        b.receive(c)
        assertTrue(b.privilegedAppList().isEmpty())
        assertEquals("new-bank.example", b.urlBlock("Bank").uri)
        assertEquals(a.entries(), b.entries())
    }

    @Test
    fun `records from before the kinds were synced are published despite an old device`() = runTest {
        val (a, b) = trioWithOldBuild()
        a.addPrivilegedApp(BROWSER, recorder = AppSyncRecorder.None)
        a.materialize()
        b.receive(a)
        assertEquals(listOf(BROWSER), b.privilegedAppList().map { it.packageName })
    }

    @Test
    fun `an updated device writes what it kept while it was old`() = runTest {
        val (a, _, c) = trioWithOldBuild()
        a.addPrivilegedApp(BROWSER)
        a.addUrlBlock("Bank", uri = "bank.example")
        a.addUrlBlock("Gone")
        a.addForwarder("Work")
        a.putAlert("a", remoteId = "item")
        a.readAlertsOf("a")
        c.receiveWithout(a, *NEW_KINDS)
        assertEquals(1, c.forwarderList().size)
        a.removeUrlBlock(a.urlBlock("Gone"))
        c.receiveWithout(a, *NEW_KINDS)
        c.putAlert("c", remoteId = "item")
        assertFalse(c.isAlertRead("c"))

        // The old build knew the forwarders: this one was deleted, and the delete not recorded.
        c.db.generatorEmailRelayQueries.deleteAll()

        // The first pass of the new build, without anyone to hear from.
        c.time = a.time + 1_000
        c.materialize()
        assertTrue(c.forwarderList().isEmpty())
        assertEquals(listOf(BROWSER), c.privilegedAppList().map { it.packageName })
        assertEquals(listOf("bank.example"), c.urlBlockList().map { it.uri })
        assertTrue(c.isAlertRead("c"))
        assertEquals(a.entries(), c.entries())

        // It catches up once: a later pass does not write the records again.
        c.db.privilegedAppQueries.deleteAll()
        c.materialize()
        assertTrue(c.privilegedAppList().isEmpty())
    }

    @Test
    fun `an updated device does not double a record it has already`() = runTest {
        val (a, _, c) = trioWithOldBuild()
        // The old build has privileged apps, but does not sync them.
        c.addPrivilegedApp(BROWSER, recorder = AppSyncRecorder.None)
        c.addPrivilegedApp(STORE, recorder = AppSyncRecorder.None)
        a.addPrivilegedApp(BROWSER)
        c.receiveWithout(a, *NEW_KINDS)
        // Arrives in the same pass that catches up.
        a.addPrivilegedApp(STORE)
        c.time = a.time + 1_000
        c.receive(a)

        assertEquals(listOf(BROWSER, STORE), c.privilegedAppList().map { it.packageName }.sorted())
        listOf(BROWSER, STORE).forEach { app ->
            assertEquals(a.privilegedAppSyncId(app), c.privilegedAppSyncId(app))
        }
        assertEquals(a.entriesOf(EntryKind.PRIVILEGED_APP).size, c.entriesOf(EntryKind.PRIVILEGED_APP).size)
    }

    @Test
    fun `an updated device writes nothing of a category that is off`() = runTest {
        val (a, _, c) = trioWithOldBuild()
        a.addPrivilegedApp(BROWSER)
        a.addPrivilegedApp(STORE)
        a.addUrlBlock("Bank")
        a.putAlert("a", remoteId = "item")
        a.readAlertsOf("a")
        c.addPrivilegedApp(STORE, recorder = AppSyncRecorder.None)
        c.putAlert("c", remoteId = "item")
        c.receiveWithout(a, *NEW_KINDS)

        c.time = a.time + 1_000
        listOf(DAppLinkSyncCategory.PRIVILEGED_APPS, DAppLinkSyncCategory.WATCHTOWER_READ)
            .forEach { c.switches.set(it, false).bind() }
        c.materialize()
        assertEquals(listOf(STORE), c.privilegedAppList().map { it.packageName })
        assertFalse(c.isAlertRead("c"))
        assertEquals(1, c.urlBlockList().size)
        // Nothing is lost: it may hold the last copy of a record.
        assertEquals(a.entries(), c.entries())
    }
}
