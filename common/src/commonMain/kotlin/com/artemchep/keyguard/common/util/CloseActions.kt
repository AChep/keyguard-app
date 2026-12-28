package com.artemchep.keyguard.common.util

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** What has to stop together with its owner. An action added after the owner closed runs at once. */
internal class CloseActions : AutoCloseable {
    private val lock = SynchronizedObject()
    private var actions: MutableList<() -> Unit>? = mutableListOf()

    fun add(action: () -> Unit) {
        val added = synchronized(lock) { actions?.add(action) ?: false }
        if (!added) action()
    }

    /** Runs every action once, also if some fail, and then throws the first failure. */
    override fun close() {
        val pending = synchronized(lock) { actions.also { actions = null } }.orEmpty()
        pending
            .mapNotNull { action -> runCatching(action).exceptionOrNull() }
            .reduceOrNull { first, other -> first.apply { addSuppressed(other) } }
            ?.let { throw it }
    }
}
