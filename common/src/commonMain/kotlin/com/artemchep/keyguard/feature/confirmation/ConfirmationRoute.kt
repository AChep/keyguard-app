package com.artemchep.keyguard.feature.confirmation

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.navigation.DialogRouteForResult
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.platform.parcelize.LeParcelable
import com.artemchep.keyguard.platform.parcelize.LeParcelize
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable

class ConfirmationRoute(
    val args: Args,
) : DialogRouteForResult<ConfirmationResult> {
    data class Args(
        val icon: (@Composable () -> Unit)? = null,
        val title: String? = null,
        val subtitle: String? = null,
        val message: String? = null,
        val items: List<Item<Any?>> = emptyList(),
        val docUrl: String? = null,
        /**
         * Cross-field errors keyed by string item key, evaluated on every form change. An
         * error is a resource, or text formatted up front when the resource takes arguments.
         */
        val validate: ((Map<String, Any?>) -> Map<String, TextHolder>)? = null,
        /**
         * Keys of the items to hide, evaluated on every form change. A hidden item keeps
         * its value for when it shows again, but is not validated or confirmed.
         */
        val hidden: ((Map<String, Any?>) -> Set<String>)? = null,
        val confirmLabel: String? = null,
        /** Long access lists keep their field values in the producer while rows scroll off screen. */
        val lazyItems: Boolean = false,
    ) {
        sealed interface Item<out T> {
            val key: String
            val value: T
            val enabled: Boolean

            data class BooleanItem(
                override val key: String,
                override val value: Boolean = false,
                override val enabled: Boolean = true,
                val title: String,
                val text: String? = null,
                val textMaxLines: Int = Int.MAX_VALUE,
            ) : Item<Boolean>

            data class StringItem(
                override val key: String,
                override val value: String = "",
                override val enabled: Boolean = true,
                val title: String,
                val hint: String? = null,
                val description: String? = null,
                val type: Type = Type.Text,
                /**
                 * `true` if the empty value is a valid
                 * value, `false` otherwise.
                 */
                val canBeEmpty: Boolean = true,
                /** Keep this input only in the live form, never in restoration state or native snapshots. */
                val ephemeral: Boolean = false,
                /** `false` if the value may hold line breaks. */
                val singleLine: Boolean = true,
                /** A failed submission, shown until the user edits the field. */
                val initialError: String? = null,
            ) : Item<String> {
                enum class Type {
                    Text,
                    URI,
                    Token,
                    Regex,
                    Command,
                    Password,
                    Username,
                }
            }

            data class EnumItem(
                override val key: String,
                override val value: String = "",
                override val enabled: Boolean = true,
                /** A label above the options; `null` shows the options alone. */
                val title: String? = null,
                val leading: (@Composable () -> Unit)? = null,
                val items: List<Item>,
                val docs: Map<String, Doc> = emptyMap(),
                /** Shown below the whole group regardless of which option is selected. */
                val description: String? = null,
                /** Shows the item as one row that opens a menu of the options; `null` shows them as chips. */
                val menu: Menu? = null,
            ) : Item<String> {
                /** The option with [emptyKey] stands for no choice, which the row shows outlined. */
                data class Menu(
                    val emptyKey: String? = null,
                )

                data class Item(
                    val key: String,
                    val icon: ImageVector? = null,
                    val title: String,
                    val text: String? = null,
                )

                data class Doc(
                    val text: String,
                    val url: String? = null,
                )
            }

            data class FileItem(
                override val key: String,
                override val value: File? = null,
                override val enabled: Boolean = true,
                val title: String,
                val mimeTypes: List<String>,
            ) : Item<FileItem.File?> {
                @LeParcelize
                @Serializable
                data class File(
                    val uri: String,
                    val name: String?,
                    val size: Long?,
                ) : LeParcelable
            }
        }
    }

    @Composable
    override fun Content(
        transmitter: RouteResultTransmitter<ConfirmationResult>,
    ) {
        ConfirmationScreen(
            args = args,
            transmitter = transmitter,
        )
    }
}

fun FilePickerResult.toConfirmationFile() = ConfirmationRoute.Args.Item.FileItem.File(
    uri = uri.toString(),
    name = name,
    size = size,
)

fun RememberStateFlowScope.createConfirmationDialogIntent(
    confirmationRouteFactory: ConfirmationRouteFactory,
    icon: (@Composable () -> Unit)? = null,
    title: String? = null,
    message: String? = null,
    onSuccess: () -> Unit,
): NavigationIntent {
    val route = confirmationRouteFactory.registerRouteResultReceiver(
        args = ConfirmationRoute.Args(
            icon = icon,
            title = title,
            message = message,
        ),
    ) { result ->
        if (result is ConfirmationResult.Confirm) {
            onSuccess()
        }
    }
    return NavigationIntent.NavigateToRoute(route)
}

inline fun <reified T> RememberStateFlowScope.createConfirmationDialogIntent(
    confirmationRouteFactory: ConfirmationRouteFactory,
    item: ConfirmationRoute.Args.Item<T>,
    noinline icon: (@Composable () -> Unit)? = null,
    title: String? = null,
    message: String? = null,
    noinline validate: ((Map<String, Any?>) -> Map<String, TextHolder>)? = null,
    noinline onSuccess: (T) -> Unit,
): NavigationIntent {
    val route = confirmationRouteFactory.registerRouteResultReceiver(
        args = ConfirmationRoute.Args(
            icon = icon,
            title = title,
            message = message,
            items = listOf(item),
            validate = validate,
        ),
    ) { result ->
        if (result is ConfirmationResult.Confirm) {
            val arg = result.data[item.key]
            if (arg !is T) {
                return@registerRouteResultReceiver
            }
            onSuccess(arg)
        }
    }
    return NavigationIntent.NavigateToRoute(route)
}

/** Shows a confirmation dialog with the [args] and suspends until it closes. */
suspend fun RememberStateFlowScope.awaitConfirmation(
    confirmationRouteFactory: ConfirmationRouteFactory,
    args: ConfirmationRoute.Args,
    onUndelivered: ((ConfirmationResult) -> Unit)? = null,
): ConfirmationResult = suspendCancellableCoroutine { continuation ->
    val receive = confirmationReceiver(onUndelivered) { result ->
        continuation.resume(result) { _, undelivered, _ -> onUndelivered?.invoke(undelivered) }
    }
    val route = confirmationRouteFactory.registerRouteResultReceiver(args = args, block = receive)
    navigate(NavigationIntent.NavigateToRoute(route))
}

// A restored dialog gets a new producer but shares the original result receiver.
internal fun confirmationReceiver(
    onUndelivered: ((ConfirmationResult) -> Unit)?,
    deliver: (ConfirmationResult) -> Unit,
): (ConfirmationResult) -> Unit {
    val delivered = atomic(false)
    return { result ->
        if (delivered.compareAndSet(expect = false, update = true)) deliver(result) else onUndelivered?.invoke(result)
    }
}

/**
 * Shows a single-item confirmation dialog and suspends until it closes.
 * Returns `null` if the dialog was denied or dismissed.
 */
suspend inline fun <reified T> RememberStateFlowScope.awaitConfirmationDialog(
    confirmationRouteFactory: ConfirmationRouteFactory,
    item: ConfirmationRoute.Args.Item<T>,
    noinline icon: (@Composable () -> Unit)? = null,
    title: String? = null,
    message: String? = null,
    confirmLabel: String? = null,
): T? {
    val result = awaitConfirmation(
        confirmationRouteFactory = confirmationRouteFactory,
        args = ConfirmationRoute.Args(
            icon = icon,
            title = title,
            message = message,
            confirmLabel = confirmLabel,
            items = listOf(item),
        ),
    ) as? ConfirmationResult.Confirm
    return result?.data?.get(item.key) as? T
}
