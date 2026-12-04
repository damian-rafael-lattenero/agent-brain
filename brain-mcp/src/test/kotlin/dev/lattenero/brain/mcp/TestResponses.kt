package dev.lattenero.brain.mcp

import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** One valid AnswerResponse for the protocol fixtures: grounded text and its owning citation. */
internal fun groundedAnswerResponse(query: String): String {
    val citation = buildJsonObject {
        put("uri", "/fp-kb/notes/problem-shapes.md")
        put("title", "problem-shapes.md")
        put("heading", "problem-shapes.md > A value that may be absent")
        put("ordinal", 0)
        put("score", 0.03)
    }
    val hit = buildJsonObject {
        put("chunkId", 1)
        put("docId", 1)
        citation.forEach { (name, value) -> put(name, value) }
        put("content", "Maybe / Option models absence as a value.")
        put("vectorRank", 1)
        put("similarity", 0.8)
    }
    return buildJsonObject {
        put("query", query)
        putJsonObject("outcome") {
            put("type", "grounded")
            put("answer", "Use Maybe / Option when a value may be absent.")
            put("citations", buildJsonArray { add(citation) })
        }
        put("hits", buildJsonArray { add(hit) })
        put("embedModel", "fake-embed")
        put("chatModel", "fake-chat")
    }.toString()
}
