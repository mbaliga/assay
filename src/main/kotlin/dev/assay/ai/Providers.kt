package dev.assay.ai

import dev.assay.Json
import dev.assay.JsonValue
import dev.assay.requireArray
import dev.assay.requireObject
import dev.assay.string
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** Shared HTTP plumbing. The key is only ever sent to [base]'s own host; redirects are never followed. */
abstract class HttpProvider(baseUrl: String, protected val apiKey: String?) {
    protected val base: URI = URI(baseUrl.trimEnd('/')).also { uri ->
        val loopback = uri.host == "127.0.0.1" || uri.host == "localhost"
        require(uri.scheme == "https" || (uri.scheme == "http" && loopback)) { "model endpoint must use https" }
        require(uri.host != null && uri.userInfo == null) { "model endpoint is malformed" }
    }

    private val client: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(Duration.ofSeconds(15))
        .build()

    protected fun post(path: String, headers: Map<String, String>, body: String): String {
        val target = URI(base.toString() + path)
        check(target.host == base.host && target.port == base.port) { "request would leave the provider's host" }
        val request = HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(120))
            .header("Content-Type", "application/json")
            .also { builder -> headers.forEach { (k, v) -> builder.header(k, v) } }
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()
        val response = try {
            client.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (e: java.io.IOException) {
            throw AiException("The model endpoint could not be reached: ${e::class.java.simpleName}")
        }
        if (response.statusCode() !in 200..299) {
            // The body can echo the request, so never include it: the status is enough.
            throw AiException("The model endpoint answered HTTP ${response.statusCode()}")
        }
        if (response.body().length > MAX_RESPONSE) throw AiException("The model response was larger than 1 MB")
        return response.body()
    }

    private companion object {
        const val MAX_RESPONSE = 1_048_576
    }
}

/** OpenAI-compatible chat completions: ASOM, OpenAI, DeepSeek, Grok, Gemini's compatible endpoint. */
class OpenAiCompatProvider(
    baseUrl: String,
    apiKey: String?,
    model: String,
    kind: ProviderKind,
    providerId: String,
) : HttpProvider(baseUrl, apiKey), ModelProvider {
    override val provenance = Provenance(kind, providerId, model)

    override fun complete(system: String, user: String, maxTokens: Int): Completion {
        val body = Json.stringify(
            Json.obj(
                "model" to Json.str(provenance.model),
                "temperature" to Json.num(0),
                "max_tokens" to Json.num(maxTokens),
                "messages" to Json.arr(
                    listOf(
                        Json.obj("role" to Json.str("system"), "content" to Json.str(system)),
                        Json.obj("role" to Json.str("user"), "content" to Json.str(user)),
                    ),
                ),
            ),
        )
        val headers = apiKey?.let { mapOf("Authorization" to "Bearer $it") }.orEmpty()
        val text = try {
            val root = Json.parse(post("/chat/completions", headers, body)).requireObject()
            val first = root.required("choices").requireArray("$.choices").values.firstOrNull()
                ?: throw AiException("The model returned no choices")
            first.requireObject("$.choices[0]").required("message").requireObject("$.message").string("content")
        } catch (e: AiException) {
            throw e
        } catch (e: Exception) {
            throw AiException("The model response was not in the expected shape")
        }
        return Completion(text, provenance)
    }

    private fun JsonValue.Obj.required(name: String): JsonValue = values[name] ?: throw AiException("missing $name")
}

/** Anthropic Messages API. */
class AnthropicProvider(apiKey: String, model: String, baseUrl: String = "https://api.anthropic.com") :
    HttpProvider(baseUrl, apiKey), ModelProvider {
    override val provenance = Provenance(ProviderKind.CLOUD, "anthropic", model)

    override fun complete(system: String, user: String, maxTokens: Int): Completion {
        val body = Json.stringify(
            Json.obj(
                "model" to Json.str(provenance.model),
                "max_tokens" to Json.num(maxTokens),
                "system" to Json.str(system),
                "messages" to Json.arr(listOf(Json.obj("role" to Json.str("user"), "content" to Json.str(user)))),
            ),
        )
        val text = try {
            val root = Json.parse(post("/v1/messages", mapOf("x-api-key" to requireNotNull(apiKey), "anthropic-version" to "2023-06-01"), body)).requireObject()
            val blocks = (root.values["content"] ?: throw AiException("missing content")).requireArray("$.content").values
            blocks.map { it.requireObject("$.content[]") }.firstOrNull { it.values["type"]?.let { t -> (t as? JsonValue.Str)?.value } == "text" }
                ?.string("text") ?: throw AiException("The model returned no text")
        } catch (e: AiException) {
            throw e
        } catch (e: Exception) {
            throw AiException("The model response was not in the expected shape")
        }
        return Completion(text, provenance)
    }
}

/**
 * Deterministic stand-in for CI and tests. It is labelled FAKE everywhere it appears, so its output can
 * never be mistaken for a model's.
 */
class FakeProvider : ModelProvider {
    override val provenance = Provenance(ProviderKind.FAKE, "fake", "assay-fake-1")

    override fun complete(system: String, user: String, maxTokens: Int): Completion {
        val text = when {
            "TASK: triage" in user -> """{"exploitability":"UNKNOWN","agrees":true,"note":"Fake provider: no real assessment was made."}"""
            "TASK: patch" in user -> "```diff\n--- a/README.md\n+++ b/README.md\n@@ -1 +1,2 @@\n+# fake patch\n x\n```\nFake provider rationale."
            "TASK: test" in user -> fakeTest(user)
            else -> "Fake provider explanation: this text was generated by a deterministic test provider, not a model."
        }
        return Completion(text, provenance)
    }

    /**
     * A structurally valid test that passes only once the fake patch (which adds a line to README.md) is
     * applied, so the whole proving pipeline can run on CI without a real model. It proves nothing about
     * any real finding.
     */
    private fun fakeTest(user: String): String {
        val cls = Regex("named exactly `([A-Za-z0-9]+)`").find(user)?.groupValues?.get(1)
        return when {
            "python" in user && cls == null ->
                "```python\ndef test_fake_patch_applied():\n    assert \"fake patch\" in open(\"README.md\").read()\n```"
            cls != null ->
                "```kotlin\npackage assayproving\n\nimport org.junit.Assert.assertTrue\nimport org.junit.Test\n\nclass $cls {\n" +
                    "    @Test\n    fun fakePatchApplied() {\n        assertTrue(java.io.File(\"README.md\").readText().contains(\"fake patch\"))\n    }\n}\n```"
            else -> "```kotlin\n// fake proving test\n```"
        }
    }
}
