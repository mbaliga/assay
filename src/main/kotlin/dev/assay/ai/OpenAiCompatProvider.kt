package dev.assay.ai

import dev.assay.Json
import dev.assay.JsonValue
import dev.assay.Redaction
import dev.assay.stringOrNull
import dev.assay.value
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Duration

/**
 * Shared, SDK-free HTTP plumbing for the model providers: endpoint validation, key-host pinning,
 * bounded responses, and typed error mapping. No retries, no redirects, no fallback.
 */
internal object AiHttp {
    const val DEFAULT_MAX_RESPONSE_BYTES = 4 * 1024 * 1024
    private val loopbackHosts = setOf("127.0.0.1", "localhost", "[::1]", "::1")

    fun defaultClient(): HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(Duration.ofSeconds(15))
        .build()

    /** Validates [baseUrl] and returns it without a trailing slash. */
    /** A key must be sendable in a header; anything else is rejected without echoing it. */
    fun requireSafeKey(key: String?) {
        if (!key.isNullOrBlank() && !key.matches(Regex("[\\u0021-\\u007E]+"))) {
            throw AiException("the API key contains characters that cannot be sent in a header", AiException.Kind.NOT_CONFIGURED)
        }
    }

    fun validateBaseUrl(baseUrl: String): URI {
        val uri = try {
            URI.create(baseUrl.trim())
        } catch (_: IllegalArgumentException) {
            throw AiException("model base URL is not a valid URI", AiException.Kind.NOT_CONFIGURED)
        }
        val host = uri.host
            ?: throw AiException("model base URL has no host", AiException.Kind.NOT_CONFIGURED)
        if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) {
            throw AiException("model base URL must not contain userinfo, query or fragment", AiException.Kind.POLICY)
        }
        val loopback = host.lowercase() in loopbackHosts
        val scheme = uri.scheme?.lowercase()
        if (!(scheme == "https" || (scheme == "http" && loopback))) {
            throw AiException("model base URL must use https (http only for loopback hosts)", AiException.Kind.POLICY)
        }
        return URI.create(baseUrl.trim().trimEnd('/'))
    }

    fun send(
        client: HttpClient,
        base: URI,
        path: String,
        headers: Map<String, String>,
        body: String,
        timeoutSeconds: Long,
        maxBytes: Int,
        secret: String?,
        label: String,
    ): String {
        val target = URI.create(base.toString() + path)
        // The key travels only to the configured host; refuse to build a request anywhere else.
        if (!target.host.equals(base.host, ignoreCase = true) || target.scheme != base.scheme || target.port != base.port) {
            throw AiException("$label request host differs from configured host", AiException.Kind.POLICY)
        }
        val builder = HttpRequest.newBuilder(target)
            .timeout(Duration.ofSeconds(timeoutSeconds))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .header("User-Agent", "Assay/1.1.0")
        try {
            headers.forEach { (k, v) -> builder.header(k, v) }
        } catch (_: IllegalArgumentException) {
            // The JDK's message would include the rejected header value, which may be the key.
            throw AiException("$label request headers are invalid (check the API key)", AiException.Kind.NOT_CONFIGURED)
        }
        val request = builder.POST(HttpRequest.BodyPublishers.ofString(body)).build()
        try {
            val response = client.send(request, HttpResponse.BodyHandlers.ofInputStream())
            response.body().use { stream ->
                val status = response.statusCode()
                val declared = response.headers().firstValueAsLong("Content-Length")
                if (declared.isPresent && declared.asLong > maxBytes.toLong()) {
                    throw AiException("$label response exceeds size limit", AiException.Kind.INVALID_RESPONSE)
                }
                val bytes = stream.readNBytes(maxBytes + 1)
                if (bytes.size > maxBytes) {
                    throw AiException("$label response exceeds size limit", AiException.Kind.INVALID_RESPONSE)
                }
                val text = bytes.toString(Charsets.UTF_8)
                if (status !in 200..299) {
                    throw AiException(httpMessage(label, status, text, secret), AiException.Kind.HTTP)
                }
                return text
            }
        } catch (e: AiException) {
            throw e
        } catch (_: HttpTimeoutException) {
            throw AiException("$label request timed out", AiException.Kind.NETWORK)
        } catch (_: IOException) {
            throw AiException("$label connection failed", AiException.Kind.NETWORK)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw AiException("$label request interrupted", AiException.Kind.NETWORK)
        }
    }

    private fun httpMessage(label: String, status: Int, body: String, secret: String?): String {
        var detail = runCatching {
            val error = (Json.parse(body) as? JsonValue.Obj)?.value("error")
            when (error) {
                is JsonValue.Obj -> error.value("message")?.stringOrNull()
                is JsonValue.Str -> error.value
                else -> null
            }
        }.getOrNull().orEmpty()
        if (!secret.isNullOrEmpty()) detail = detail.replace(secret, "[REDACTED]")
        detail = Redaction.sanitize(detail).filterNot { it.isISOControl() }.take(300)
        return if (detail.isBlank()) "$label failed with HTTP $status" else "$label failed with HTTP $status: $detail"
    }

    fun parseObject(text: String, label: String): JsonValue.Obj =
        runCatching { Json.parse(text) as? JsonValue.Obj }.getOrNull()
            ?: throw AiException("$label returned unparsable JSON", AiException.Kind.INVALID_RESPONSE)

    fun nonEmpty(text: String?, label: String): String {
        if (text.isNullOrBlank()) throw AiException("$label returned no completion text", AiException.Kind.INVALID_RESPONSE)
        return text
    }
}

/** OpenAI-style `/chat/completions` provider: ASOM (no key), OpenAI, DeepSeek, Grok, Gemini-compat. */
class OpenAiCompatProvider(
    baseUrl: String,
    model: String,
    private val apiKey: String?,
    kind: ProvenanceKind,
    providerId: String,
    private val client: HttpClient = AiHttp.defaultClient(),
    private val maxResponseBytes: Int = AiHttp.DEFAULT_MAX_RESPONSE_BYTES,
) : ModelProvider {
    private val base: URI = AiHttp.validateBaseUrl(baseUrl)

    init {
        AiHttp.requireSafeKey(apiKey)
    }

    /** Host the key is pinned to. */
    val configuredHost: String get() = base.host

    override val provenance = AiProvenance(kind, providerId, model)

    override fun complete(system: String, user: String, params: CompletionParams): Completion {
        val body = Json.stringify(
            Json.obj(
                "model" to Json.str(provenance.model),
                "messages" to Json.arr(
                    listOf(
                        Json.obj("role" to Json.str("system"), "content" to Json.str(system)),
                        Json.obj("role" to Json.str("user"), "content" to Json.str(user)),
                    ),
                ),
                "max_tokens" to Json.num(params.maxTokens),
                "temperature" to Json.num(params.temperature),
            ),
        )
        val headers = if (apiKey.isNullOrBlank()) emptyMap() else mapOf("Authorization" to "Bearer $apiKey")
        val text = AiHttp.send(
            client, base, "/chat/completions", headers, body, params.timeoutSeconds,
            maxResponseBytes, apiKey, provenance.providerId,
        )
        val root = AiHttp.parseObject(text, provenance.providerId)
        val choices = root.value("choices") as? JsonValue.Arr
        val message = (choices?.values?.firstOrNull() as? JsonValue.Obj)?.value("message") as? JsonValue.Obj
        val content = (message?.value("content") as? JsonValue.Str)?.value
        return Completion(AiHttp.nonEmpty(content, provenance.providerId), provenance)
    }

    override fun toString(): String = "OpenAiCompatProvider(${provenance.providerId}, ${provenance.model}, host=${base.host})"
}
