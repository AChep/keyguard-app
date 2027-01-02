package com.artemchep.keyguard.feature.auth.nativeaccount.devices

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import kotlinx.collections.immutable.ImmutableList
import org.jetbrains.compose.resources.StringResource
import kotlin.math.nextDown
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

internal sealed interface NativeTransferState {
    data object Loading : NativeTransferState
    data object Unavailable : NativeTransferState
    class Failed(val retry: () -> Unit) : NativeTransferState

    class Sending(
        val device: String,
        val platform: String,
        val subtitle: String,
        val summary: Summary,
        val items: ImmutableList<Item>,
        val otherCount: Int,
        val vault: ImmutableList<VaultChange>,
        val showMore: (() -> Unit)?,
    ) : NativeTransferState

    class Summary(
        val count: Int,
        val oldest: Instant?,
        val includesRemoval: Boolean,
    )

    class Item(
        val id: String,
        val collectionId: String,
        val title: String,
        val type: DSecret.Type,
        val collection: String?,
        val count: Int,
        val open: () -> Unit,
    )

    class VaultChange(
        val label: StringResource,
        val count: Int,
    )

    class Limits(
        val title: String,
        val reset: String,
        val resetAt: Instant,
        val received: ImmutableList<Amount>,
        val sent: ImmutableList<Amount>,
    ) : NativeTransferState {
        // The intake window is a UTC day, even when the local clocks change.
        fun timeFraction(
            now: Instant,
            showUsed: Boolean,
        ): Double {
            val left = ((resetAt - now) / 1.days).coerceIn(0.0, 1.0)
            return if (showUsed) 1.0 - left else left
        }
    }

    class Amount(
        val kind: IntakeKind,
        val used: Long,
        val limit: Long,
    ) {
        val reached = used >= limit
        val remaining = (limit - used).coerceAtLeast(0L)

        fun fraction(showUsed: Boolean): Double {
            val bytes = if (showUsed) used else remaining
            return when {
                bytes == 0L -> 0.0
                bytes >= limit -> 1.0
                else -> (bytes.toDouble() / limit).coerceAtMost(1.0.nextDown())
            }
        }
    }
}
