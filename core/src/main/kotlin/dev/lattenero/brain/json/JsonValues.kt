package dev.lattenero.brain.json

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Total parsers at the untrusted JSON boundary. No caller casts or asks a
 * runtime type: a shape that does not decode is an absent value.
 */
object JsonValues {
    private val json = Json { ignoreUnknownKeys = true }

    /** Parses untrusted JSON text once; malformed text stays a value-level failure. */
    fun parse(text: String): Result<JsonElement> =
        runCatching { json.parseToJsonElement(text) }

    /** Parses untrusted JSON text once; malformed text is an absent value. */
    fun parseOrNull(text: String): JsonElement? = parse(text).getOrNull()

    /** Decodes a typed value from untrusted JSON text; a decode failure stays a value. */
    fun <T> decode(text: String, serializer: KSerializer<T>, strict: Boolean = false): Result<T> =
        runCatching { (if (strict) Json else json).decodeFromString(serializer, text) }

    fun objectOrNull(element: JsonElement?): JsonObject? =
        element?.let { runCatching { it.jsonObject }.getOrNull() }

    fun arrayOrNull(element: JsonElement?): JsonArray? =
        element?.let { runCatching { it.jsonArray }.getOrNull() }

    fun primitiveOrNull(element: JsonElement?): JsonPrimitive? =
        element?.let { runCatching { it.jsonPrimitive }.getOrNull() }

    fun stringOrNull(element: JsonElement?): String? =
        element?.let { runCatching { json.decodeFromJsonElement(String.serializer(), it) }.getOrNull() }

    fun intOrNull(element: JsonElement?): Int? =
        element?.let { runCatching { json.decodeFromJsonElement(Int.serializer(), it) }.getOrNull() }

    fun doubleOrNull(element: JsonElement?): Double? =
        element?.let { runCatching { json.decodeFromJsonElement(Double.serializer(), it) }.getOrNull() }

    fun booleanOrNull(element: JsonElement?): Boolean? =
        element?.let { runCatching { json.decodeFromJsonElement(Boolean.serializer(), it) }.getOrNull() }

    /** Scalar text for a field whose domain permits string or numeric JSON. */
    fun contentOrNull(element: JsonElement?): String? = primitiveOrNull(element)?.contentOrNull
}

/** Named-field readers composed over [JsonValues]. */
object JsonFields {
    fun objectField(element: JsonElement?, key: String): JsonElement? = JsonValues.objectOrNull(element)?.get(key)

    fun fieldArrayOrNull(element: JsonElement?, key: String): JsonArray? =
        JsonValues.arrayOrNull(objectField(element, key))

    fun fieldStringOrNull(element: JsonElement?, key: String): String? =
        JsonValues.stringOrNull(objectField(element, key))

    fun fieldContentOrNull(element: JsonElement?, key: String): String? =
        JsonValues.contentOrNull(objectField(element, key))

    fun fieldIntOrNull(element: JsonElement?, key: String): Int? =
        JsonValues.intOrNull(objectField(element, key))

    fun fieldDoubleOrNull(element: JsonElement?, key: String): Double? =
        JsonValues.doubleOrNull(objectField(element, key))

    fun fieldBooleanOrNull(element: JsonElement?, key: String): Boolean? =
        JsonValues.booleanOrNull(objectField(element, key))
}
