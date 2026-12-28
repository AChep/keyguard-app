package com.artemchep.keyguard.feature.nativeaccount.body

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.fail

/**
 * Format 1's names only ever grow (a member or an enum renamed in code keeps its written
 * name): [FormatNames.V1] is checked against the copy of it in the test resources. A name, a
 * default or a shape that the copy has and V1 lost or changed fails; one that V1 gained asks
 * for the copy to be brought up to date.
 */
class FormatNamesAppendOnlyTest {
    @Test
    fun `format 1 keeps every name it had`() {
        val rendered = render(FormatNames.V1)
        val copy = javaClass.getResource(COPY)?.readText()?.let(Json::parseToJsonElement)
        val lost = mutableListOf<String>()
        val gained = mutableListOf<String>()
        if (copy != null) {
            lostFrom(copy, rendered, "", lost)
            lostFrom(rendered, copy, "", gained)
            if (lost.isEmpty() && gained.isEmpty()) return
        }

        val written = File(WRITTEN).apply {
            parentFile.mkdirs()
            writeText(pretty.encodeToString(JsonElement.serializer(), rendered) + "\n")
        }
        val update = "copy ${written.absolutePath} over src/desktopTest/resources$COPY of this module."
        when {
            copy == null -> fail("The copy of format 1's names is missing: $update")

            lost.isNotEmpty() -> fail(
                "Format 1 lost or changed what it wrote: ${lost.joinToString()}. Format 1 only grows: put them back.",
            )

            else -> fail("Format 1 gained ${gained.joinToString()}, which it may: $update")
        }
    }

    private companion object {
        const val COPY = "/format-names-v1.json"
        const val WRITTEN = "build/format-names/format-names-v1.json"
        val pretty = Json { prettyPrint = true }
    }
}

/**
 * Adds to [lost] the place of everything of [old] that [new] does not have as it is: a member
 * of an object, an element of an array, which is a set of names, or another value.
 */
private fun lostFrom(
    old: JsonElement,
    new: JsonElement,
    at: String,
    lost: MutableList<String>,
) {
    when {
        old is JsonObject && new is JsonObject -> old.forEach { (name, value) ->
            val there = new[name]
            if (there == null) lost += "$at/$name" else lostFrom(value, there, "$at/$name", lost)
        }

        old is JsonArray && new is JsonArray -> old.filter { it !in new }.forEach { lost += "$at[$it]" }

        old != new -> lost += at
    }
}

/** [names] as JSON, every map in its order. */
private fun render(names: FormatNames): JsonElement = JsonObject(
    mapOf(
        "version" to JsonPrimitive(names.version),
        "item" to render(names.item),
        "view" to render(names.view),
        "folder" to render(names.folder),
        "account" to render(names.account),
    ),
)

private fun render(names: BodyNames): JsonElement = JsonObject(
    mapOf(
        "shape" to render(names.shape),
        "split" to strings(names.split),
        "naming" to JsonObject(
            names.naming.mapValues { (_, naming) ->
                JsonObject(mapOf("ids" to JsonPrimitive(naming.ids.name), "member" to JsonPrimitive(naming.member)))
            },
        ),
        "kinds" to JsonObject(names.kinds.mapValues { (_, member) -> JsonPrimitive(member) }),
        "leftOut" to JsonObject(names.leftOut.mapValues { (_, members) -> strings(members) }),
    ),
)

/**
 * A shape as an object of one member that names its kind, or the kind's name. A member's
 * default is its JSON text, so that a default of `null` and no default differ.
 */
private fun render(shape: Shape): JsonElement = when (shape) {
    is Shape.Object -> JsonObject(
        mapOf(
            "object" to JsonObject(
                shape.members.mapValues { (_, member) ->
                    JsonObject(
                        mapOf(
                            "shape" to render(member.shape),
                            "required" to JsonPrimitive(member.required),
                            "nullable" to JsonPrimitive(member.nullable),
                            "default" to (member.default?.let { JsonPrimitive(it.toString()) } ?: JsonNull),
                        ),
                    )
                },
            ),
        ),
    )

    is Shape.Enum -> JsonObject(mapOf("enum" to strings(shape.values)))

    is Shape.List -> JsonObject(
        mapOf(
            "list" to JsonObject(
                mapOf("element" to render(shape.element), "key" to (shape.key?.let(::JsonPrimitive) ?: JsonNull)),
            ),
        ),
    )

    Shape.Text -> JsonPrimitive("text")

    Shape.Number -> JsonPrimitive("number")

    Shape.Bool -> JsonPrimitive("bool")

    Shape.Time -> JsonPrimitive("time")

    Shape.Opaque -> JsonPrimitive("opaque")
}

private fun strings(values: Collection<String>) = JsonArray(values.map(::JsonPrimitive))
