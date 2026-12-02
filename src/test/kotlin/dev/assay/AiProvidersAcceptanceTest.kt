package dev.assay

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import dev.assay.ai.AiException
import dev.assay.ai.AnthropicProvider
import dev.assay.ai.CompletionParams
import dev.assay.ai.FakeProvider
import dev.assay.ai.ModelProvider
import dev.assay.ai.OpenAiCompatProvider
import dev.assay.ai.ProviderFactory
import dev.assay.ai.ProvenanceKind
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

private class Seen(val path: String, val headers: Map<String, String>, val body: String)

fun main() {
    val key = "k-TESTKEY-" + "z".repeat(24)
    val seen = CopyOnWriteArrayList<Seen>()
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    fun record(ex: HttpExchange) {
        val headers = ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.joinToString(",") }
        seen += Seen(ex.requestURI.path, headers, ex.requestBody.use { it.readAllBytes() }.toString(Charsets.UTF_8))
    }
    fun reply(ex: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray()
        ex.responseHeaders.add("Content-Type", "application/json")
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    server.createContext("/ok/chat/completions") { ex ->
        record(ex)
        reply(ex, 200, """{"choices":[{"message":{"role":"assistant","content":"hello openai"}}]}""")
    }
    server.createContext("/ok/v1/messages") { ex ->
        record(ex)
        reply(
            ex, 200,
            """{"content":[{"type":"text","text":"hello "},{"type":"tool_use","id":"x"},{"type":"text","text":"anthropic"}]}""",
        )
    }
    server.createContext("/redir/chat/completions") { ex ->
        record(ex)
        ex.responseHeaders.add("Location", "http://127.0.0.1:${server.address.port}/ok/chat/completions")
        ex.sendResponseHeaders(302, -1)
        ex.close()
    }
    server.createContext("/big/chat/completions") { ex ->
        record(ex)
        reply(ex, 200, "x".repeat(4 * 1024 * 1024 + 16))
    }
    server.createContext("/bigchunk/chat/completions") { ex ->
        record(ex)
        ex.sendResponseHeaders(200, 0)
        ex.responseBody.use { out -> repeat(5) { out.write(ByteArray(1024 * 1024) { 'x'.code.toByte() }) } }
    }
    server.createContext("/e401/chat/completions") { ex ->
        record(ex)
        reply(ex, 401, """{"error":{"message":"bad key $key ${"m".repeat(500)}"}}""")
    }
    server.createContext("/e429/chat/completions") { ex ->
        record(ex)
        reply(ex, 429, """{"error":{"message":"rate limited"}}""")
    }
    server.createContext("/e500/chat/completions") { ex ->
        record(ex)
        reply(ex, 500, "<html>internal secret page body</html>")
    }
    server.createContext("/e401/v1/messages") { ex ->
        record(ex)
        reply(ex, 401, """{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key $key"}}""")
    }
    server.createContext("/badjson/chat/completions") { ex -> record(ex); reply(ex, 200, "not json {") }
    server.createContext("/nocontent/chat/completions") { ex -> record(ex); reply(ex, 200, """{"choices":[]}""") }
    server.createContext("/empty/chat/completions") { ex ->
        record(ex)
        reply(ex, 200, """{"choices":[{"message":{"content":"   "}}]}""")
    }
    server.createContext("/badjson/v1/messages") { ex -> record(ex); reply(ex, 200, "<<<") }
    server.createContext("/notext/v1/messages") { ex ->
        record(ex)
        reply(ex, 200, """{"content":[{"type":"tool_use","id":"x"}]}""")
    }
    server.createContext("/slow/chat/completions") { ex ->
        record(ex)
        Thread.sleep(3_000)
        runCatching { reply(ex, 200, "{}") }
    }
    server.start()
    val root = "http://127.0.0.1:${server.address.port}"

    fun openAi(path: String, k: String? = key) =
        OpenAiCompatProvider("$root/$path", "gpt-test", k, ProvenanceKind.CLOUD, "openai")
    fun anthropic(path: String) = AnthropicProvider(key, "claude-test", "$root/$path")
    fun fails(kind: AiException.Kind, provider: ModelProvider, params: CompletionParams = CompletionParams()): AiException {
        val e = runCatching { provider.complete("sys", "usr", params) }.exceptionOrNull()
        check(e is AiException) { "expected AiException, got $e" }
        check(e.kind == kind) { "expected $kind, got ${e.kind}: ${e.message}" }
        check(!e.message.orEmpty().contains(key)) { "key leaked in exception message" }
        check(e.cause?.toString()?.contains(key) != true)
        return e
    }

    try {
        // OpenAI-compatible request shape and headers
        run {
            seen.clear()
            val completion = openAi("ok").complete("SYS", "USR", CompletionParams(maxTokens = 321, temperature = 0.5))
            check(completion.text == "hello openai")
            val r = seen.single()
            check(r.path == "/ok/chat/completions")
            check(r.headers["authorization"] == "Bearer $key")
            check(r.headers["content-type"]!!.startsWith("application/json"))
            val body = Json.parse(r.body).requireObject()
            check(body.string("model") == "gpt-test")
            val messages = body.required("messages").requireArray().values.map { it.requireObject() }
            check(messages.size == 2)
            check(messages[0].string("role") == "system" && messages[0].string("content") == "SYS")
            check(messages[1].string("role") == "user" && messages[1].string("content") == "USR")
            check(body.value("max_tokens")!!.doubleOrNull() == 321.0)
            check(body.value("temperature")!!.doubleOrNull() == 0.5)
            check(!r.body.contains(key))
            println("PASS openai-compat request shape and headers")
        }
        // no key header for keyless providers (ASOM)
        run {
            seen.clear()
            val asom = OpenAiCompatProvider("$root/ok", "asom-default", null, ProvenanceKind.LOCAL, "asom")
            val completion = asom.complete("s", "u")
            check(seen.single().headers["authorization"] == null)
            check(completion.provenance.kind == ProvenanceKind.LOCAL && completion.provenance.providerId == "asom")
            println("PASS keyless provider sends no Authorization header")
        }
        // Anthropic request shape
        run {
            seen.clear()
            val completion = anthropic("ok").complete("SYS", "USR", CompletionParams(maxTokens = 99, temperature = 0.25))
            check(completion.text == "hello anthropic") { completion.text }
            val r = seen.single()
            check(r.path == "/ok/v1/messages")
            check(r.headers["x-api-key"] == key)
            check(r.headers["anthropic-version"] == "2023-06-01")
            check(r.headers["authorization"] == null)
            val body = Json.parse(r.body).requireObject()
            check(body.string("model") == "claude-test")
            check(body.string("system") == "SYS")
            check(body.value("max_tokens")!!.doubleOrNull() == 99.0)
            check(body.value("temperature")!!.doubleOrNull() == 0.25)
            val messages = body.required("messages").requireArray().values.map { it.requireObject() }
            check(messages.size == 1 && messages[0].string("role") == "user" && messages[0].string("content") == "USR")
            check(!r.body.contains(key))
            check(completion.provenance.kind == ProvenanceKind.CLOUD && completion.provenance.providerId == "anthropic")
            println("PASS anthropic request shape, headers and text concatenation")
        }
        // provenance is the static provenance
        run {
            val p = openAi("ok")
            check(p.complete("s", "u").provenance == p.provenance)
            check(p.provenance.model == "gpt-test")
            println("PASS completion carries the provider's static provenance")
        }
        // key never in toString
        run {
            check(!openAi("ok").toString().contains(key))
            check(!anthropic("ok").toString().contains(key))
            println("PASS toString never contains the key")
        }
        // https required for non-loopback, plus URL hygiene
        run {
            for (bad in listOf(
                "http://api.example.com/v1",
                "ftp://api.example.com/v1",
                "https://user:pw@api.example.com/v1",
                "https://api.example.com/v1?x=1",
                "https://api.example.com/v1#frag",
                "http://127.0.0.1.evil.example/v1",
            )) {
                val e = runCatching { OpenAiCompatProvider(bad, "m", key, ProvenanceKind.CLOUD, "openai") }.exceptionOrNull()
                check(e is AiException) { "accepted $bad" }
                check(!e.message.orEmpty().contains("pw")) { "userinfo leaked" }
                check(runCatching { AnthropicProvider(key, "m", bad) }.exceptionOrNull() is AiException) { "anthropic accepted $bad" }
            }
            OpenAiCompatProvider("https://api.example.com/v1", "m", key, ProvenanceKind.CLOUD, "openai")
            OpenAiCompatProvider("http://localhost:1/v1", "m", null, ProvenanceKind.LOCAL, "asom")
            OpenAiCompatProvider("http://[::1]:1/v1", "m", null, ProvenanceKind.LOCAL, "asom")
            println("PASS https required for non-loopback; userinfo/query/fragment rejected")
        }
        // redirect not followed
        run {
            seen.clear()
            val e = fails(AiException.Kind.HTTP, openAi("redir"))
            check(e.message!!.contains("302"))
            check(seen.size == 1 && seen.single().path == "/redir/chat/completions") { "redirect was followed" }
            println("PASS redirect not followed (3xx is HTTP error)")
        }
        // oversize
        run {
            fails(AiException.Kind.INVALID_RESPONSE, openAi("big"))
            fails(AiException.Kind.INVALID_RESPONSE, openAi("bigchunk"))
            println("PASS oversize response rejected (Content-Length and streamed)")
        }
        // HTTP mapping
        run {
            val e401 = fails(AiException.Kind.HTTP, openAi("e401"))
            check(e401.message!!.contains("401"))
            check(e401.message!!.length < 400) { "message not bounded: ${e401.message!!.length}" }
            val a401 = fails(AiException.Kind.HTTP, anthropic("e401"))
            check(a401.message!!.contains("401"))
            val e429 = fails(AiException.Kind.HTTP, openAi("e429"))
            check(e429.message!!.contains("429") && e429.message!!.contains("rate limited"))
            val e500 = fails(AiException.Kind.HTTP, openAi("e500"))
            check(e500.message!!.contains("500") && !e500.message!!.contains("secret page"))
            println("PASS HTTP 401/429/500 mapped to typed HTTP errors without body leakage")
        }
        // invalid response mapping
        run {
            fails(AiException.Kind.INVALID_RESPONSE, openAi("badjson"))
            fails(AiException.Kind.INVALID_RESPONSE, openAi("nocontent"))
            fails(AiException.Kind.INVALID_RESPONSE, openAi("empty"))
            fails(AiException.Kind.INVALID_RESPONSE, anthropic("badjson"))
            fails(AiException.Kind.INVALID_RESPONSE, anthropic("notext"))
            println("PASS invalid JSON, missing content and empty text map to INVALID_RESPONSE")
        }
        // network errors
        run {
            seen.clear()
            fails(AiException.Kind.NETWORK, openAi("slow"), CompletionParams(timeoutSeconds = 1))
            check(seen.size == 1) { "provider retried" }
            val dead = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            val deadPort = dead.address.port
            dead.stop(0)
            fails(
                AiException.Kind.NETWORK,
                OpenAiCompatProvider("http://127.0.0.1:$deadPort/v1", "m", key, ProvenanceKind.CLOUD, "openai"),
            )
            println("PASS timeout and connection refused map to NETWORK without retry")
        }
        // factory
        run {
            check(ProviderFactory.fromSpec("off", emptyMap()) == null)
            val asom = ProviderFactory.fromSpec("asom", emptyMap()) as OpenAiCompatProvider
            check(asom.provenance.kind == ProvenanceKind.LOCAL && asom.provenance.providerId == "asom")
            check(asom.provenance.model == "asom-default")
            check(asom.configuredHost == "127.0.0.1")
            val asomModel = ProviderFactory.fromSpec("asom", mapOf("ASSAY_MODEL" to "gemma-x"))!!
            check(asomModel.provenance.model == "gemma-x")
            println("PASS factory: off and asom")
        }
        run {
            val expected = mapOf(
                "openai" to "api.openai.com",
                "deepseek" to "api.deepseek.com",
                "grok" to "api.x.ai",
                "gemini" to "generativelanguage.googleapis.com",
            )
            val env = mapOf("ASSAY_MODEL_KEY" to key, "ASSAY_MODEL" to "m-1")
            for ((name, host) in expected) {
                val p = ProviderFactory.fromSpec("cloud:$name", env) as OpenAiCompatProvider
                check(p.provenance.kind == ProvenanceKind.CLOUD && p.provenance.providerId == name)
                check(p.provenance.model == "m-1")
                check(p.configuredHost == host) { "$name host ${p.configuredHost}" }
                check(!p.toString().contains(key))
            }
            val anth = ProviderFactory.fromSpec("cloud:anthropic", mapOf("ASSAY_MODEL_KEY" to key)) as AnthropicProvider
            check(anth.provenance.model == "claude-sonnet-5-5" && anth.provenance.kind == ProvenanceKind.CLOUD)
            check(anth.configuredHost == "api.anthropic.com")
            val anth2 = ProviderFactory.fromSpec("cloud:anthropic", env) as AnthropicProvider
            check(anth2.provenance.model == "m-1")
            println("PASS factory: cloud presets, hosts and model defaults")
        }
        run {
            // Offline recording client: the request target must be exactly base + /chat/completions on the pinned host.
            // Preset URLs are listed here; the factory-built presets are checked by host in the previous block.
            val urls = mapOf(
                "openai" to "https://api.openai.com/v1",
                "deepseek" to "https://api.deepseek.com/v1",
                "grok" to "https://api.x.ai/v1",
                "gemini" to "https://generativelanguage.googleapis.com/v1beta/openai",
            )
            val env = mapOf("ASSAY_MODEL_KEY" to key, "ASSAY_MODEL" to "m")
            for ((name, url) in urls) {
                val captured = CopyOnWriteArrayList<String>()
                val client = object : java.net.http.HttpClient() {
                    private val d = java.net.http.HttpClient.newHttpClient()
                    override fun cookieHandler() = d.cookieHandler()
                    override fun connectTimeout() = d.connectTimeout()
                    override fun followRedirects() = d.followRedirects()
                    override fun proxy() = d.proxy()
                    override fun sslContext() = d.sslContext()
                    override fun sslParameters() = d.sslParameters()
                    override fun authenticator() = d.authenticator()
                    override fun version() = d.version()
                    override fun executor() = d.executor()
                    override fun <T> send(
                        request: java.net.http.HttpRequest,
                        handler: java.net.http.HttpResponse.BodyHandler<T>,
                    ): java.net.http.HttpResponse<T> {
                        captured += request.uri().toString()
                        throw java.io.IOException("offline")
                    }
                    override fun <T> sendAsync(
                        request: java.net.http.HttpRequest,
                        handler: java.net.http.HttpResponse.BodyHandler<T>,
                    ) = throw UnsupportedOperationException()
                    override fun <T> sendAsync(
                        request: java.net.http.HttpRequest,
                        handler: java.net.http.HttpResponse.BodyHandler<T>,
                        push: java.net.http.HttpResponse.PushPromiseHandler<T>?,
                    ) = throw UnsupportedOperationException()
                }
                val p = OpenAiCompatProvider(url, "m", key, ProvenanceKind.CLOUD, name, client)
                fails(AiException.Kind.NETWORK, p)
                check(captured.single() == "$url/chat/completions") { captured.toString() }
                check(URI_host(captured.single()) == p.configuredHost)
                check(env.isNotEmpty())
            }
            println("PASS request URL is base+/chat/completions and its host equals configured host (preset URLs)")
        }
        run {
            val e1 = runCatching { ProviderFactory.fromSpec("cloud:openai", mapOf("ASSAY_MODEL" to "m")) }.exceptionOrNull()
            check(e1 is AiException && e1.kind == AiException.Kind.NOT_CONFIGURED)
            val e2 = runCatching {
                ProviderFactory.fromSpec("cloud:grok", mapOf("ASSAY_MODEL_KEY" to "  ", "ASSAY_MODEL" to "m"))
            }.exceptionOrNull()
            check(e2 is AiException && e2.kind == AiException.Kind.NOT_CONFIGURED)
            val e3 = runCatching { ProviderFactory.fromSpec("cloud:anthropic", emptyMap()) }.exceptionOrNull()
            check(e3 is AiException && e3.kind == AiException.Kind.NOT_CONFIGURED)
            val e4 = runCatching { ProviderFactory.fromSpec("cloud:openai", mapOf("ASSAY_MODEL_KEY" to key)) }.exceptionOrNull()
            check(e4 is AiException && e4.kind == AiException.Kind.NOT_CONFIGURED) // model required
            check(!e4.message.orEmpty().contains(key))
            println("PASS factory: missing or blank key and missing model are NOT_CONFIGURED")
        }
        run {
            val e = runCatching { ProviderFactory.fromSpec("fake", emptyMap()) }.exceptionOrNull()
            check(e is AiException && e.kind == AiException.Kind.NOT_CONFIGURED)
            val e0 = runCatching { ProviderFactory.fromSpec("fake", mapOf("ASSAY_FAKE_MODEL" to "0")) }.exceptionOrNull()
            check(e0 is AiException && e0.kind == AiException.Kind.NOT_CONFIGURED)
            check(ProviderFactory.fromSpec("fake", mapOf("ASSAY_FAKE_MODEL" to "1")) is FakeProvider)
            println("PASS factory: fake gated by ASSAY_FAKE_MODEL=1")
        }
        run {
            for (spec in listOf("", "gpt", "cloud:", "cloud:mistral", "cloud:openai:extra", "OFF")) {
                val e = runCatching { ProviderFactory.fromSpec(spec, mapOf("ASSAY_MODEL_KEY" to key, "ASSAY_MODEL" to "m")) }
                    .exceptionOrNull()
                check(e is AiException && e.kind == AiException.Kind.NOT_CONFIGURED) { "spec '$spec' -> $e" }
                check(e.message!!.contains("cloud:openai")) { "message should list valid specs" }
            }
            println("PASS factory: unknown spec is NOT_CONFIGURED and lists valid specs")
        }
        run {
            val bad = "sk-secret-value\nwith-newline"
            val kinds = listOf(
                runCatching { OpenAiCompatProvider("https://api.openai.com/v1", "m", bad, ProvenanceKind.CLOUD, "openai") },
                runCatching { AnthropicProvider(bad, "m") },
                runCatching { ProviderFactory.fromSpec("cloud:openai", mapOf("ASSAY_MODEL_KEY" to bad, "ASSAY_MODEL" to "m")) },
            )
            kinds.forEach { result ->
                val e = result.exceptionOrNull()
                check(e is AiException && e.kind == AiException.Kind.NOT_CONFIGURED) { "unsafe key accepted: $e" }
                check(!e.message.orEmpty().contains("secret-value")) { "the key must never appear in the message" }
            }
            println("PASS an API key with control characters is rejected without being echoed")
        }
    } finally {
        server.stop(0)
    }
}

private fun URI_host(url: String): String = java.net.URI.create(url).host
