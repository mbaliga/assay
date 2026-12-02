package dev.assay.ai

import dev.assay.Json
import dev.assay.JsonValue
import dev.assay.stringOrNull
import dev.assay.value
import java.net.URI
import java.net.http.HttpClient

/** Anthropic Messages API provider (`/v1/messages`). Always CLOUD provenance. */
class AnthropicProvider(
    private val apiKey: String,
    model: String,
    baseUrl: String = "https://api.anthropic.com",
    private val client: HttpClient = AiHttp.defaultClient(),
    private val maxResponseBytes: Int = AiHttp.DEFAULT_MAX_RESPONSE_BYTES,
) : ModelProvider {
    private val base: URI = AiHttp.validateBaseUrl(baseUrl)

    init {
        if (apiKey.isBlank()) throw AiException("anthropic API key is missing", AiException.Kind.NOT_CONFIGURED)
        AiHttp.requireSafeKey(apiKey)
    }

    /** Host the key is pinned to. */
    val configuredHost: String get() = base.host

    override val provenance = AiProvenance(ProvenanceKind.CLOUD, "anthropic", model)

    override fun complete(system: String, user: String, params: CompletionParams): Completion {
        val body = Json.stringify(
            Json.obj(
                "model" to Json.str(provenance.model),
                "max_tokens" to Json.num(params.maxTokens),
                "temperature" to Json.num(params.temperature),
                "system" to Json.str(system),
                "messages" to Json.arr(listOf(Json.obj("role" to Json.str("user"), "content" to Json.str(user)))),
            ),
        )
        val text = AiHttp.send(
            client, base, "/v1/messages",
            mapOf("x-api-key" to apiKey, "anthropic-version" to "2023-06-01"),
            body, params.timeoutSeconds, maxResponseBytes, apiKey, "anthropic",
        )
        val root = AiHttp.parseObject(text, "anthropic")
        val content = root.value("content") as? JsonValue.Arr
        val joined = content?.values.orEmpty()
            .mapNotNull { it as? JsonValue.Obj }
            .filter { it.value("type")?.stringOrNull() == "text" }
            .mapNotNull { (it.value("text") as? JsonValue.Str)?.value }
            .joinToString("")
        return Completion(AiHttp.nonEmpty(joined, "anthropic"), provenance)
    }

    override fun toString(): String = "AnthropicProvider(${provenance.model}, host=${base.host})"
}
