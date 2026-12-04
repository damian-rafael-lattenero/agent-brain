package dev.lattenero.brain.mcp

import dev.lattenero.brain.rag.AnswerRequest
import dev.lattenero.brain.rag.QueryRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** rag_query's request, including the additive, default-off multi-hop flag. */
internal suspend fun ragQueryCall(http: HttpBrainClient, args: JsonObject?): String {
    val k = BrainTools.intArg(args, "k", QueryRequest(query = "").k, 50)
    val iterate = (args?.get("iterate") as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: false
    return http.post(
        "/rag/query",
        Json.encodeToString(
            QueryRequest.serializer(),
            QueryRequest(BrainTools.stringArg(args, "query"), k, iterate = iterate),
        ),
    ).second
}

/** rag_answer's request: the same query/k boundary, with no retrieval-only flags. */
internal suspend fun ragAnswerCall(http: HttpBrainClient, args: JsonObject?): String {
    val k = BrainTools.intArg(args, "k", AnswerRequest(query = "").k, 50)
    val request = AnswerRequest(BrainTools.stringArg(args, "query"), k)
    return http.post("/rag/answer", Json.encodeToString(AnswerRequest.serializer(), request)).second
}
