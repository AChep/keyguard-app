package com.artemchep.keyguard.apple.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class NavigationStackObserversTest {
    @Test
    fun eachObservedWindowKeepsItsTopDetailUntilCoveredOrClosed() = runTest {
        val top = mutableMapOf("vault" to 1L, "watchtower" to 2L)
        val observers = NavigationStackObservers(backgroundScope, top::get)
        // Restoring a stack alone must not start the detail.
        observers.emit("vault")
        assertFalse(observers.isVisible(1L).first())

        val vault = observers.observe("vault") {}
        runCurrent()
        assertTrue(observers.isVisible(1L).first())
        assertFalse(observers.isVisible(2L).first())
        observers.observe("watchtower") {}
        runCurrent()
        assertTrue(observers.isVisible(1L).first())
        assertTrue(observers.isVisible(2L).first())

        top.remove("watchtower")
        observers.emit("watchtower")
        assertFalse(observers.isVisible(2L).first())
        assertTrue(observers.isVisible(1L).first())
        top["watchtower"] = 3L
        observers.emit("watchtower")
        vault.cancel()
        runCurrent()
        assertFalse(observers.isVisible(1L).first())
        assertTrue(observers.isVisible(3L).first())

        top.clear()
        observers.emitAll()
        assertFalse(observers.isVisible(3L).first())
    }

    @Test
    fun cancellingBeforeRegistrationCannotLeaveAnObserver() = runTest {
        var deliveries = 0
        val observers = NavigationStackObservers(backgroundScope) { 1L }
        val observation = observers.observe("vault") { deliveries++ }
        observation.cancel()
        runCurrent()
        observers.emit("vault")
        assertFalse(observers.isVisible(1L).first())
        assertEquals(0, deliveries)
    }

    @Test
    fun delayedCleanupCannotClearAReplacementWithTheSameCallback() = runTest {
        var deliveries = 0
        val notify: () -> Unit = { deliveries++ }
        val observers = NavigationStackObservers(backgroundScope) { 1L }
        val first = observers.observe("vault", notify)
        runCurrent()
        val next = observers.observe("vault", notify)
        first.cancel()
        runCurrent()
        observers.emit("vault")
        assertEquals(3, deliveries)
        assertTrue(observers.isVisible(1L).first())
        next.cancel()
        runCurrent()
        assertFalse(observers.isVisible(1L).first())
    }
}
