package com.artemchep.keyguard.feature.nativeaccount.body

import com.artemchep.keyguard.feature.nativeaccount.codec.CodecFixture
import com.artemchep.keyguard.feature.nativeaccount.codec.PayloadValue
import com.artemchep.keyguard.feature.nativeaccount.codec.id
import com.artemchep.keyguard.feature.nativeaccount.codec.itemId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** A collection item's bodies with the fake cryptography. */
class BodyFixture {
    val codec = CodecFixture()
    val ids = ItemIds(codec.primitives)
    val layout = BodyLayout.collectionItem(FormatNames.V1)
    val bodies = Bodies(layout, ids)
    val collection = id(4)
    val item = itemId(6)

    fun tag(name: String): String = ids.tag(collection, item, name)

    fun shown(vararg values: Pair<String, String>): JsonObject =
        bodies.shown(values.map { (path, json) -> PayloadValue(path, json) }, collection, item)
}

fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
