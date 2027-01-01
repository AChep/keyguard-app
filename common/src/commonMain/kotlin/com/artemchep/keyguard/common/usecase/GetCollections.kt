package com.artemchep.keyguard.common.usecase

import arrow.core.Either
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.model.DCollection
import kotlinx.coroutines.flow.Flow

/**
 * Provides a list of all available on the
 * device collections.
 */
interface GetCollections : () -> Flow<List<DCollection>> {
    /** Permission checks must also see a failed read so they can revoke earlier grants. */
    fun observeResults(): Flow<Either<Throwable, List<DCollection>>> = invoke().attempt()
}
