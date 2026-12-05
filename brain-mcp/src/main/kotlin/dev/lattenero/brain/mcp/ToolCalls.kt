package dev.lattenero.brain.mcp

import arrow.core.Either
import arrow.core.getOrElse
import dev.lattenero.brain.memory.MemorySearchRequest
import dev.lattenero.brain.memory.MemoryService
import dev.lattenero.brain.rag.AnswerRequest
import dev.lattenero.brain.rag.QueryRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

/** rag_query's request, including the additive, default-off multi-hop flag. */
internal suspend fun ragQueryCall(http: HttpBrainClient, args: JsonObject?): Either<ToolFailure, String> {
    val request: Either<ToolFailure, QueryRequest> = Either.catch {
        val k = BrainTools.intArg(args, "k", QueryRequest(query = "").k, 50)
        QueryRequest(BrainTools.stringArg(args, "query"), k, iterate = booleanFlag(args, "iterate"))
    }.mapLeft { e -> ToolFailure.Invalid(e.message ?: "invalid arguments") }
    val body = request.getOrElse { return Either.Left(it) }
    return http.post("/rag/query", Json.encodeToString(QueryRequest.serializer(), body)).map { it.second }
}

/** rag_answer's request: the same query/k boundary, with no retrieval-only flags. */
internal suspend fun ragAnswerCall(http: HttpBrainClient, args: JsonObject?): Either<ToolFailure, String> {
    val request: Either<ToolFailure, AnswerRequest> = Either.catch {
        val k = BrainTools.intArg(args, "k", AnswerRequest(query = "").k, 50)
        AnswerRequest(BrainTools.stringArg(args, "query"), k)
    }.mapLeft { e -> ToolFailure.Invalid(e.message ?: "invalid arguments") }
    val body = request.getOrElse { return Either.Left(it) }
    return http.post("/rag/answer", Json.encodeToString(AnswerRequest.serializer(), body)).map { it.second }
}

/** memory_search's request: the same validated query/k boundary as retrieval. */
internal suspend fun memorySearchCall(http: HttpBrainClient, args: JsonObject?): Either<ToolFailure, String> {
    val request: Either<ToolFailure, MemorySearchRequest> = Either.catch {
        val k = BrainTools.intArg(args, "k", MemoryService.DEFAULT_K, 50)
        MemorySearchRequest(BrainTools.stringArg(args, "query"), k)
    }.mapLeft { e -> ToolFailure.Invalid(e.message ?: "invalid arguments") }
    val body = request.getOrElse { return Either.Left(it) }
    return http.post("/memory/search", Json.encodeToString(MemorySearchRequest.serializer(), body)).map { it.second }
}

/** memory_recent's URL: optional kind, encoded once before the request leaves this boundary. */
internal suspend fun memoryRecentCall(http: HttpBrainClient, args: JsonObject?): Either<ToolFailure, String> {
    val path: Either<ToolFailure, String> = Either.catch {
        val limit = BrainTools.intArg(args, "limit", MemoryService.DEFAULT_K, 50)
        val kind = BrainTools.stringArg(args, "kind")
        val kindFilter = if (kind.isEmpty()) "" else "&kind=" + java.net.URLEncoder.encode(kind, Charsets.UTF_8)
        "/memory/recent?limit=$limit$kindFilter"
    }.mapLeft { e -> ToolFailure.Invalid(e.message ?: "invalid arguments") }
    val url = path.getOrElse { return Either.Left(it) }
    return http.get(url).map { it.second }
}

/** The optional flag stays default-off; a non-primitive or non-boolean value is default-off too. */
private fun booleanFlag(args: JsonObject?, name: String): Boolean =
    Either.catch { args?.get(name)?.jsonPrimitive?.content?.toBooleanStrictOrNull() }
        .fold({ false }, { value -> value ?: false })
