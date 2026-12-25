@file:Suppress("ReturnCount") // A row is not made from the first part that does not read.

package com.artemchep.keyguard.provider.nativeaccount.rows

import com.artemchep.keyguard.common.model.icon.IconPng
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.auth.nativeaccount.shortId
import com.artemchep.keyguard.feature.nativeaccount.body.Bodies
import com.artemchep.keyguard.feature.nativeaccount.body.BodyLayout
import com.artemchep.keyguard.feature.nativeaccount.body.FormatNames
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.body.PathKind
import com.artemchep.keyguard.feature.nativeaccount.body.parseJson
import com.artemchep.keyguard.feature.nativeaccount.codec.PayloadValue
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass
import kotlin.time.Instant

/**
 * Reads a value strictly: an enum name or a shape this build does not know fails, where the
 * app's lenient reading would put a default in its place. A member the model does not have
 * is left out of the row and stays in the account. An attachment is only ever a stored one:
 * a native row holds no file that waits.
 */
@OptIn(ExperimentalSerializationApi::class)
internal val NativeStrictJson: Json = Json {
    // An exception never quotes the input, which may be a secret.
    exceptionsWithDebugInfo = false
    ignoreUnknownKeys = true
    coerceInputValues = false
    isLenient = false
    explicitNulls = false
    serializersModule = SerializersModule {
        polymorphic(BitwardenCipher.Attachment::class) {
            subclass(BitwardenCipher.Attachment.Remote::class)
        }
    }
}

/** What the person's view of an item shows. */
internal class NativeView(
    val favorite: Boolean,
    val folderId: String?,
    val ignoredAlerts: Map<BitwardenCipher.IgnoreAlertType, BitwardenCipher.IgnoreAlertData>,
)

/**
 * A row from the values that show and back: the body the
 * protocol module makes of them, decoded strictly into the stored form, and what is local.
 * Nothing here prints a value.
 */
internal class NativeRowMapping(ids: ItemIds) {
    private val itemLayout = BodyLayout.collectionItem(FormatNames.V1)
    private val items = Bodies(itemLayout, ids)
    private val views = Bodies(BodyLayout.view(FormatNames.V1), ids)
    private val folders = Bodies(BodyLayout.folder(FormatNames.V1), ids)

    /**
     * The `cipher` row of [item] of [collection], from the [values] that show at its parts,
     * the [view] values of the person's view of it, and what is local; null while `/type` is
     * not received or cannot be read. A value this build cannot read is left out, as one not
     * received, and takes nothing else with it. A part that is not received is absent, but
     * `/reprompt`, which asks for the password, and `favorite`, which says no.
     * [withLocalFields] restores matching local data before writing. An attachment and a
     * passkey are read in the form they are signed in, and one in any other form is a value
     * this build cannot read.
     */
    @Suppress("LongParameterList") // What a row is put together from.
    fun cipher(
        accountId: String,
        /** The account's `organization` row, a shareable account's; null for a private one. */
        organizationId: String?,
        collection: Id,
        item: Id,
        values: List<PayloadValue>,
        view: List<PayloadValue>,
        folderShows: (String) -> Boolean,
        revisionDate: Instant,
    ): BitwardenCipher? {
        val cipherId = ItemIds.text(item)
        val cipher = decodeCipher(accountId, collection, item, values, revisionDate) ?: return null
        val shown = view(view, collection, item, folderShows)
        return cipher.copy(
            accountId = accountId,
            cipherId = cipherId,
            folderId = shown.folderId,
            organizationId = organizationId,
            collectionIds = setOf(collection.toString()),
            revisionDate = revisionDate,
            service = BitwardenService(
                remote = BitwardenService.Remote(
                    id = cipherId,
                    revisionDate = revisionDate,
                    deletedDate = cipher.deletedDate,
                ),
                version = BitwardenService.VERSION,
            ),
            remoteEntity = null,
            iconImage = cipher.iconImage?.takeIf { image ->
                image.reference == null && (image.png == null || IconPng.isValid(image.png))
            },
            keyBase64 = null,
            sourceData = null,
            favorite = shown.favorite,
            ignoredAlerts = shown.ignoredAlerts,
            login = cipher.login?.copy(passwordStrength = null),
            gpgKey = cipher.gpgKey?.copy(metadata = null),
        )
    }

    /** The same strict decode for a row and for an ownership check with only its required type. */
    fun decodeCipher(
        accountId: String,
        collection: Id,
        item: Id,
        values: List<PayloadValue>,
        revisionDate: Instant,
    ): BitwardenCipher? {
        val base = mapOf(
            "accountId" to JsonPrimitive(accountId),
            "cipherId" to JsonPrimitive(ItemIds.text(item)),
            "revisionDate" to encode(Instant.serializer(), revisionDate),
            "service" to JsonObject(emptyMap()),
            "favorite" to JsonPrimitive(false),
            "reprompt" to encode(BitwardenCipher.RepromptType.serializer(), BitwardenCipher.RepromptType.Password),
        )
        val modelValues = modelValues(values)
        return decodeStrictly(BitwardenCipher.serializer(), base, modelValues, items, collection, item, TYPE)
    }

    /**
     * [values] with each element of a list whose form the format owns in the model's form
     * ([NativeWireElements]); one that does not read in it is left out, as one not received.
     */
    private fun modelValues(values: List<PayloadValue>): List<PayloadValue> = values.mapNotNull { value ->
        val list = (itemLayout.classify(value.path) as? PathKind.Element)?.list?.pointer
        if (list == null || list !in NativeWireElements.lists) return@mapNotNull value
        parseJson(value.value)
            ?.let { NativeWireElements.toModel(list, it) }
            ?.let { model -> PayloadValue(value.path, NativeStrictJson.encodeToString(JsonObject.serializer(), model)) }
    }

    /**
     * The person's view of an item from the [values] that show at its parts. `favorite` that
     * is not received, or cannot be read, says no. A `folderId` is used only when
     * [folderShows] confirms that the folder is visible in this account.
     */
    private fun view(
        values: List<PayloadValue>,
        collection: Id,
        item: Id,
        folderShows: (String) -> Boolean,
    ): NativeView {
        val body = views.shown(values, collection, item)
        val alertSerializer = MapSerializer(
            BitwardenCipher.IgnoreAlertType.serializer(),
            BitwardenCipher.IgnoreAlertData.serializer(),
        )
        val alerts = (body[IGNORED_ALERTS] as? JsonObject).orEmpty()
            .mapNotNull { (type, data) ->
                decodeOrNull(alertSerializer, JsonObject(mapOf(type to data)))?.entries?.singleOrNull()
            }
            .associate { it.key to it.value }
        return NativeView(
            favorite = body[FAVORITE]?.let { decodeOrNull(Boolean.serializer(), it) } ?: false,
            folderId = body[FOLDER_ID]?.let { decodeOrNull(String.serializer(), it) }?.takeIf(folderShows),
            ignoredAlerts = alerts,
        )
    }

    /**
     * The `folder` row of the folder [item] of [person]'s private part, from the [values]
     * that show; null while its `/name` does not show, or cannot be read.
     */
    fun folder(
        accountId: String,
        person: Id,
        item: Id,
        values: List<PayloadValue>,
        revisionDate: Instant,
    ): BitwardenFolder? {
        val folderId = ItemIds.text(item)
        val base = mapOf(
            "accountId" to JsonPrimitive(accountId),
            "folderId" to JsonPrimitive(folderId),
            "revisionDate" to encode(Instant.serializer(), revisionDate),
            "service" to JsonObject(emptyMap()),
        )
        val folder = decodeStrictly(BitwardenFolder.serializer(), base, values, folders, person, item, NAME)
            ?: return null
        return folder.copy(
            accountId = accountId,
            folderId = folderId,
            revisionDate = revisionDate,
            service = BitwardenService(
                remote = BitwardenService.Remote(id = folderId, revisionDate = revisionDate, deletedDate = null),
                version = BitwardenService.VERSION,
            ),
        )
    }

    /** A value that holds text, such as a collection's `/name`; null where it holds none. */
    fun text(value: String): String? = try {
        NativeStrictJson.decodeFromString(String.serializer(), value)
    } catch (_: IllegalArgumentException) {
        null
    }

    /**
     * The `name` of the `collection` row of [collection]: its [name] part. Where that is
     * empty or not received, the collection's short id in a [shareable] account; empty in a
     * private one, whose one collection is hidden.
     */
    fun collectionName(
        collection: Id,
        name: String?,
        shareable: Boolean,
    ): String = when {
        !name.isNullOrEmpty() -> name
        shareable -> shortId(collection)
        else -> ""
    }

    /**
     * The value [serializer] reads of the body made from [values] over [base], strictly; null
     * where the part [first] does not read on its own. Where the whole body does not read,
     * each other value is taken in path order only where the body still reads with it: a
     * value this build cannot read shows as not received, and does not take the rest with it.
     */
    @Suppress("LongParameterList") // The body's values, how they are placed, and what is local.
    private fun <T> decodeStrictly(
        serializer: KSerializer<T>,
        base: Map<String, JsonElement>,
        values: List<PayloadValue>,
        bodies: Bodies,
        collection: Id,
        item: Id,
        first: String,
    ): T? {
        fun attempt(subset: List<PayloadValue>): T? =
            decodeOrNull(serializer, JsonObject(base + bodies.shown(subset, collection, item)))

        val firstValue = values.firstOrNull { it.path == first } ?: return null
        if (values.size == 1) return attempt(values)
        attempt(listOf(firstValue)) ?: return null
        attempt(values)?.let { return it }
        val accepted = mutableListOf(firstValue)
        values
            .filter { it.path != first }
            .sortedBy { it.path }
            .forEach { value -> if (attempt(accepted + value) != null) accepted += value }
        return attempt(accepted)
    }

    private fun <T> encode(
        serializer: KSerializer<T>,
        value: T,
    ): JsonElement = NativeStrictJson.encodeToJsonElement(serializer, value)

    private companion object {
        const val TYPE = "/type"
        const val NAME = "/name"
        const val FAVORITE = "favorite"
        const val FOLDER_ID = "folderId"
        const val IGNORED_ALERTS = "ignoredAlerts"
    }
}

/** [element] read strictly by [serializer]; null where it does not read. */
internal fun <T> decodeOrNull(
    serializer: KSerializer<T>,
    element: JsonElement,
): T? = try {
    NativeStrictJson.decodeFromJsonElement(serializer, element)
} catch (_: IllegalArgumentException) {
    // A SerializationException is one: the value is not what the model reads there.
    null
}

/** A local result survives only when its inputs still match the projected row. */
internal fun BitwardenCipher.withLocalFields(previous: BitwardenCipher): BitwardenCipher {
    val strength = login?.let { keptStrength(previous.login, it) }
    val metadata = gpgKey?.let { keptMetadata(previous.gpgKey, it) }
    if (strength == null && metadata == null) return this
    return copy(
        login = login?.copy(passwordStrength = strength),
        gpgKey = gpgKey?.copy(metadata = metadata),
    )
}

/**
 * The password's strength of [previous] where it was worked out from the same password as
 * [login] has: otherwise none, and the device works it out again.
 */
private fun keptStrength(
    previous: BitwardenCipher.Login?,
    login: BitwardenCipher.Login,
): BitwardenCipher.Login.PasswordStrength? = previous?.passwordStrength?.takeIf { strength ->
    login.password != null && previous.password == login.password && strength.password == login.password
}

/** The metadata of [previous] where it was worked out from the same key as [gpgKey] has. */
private fun keptMetadata(
    previous: BitwardenCipher.GpgKey?,
    gpgKey: BitwardenCipher.GpgKey,
) = previous?.metadata?.takeIf { previous.copy(metadata = null) == gpgKey.copy(metadata = null) }
