package dev.lattenero.brain.embeddings

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.post
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kap.CircuitBreakerOpenException
import kap.Kap
import kap.KapTimeoutException
import kap.evalGraph
import kap.recoverWith
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import java.io.IOException
import java.util.Locale

/** How much of an error body a provider message previews. */
const val PROVIDER_ERROR_TAIL = 200

private const val LOGGER_NAME = "dev.lattenero.brain.embeddings.ProviderHttp"
private const val HTTP_TOO_MANY_REQUESTS = 429
private const val HTTP_SERVER_ERROR = 500
private const val TRANSPORT_TIMED_OUT_LINE = "%s timed out at %s"
private const val TRANSPORT_UNREACHABLE_LINE = "%s unreachable at %s (%s)"
private const val TRANSPORT_FAILURE_LOG = "{}: transport failure before provider answer ({})"
private const val PROVIDER_HTTP_ERROR_LINE = "%s %s -> HTTP %d: %s"
private const val TRANSIENT_FAILURE_LOG = "{}: transient provider failure, left to the caller ({})"

private val log = LoggerFactory.getLogger(LOGGER_NAME)

/**
 * The provider failure classifier at the one edge that owns Ktor's transport
 * types: the typed catch ladder is the boundary parse (the type-inspection
 * gate forbids `is`/`as` over the foreign Throwable hierarchy); cancellation
 * always propagates and [ProviderFailure.Unexpected] holds the base case.
 */
@Suppress("TooGenericExceptionCaught")
fun classifyProviderFailure(error: Throwable): ProviderFailure = try {
    throw error
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (e: KapTimeoutException) {
    ProviderFailure.TimedOut(e)
} catch (e: HttpRequestTimeoutException) {
    ProviderFailure.TimedOut(e)
} catch (e: IOException) {
    ProviderFailure.Transport(e)
} catch (e: CircuitBreakerOpenException) {
    ProviderFailure.BreakerOpen(e)
} catch (e: ProviderException) {
    ProviderFailure.Delegate(e)
} catch (e: Throwable) {
    ProviderFailure.Unexpected(e)
}

/**
 * Overloaded or failing server-side: the same request may succeed on a LATER
 * attempt. No timer lives here (owner law 2026-12-08: waits are event-bound) —
 * the flag rides the exception and the caller decides: the eval re-grades the
 * case after the rest of the suite (spacing = work, not sleep), a live query
 * fails fast and its caller retries.
 */
private fun HttpStatusCode.isTransient(): Boolean = value == HTTP_TOO_MANY_REQUESTS || value >= HTTP_SERVER_ERROR

private fun providerHttpError(label: String, url: String, status: HttpStatusCode, tail: String): String =
    PROVIDER_HTTP_ERROR_LINE.format(Locale.ROOT, label, url, status.value, tail)

/**
 * The ONE provider HTTP translation (reuse-first: it replaced four copies
 * across the chat and embedding providers). Transport failures become
 * [ProviderUnavailable] named by [transportLabel]; a non-OK status becomes
 * the exception [onError] builds from the url, the status and the body
 * preview — providers overlay their special wording (the ollama 404 "not
 * pulled" hint, the Z.ai 401/403 "rejected the key", see [ollamaErrors] and
 * [openAiErrors]) and fall back to the generic message otherwise. The error
 * body is read only on failure and previewed to [PROVIDER_ERROR_TAIL] chars.
 * A transient failure is logged once, at the moment it is raised: the caller
 * owns the retry decision.
 */
suspend fun postForProvider(
    client: HttpClient,
    url: String,
    transportLabel: String,
    onError: (url: String, status: HttpStatusCode, tail: String) -> ProviderException,
    request: HttpRequestBuilder.() -> Unit,
): HttpResponse {
    val response = postOrUnavailable(client, url, transportLabel, request)
    val status = response.status
    if (status == HttpStatusCode.OK) return response
    val tail = response.bodyAsText().take(PROVIDER_ERROR_TAIL)
    val failure = onError(url, status, tail)
    if (failure.transient) {
        log.warn(TRANSIENT_FAILURE_LOG, transportLabel, failure.message)
    }
    throw failure
}

/** The transport edge: connection refused and timeouts become [ProviderUnavailable], never raw socket errors. */
private suspend fun postOrUnavailable(
    client: HttpClient,
    url: String,
    transportLabel: String,
    request: HttpRequestBuilder.() -> Unit,
): HttpResponse =
    Kap {
        client.post(url) {
            contentType(ContentType.Application.Json)
            request()
        }
    }
        .recoverWith { error ->
            val failure = classifyProviderFailure(error)
            log.warn(TRANSPORT_FAILURE_LOG, transportLabel, failure.reason)
            Kap.failed(
                failure.fold(
                    timedOut = {
                        ProviderUnavailable(
                            TRANSPORT_TIMED_OUT_LINE.format(Locale.ROOT, transportLabel, url),
                            it.cause,
                        )
                    },
                    transport = {
                        ProviderUnavailable(
                            TRANSPORT_UNREACHABLE_LINE.format(Locale.ROOT, transportLabel, url, it.cause.message),
                            it.cause,
                        )
                    },
                    breakerOpen = { it.cause },
                    delegate = { it.cause },
                    unexpected = { it.cause },
                ),
            )
        }
        .evalGraph()

/**
 * The ollama error translation (message-compatible with the four copies it
 * replaced): 404 means the model is not pulled; every other status the
 * generic "<label> <url> -> HTTP <n>" message.
 */
fun ollamaErrors(
    model: String,
    wrap: (String, Boolean) -> ProviderException,
): (String, HttpStatusCode, String) -> ProviderException =
    { url, status, tail ->
        val message = when (status) {
            HttpStatusCode.NotFound -> "ollama model '$model' is not pulled (ollama pull $model): $tail"
            else -> providerHttpError("ollama", url, status, tail)
        }
        wrap(message, status.isTransient())
    }

/** The OpenAI-compatible error translation: 401/403 name the rejected key; every other status the generic message. */
fun openAiErrors(
    wrap: (String, Boolean) -> ProviderException,
): (String, HttpStatusCode, String) -> ProviderException =
    { url, status, tail ->
        val message = when (status) {
            HttpStatusCode.Unauthorized, HttpStatusCode.Forbidden ->
                "the OpenAI-compatible provider rejected the key (HTTP ${status.value}): $tail"
            else -> providerHttpError("the OpenAI-compatible provider", url, status, tail)
        }
        wrap(message, status.isTransient())
    }
