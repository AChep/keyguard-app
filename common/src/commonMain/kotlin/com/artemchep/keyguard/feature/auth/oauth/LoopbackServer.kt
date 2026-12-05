package com.artemchep.keyguard.feature.auth.oauth

/**
 * Serves [handler] on `http://127.0.0.1` at a free port, until [isDone]
 * returns true. [finish] receives a result after the browser has its
 * response. [launch] receives the origin of the server once it listens.
 * The owner of the attempt bounds it with a timeout.
 */
internal expect suspend fun <T : Any> serveLoopback(
    isDone: () -> Boolean,
    handler: LoopbackHandler<T>,
    finish: (T) -> Unit,
    launch: suspend (origin: String) -> Unit,
)
