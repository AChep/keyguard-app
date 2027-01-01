package com.artemchep.keyguard.di

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.provider.keyguard.applink.AppLinkComponents
import com.artemchep.keyguard.common.model.MasterKey
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.vault.VaultDatabaseSessionAccess
import com.artemchep.keyguard.common.service.vault.VaultSession
import com.artemchep.keyguard.common.service.vault.VaultSessionFactory
import com.artemchep.keyguard.common.util.CloseActions
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.koin.core.Koin
import org.koin.core.qualifier.named
import org.koin.core.scope.Scope
import org.koin.core.scope.ScopeCallback
import org.koin.dsl.module

/** Type-qualified scope; its definitions are installed with the application graph. */
class VaultSessionScope private constructor()

class VaultScopeSource(val masterKey: MasterKey) {
    val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val closeActions = CloseActions().apply { add { coroutineScope.cancel() } }

    /**
     * Runs the [action] when the session closes, or at once if it already did. Use it for anything
     * that must not outlive the session: `onClose` of a definition waits for the UI to leave.
     */
    fun onSessionClose(action: () -> Unit) = closeActions.add(action)

    internal fun close() = closeActions.close()
}

interface KeyguardKoinOwner {
    val koin: Koin
}

/**
 * How long UI that stopped drawing can keep the container of a closed session.
 * The time runs on the main thread, so a busy one extends it.
 */
internal val VAULT_SESSION_HOLD_LIMIT = 2.seconds

private class KoinVaultSession(private val delegate: Scope) : VaultSession {
    private val lock = SynchronizedObject()
    private val mutableActive = MutableStateFlow(true)
    private var closed = false
    private var holds = 0
    override val id: String = delegate.id
    override val active = mutableActive.asStateFlow()

    init {
        delegate.registerCallback(object : ScopeCallback {
            override fun onScopeClose(scope: Scope) {
                // Application shutdown can close a scope without going through
                // the session owner. Publish retirement in that case as well.
                mutableActive.value = false
                // Koin only closes the scope if its callbacks return.
                runCatching { scope.getSource<VaultScopeSource>()?.close() }
            }
        })
    }

    fun <T> resolve(block: Scope.() -> T): T? = synchronized(lock) {
        if (mutableActive.value) delegate.block() else null
    }

    override fun retire() = synchronized(lock) {
        mutableActive.value = false
    }

    override fun close() = synchronized(lock) {
        if (!closed) {
            closed = true
            mutableActive.value = false
            try {
                delegate.getSource<VaultScopeSource>()?.close()
            } finally {
                closeDelegateOnceReleased()
            }
        }
    }

    /**
     * The limit has to outlive the work of the session, and to run on the main thread: another
     * one could close the container in the middle of a layout pass, which still looks things up.
     */
    @OptIn(DelicateCoroutinesApi::class)
    private fun closeDelegateOnceReleased() {
        if (holds == 0) {
            closeDelegate()
        } else {
            GlobalScope.launch(Dispatchers.Main) {
                delay(VAULT_SESSION_HOLD_LIMIT)
                synchronized(lock) { closeDelegate() }
            }
        }
    }

    fun hold(): VaultSessionHold? = synchronized(lock) {
        if (mutableActive.value) {
            holds++
            VaultSessionHold(delegate, ::release)
        } else {
            null
        }
    }

    private fun release() = synchronized(lock) {
        holds--
        if (holds == 0 && closed) closeDelegate()
    }

    private fun closeDelegate() {
        // The UI, the limit and the application shutdown can each be first.
        if (!delegate.closed) delegate.close()
    }
}

/** Only DI, UI, and framework adapters may resolve through the container. */
fun <T> VaultSession.resolve(block: Scope.() -> T): T? =
    (this as? KoinVaultSession)?.resolve(block)

/** Framework/UI boundary. Resolves from an active session, or cancels the caller when it is retired. */
fun <T> VaultSession.resolveOrCancel(block: Scope.() -> T): T =
    resolve(block) ?: throw CancellationException("Vault session retired")

/**
 * UI boundary. Keeps the container of a closed session open until the hold is released, at most
 * for [VAULT_SESSION_HOLD_LIMIT]. Returns `null` if the session is retired.
 */
internal fun VaultSession.hold(): VaultSessionHold? =
    (this as? KoinVaultSession)?.hold()

/** Also allows isolated test graphs to exercise the real retirement behavior. */
internal fun Scope.asVaultSession(): VaultSession = KoinVaultSession(this)

internal class KoinVaultSessionFactory(private val koin: Koin) : VaultSessionFactory {
    // Any failure of the container has to release the scope source; the cause is rethrown as is.
    @Suppress("TooGenericExceptionCaught")
    override fun create(masterKey: MasterKey): VaultSession {
        val source = VaultScopeSource(masterKey)
        try {
            return koin.createScope(
                scopeId = Uuid.random().toString(),
                qualifier = named<VaultSessionScope>(),
                source = source,
            ).asVaultSession()
        } catch (e: Throwable) {
            source.close()
            throw e
        }
    }

    override fun onPasswordUnlock(session: VaultSession, password: String) {
        // Optional maintenance must never delay vault access. Cancel it on lock.
        session.resolve { getSource<VaultScopeSource>() }?.coroutineScope?.launch {
            runCatchingUnlessCancelled {
                session.resolve { get<AppLinkComponents>() }?.invitations?.prepareOnUnlock(password)
            }
        }
    }

    // Any failure of the unlock, cancellation included, has to close the session; the cause is rethrown as is.
    @Suppress("TooGenericExceptionCaught")
    override suspend fun createAuthenticated(masterKey: MasterKey): VaultSession {
        val session = create(masterKey)
        try {
            checkNotNull(session.resolve { get<VaultDatabaseManager>() }).get().bind()
            currentCoroutineContext().ensureActive()
            return session
        } catch (e: Throwable) {
            session.close()
            throw e
        }
    }
}

internal class VaultSessionLifecycleModule {
    val module = module {
        single<VaultSessionFactory> { KoinVaultSessionFactory(getKoin()) }
        single<VaultDatabaseSessionAccess> {
            VaultDatabaseSessionAccess { session -> session.resolve { get<VaultDatabaseManager>() } }
        }
    }
}
