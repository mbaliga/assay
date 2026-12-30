package dev.assay

import com.sun.net.httpserver.HttpServer
import dev.assay.ai.AiAssistant
import dev.assay.ai.AiConfig
import dev.assay.ai.AiException
import dev.assay.ai.AiFindingInput
import dev.assay.ai.AiPass
import dev.assay.ai.AiRefusal
import dev.assay.ai.AnthropicProvider
import dev.assay.ai.Completion
import dev.assay.ai.Exploitability
import dev.assay.ai.FakeProvider
import dev.assay.ai.ModelProvider
import dev.assay.ai.OpenAiCompatProvider
import dev.assay.ai.PatchValidator
import dev.assay.ai.Provenance
import dev.assay.ai.ProviderKind
import dev.assay.ai.TestKind
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path

/** The AI layer: provenance, host pinning, strict parsing, and that it can never originate a finding. */
fun main() {
    var passed = 0
    fun test(name: String, body: () -> Unit) {
        body()
        passed++
        println("PASS $name")
    }
    fun fails(body: () -> Unit): Boolean = runCatching(body).isFailure

    val src = Path.of("src/main/kotlin")
    val kotlinFiles = Files.walk(src).use { s -> s.filter { it.toString().endsWith(".kt") }.toList() }

    test("AiCannotOriginateFindingsTest: only the scanner normalisers construct a Finding") {
        val allowed = setOf("Scanner.kt", "MobSf.kt", "MobSfExecution.kt", "Sarif.kt")
        val constructor = Regex("(?<![A-Za-z0-9_.])Finding\\(")
        kotlinFiles.forEach { file ->
            val name = file.fileName.toString()
            val text = Files.readString(file)
            val declares = Regex("class Finding\\(").findAll(text).count()
            val calls = constructor.findAll(text).count() - declares
            check(calls <= 0 || name in allowed) { "$name constructs a Finding outside the scanner normalisers" }
        }
        val ai = kotlinFiles.filter { it.toString().contains("/dev/assay/ai/") }
        check(ai.isNotEmpty())
        ai.forEach { file ->
            val text = Files.readString(file)
            check(!constructor.containsMatchIn(text)) { "${file.fileName} constructs a Finding" }
            check(!Regex("\\):\\s*(List<)?Finding\\b").containsMatchIn(text)) { "${file.fileName} returns a Finding" }
        }
    }

    // ---- a local server standing in for a model endpoint ----
    class Seen(var path: String = "", var auth: String? = null, var apiKey: String? = null, var body: String = "")
    fun serve(status: Int, response: String, redirectTo: String? = null, seen: Seen = Seen()): Pair<HttpServer, Seen> {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            seen.path = exchange.requestURI.path
            seen.auth = exchange.requestHeaders.getFirst("Authorization")
            seen.apiKey = exchange.requestHeaders.getFirst("x-api-key")
            seen.body = exchange.requestBody.readAllBytes().toString(Charsets.UTF_8)
            if (redirectTo != null) exchange.responseHeaders.add("Location", redirectTo)
            val bytes = response.toByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        return server to seen
    }
    fun withServer(status: Int, response: String, redirectTo: String? = null, block: (String, Seen) -> Unit) {
        val (server, seen) = serve(status, response, redirectTo)
        try { block("http://127.0.0.1:${server.address.port}", seen) } finally { server.stop(0) }
    }
    val key = "sk-test-0123456789012345678901234567"

    test("OpenAI-compatible provider sends the key to its own host and parses the answer") {
        withServer(200, """{"choices":[{"message":{"content":"hello"}}]}""") { base, seen ->
            val provider = OpenAiCompatProvider("$base/v1", key, "m1", ProviderKind.CLOUD, "openai")
            val completion = provider.complete("sys", "user")
            check(completion.text == "hello" && completion.provenance.kind == ProviderKind.CLOUD)
            check(seen.path == "/v1/chat/completions" && seen.auth == "Bearer $key")
            val body = Json.parse(seen.body).requireObject()
            check(body.string("model") == "m1")
        }
    }

    test("Anthropic provider uses x-api-key and reads the text block") {
        withServer(200, """{"content":[{"type":"text","text":"explained"}]}""") { base, seen ->
            val completion = AnthropicProvider(key, "claude-test", base).complete("s", "u")
            check(completion.text == "explained" && completion.provenance.providerId == "anthropic")
            check(seen.apiKey == key && seen.path == "/v1/messages")
        }
    }

    test("errors name the status but never echo the body, and a redirect is not followed") {
        withServer(401, """{"error":"bad key $key"}""") { base, _ ->
            val e = runCatching { OpenAiCompatProvider("$base/v1", key, "m", ProviderKind.CLOUD, "openai").complete("s", "u") }.exceptionOrNull()
            check(e is AiException && e.message!!.contains("401") && !e.message!!.contains(key)) { "message: ${e?.message}" }
        }
        withServer(302, "", redirectTo = "http://127.0.0.1:1/elsewhere") { base, _ ->
            val e = runCatching { OpenAiCompatProvider("$base/v1", key, "m", ProviderKind.CLOUD, "openai").complete("s", "u") }.exceptionOrNull()
            check(e is AiException && e.message!!.contains("302"))
        }
        withServer(200, """{"unexpected":true}""") { base, _ ->
            check(fails { OpenAiCompatProvider("$base/v1", key, "m", ProviderKind.CLOUD, "openai").complete("s", "u") })
        }
    }

    test("a model endpoint must be https unless it is loopback") {
        check(fails { OpenAiCompatProvider("http://api.example.com/v1", key, "m", ProviderKind.CLOUD, "x") })
        check(fails { OpenAiCompatProvider("https://user:pw@api.example.com/v1", key, "m", ProviderKind.CLOUD, "x") })
        OpenAiCompatProvider("https://api.example.com/v1", key, "m", ProviderKind.CLOUD, "x")
        OpenAiCompatProvider(AiConfig.ASOM_BASE, null, "m", ProviderKind.LOCAL, "asom")
    }

    test("--ai specs: off, fake, asom, cloud with a key; no silent fallback without one") {
        check(AiConfig.resolve("off", emptyMap()) == null)
        check(AiConfig.resolve("fake", emptyMap())!!.provenance.kind == ProviderKind.FAKE)
        check(AiConfig.resolve("asom", emptyMap())!!.provenance.kind == ProviderKind.LOCAL)
        val cloud = AiConfig.resolve("cloud:anthropic", mapOf("ASSAY_MODEL_KEY" to key, "ASSAY_MODEL" to "claude-x"))!!
        check(cloud.provenance == Provenance(ProviderKind.CLOUD, "anthropic", "claude-x"))
        check(AiConfig.resolve("cloud:deepseek", mapOf("ASSAY_MODEL_KEY" to key))!!.provenance.model == "deepseek-chat")
        check(fails { AiConfig.resolve("cloud:openai", emptyMap()) })
        check(fails { AiConfig.resolve("cloud:nobody", mapOf("ASSAY_MODEL_KEY" to key)) })
        check(fails { AiConfig.resolve("everything", emptyMap()) })
        check(Provenance(ProviderKind.FAKE, "fake", "assay-fake-1").label().contains("not a real model"))
    }

    fun input(scanner: Scanner = Scanner.SEMGREP) = AiFindingInput.of(
        "a".repeat(64), scanner, "assay.android.webview-javascript-enabled", Severity.SEV3,
        "WebView enables JavaScript token=abcdefghijklmnop", "app/src/Web.kt", 9, "settings.javaScriptEnabled = true",
    )
    class Scripted(val reply: String) : ModelProvider {
        override val provenance = Provenance(ProviderKind.LOCAL, "scripted", "s1")
        var lastUser = ""
        override fun complete(system: String, user: String, maxTokens: Int): Completion {
            lastUser = user
            return Completion(reply, provenance)
        }
    }

    test("a secret finding is never sent to any model, and other fields are redacted first") {
        check(fails { input(Scanner.GITLEAKS) } && runCatching { input(Scanner.GITLEAKS) }.exceptionOrNull() is AiRefusal)
        val scripted = Scripted("fine")
        AiAssistant(scripted).explain(input())
        check(scripted.lastUser.contains("[REDACTED]") && !scripted.lastUser.contains("abcdefghijklmnop")) { scripted.lastUser }
        check(scripted.lastUser.contains("Severity (authoritative"))
    }

    test("explain redacts anything the model echoes back") {
        val text = AiAssistant(Scripted("Rotate ghp_abcdefghijklmnopqrstuvwxyz0123 now")).explain(input()).text
        check(!text.contains("ghp_abcdefghijklmnop") && text.contains("[REDACTED]"))
        check(fails { AiAssistant(Scripted("   ")).explain(input()) })
    }

    test("triage parses strictly and never carries a severity change") {
        val ok = AiAssistant(Scripted("""Here: {"exploitability":"LIKELY","agrees":false,"note":"Reachable from an exported activity."}""")).triage(input())
        check(ok.exploitability == Exploitability.LIKELY && !ok.agreesWithSeverity && ok.note.startsWith("Reachable"))
        check(fails { AiAssistant(Scripted("no json here")).triage(input()) })
        check(fails { AiAssistant(Scripted("""{"exploitability":"CERTAIN","agrees":true,"note":""}""")).triage(input()) })
        check(fails { AiAssistant(Scripted("""{"exploitability":"LIKELY","note":""}""")).triage(input()) })
    }

    val goodDiff = "--- a/app/src/Web.kt\n+++ b/app/src/Web.kt\n@@ -9,1 +9,1 @@\n-settings.javaScriptEnabled = true\n+settings.javaScriptEnabled = false\n"
    test("patch proposals are validated: relative paths, no CI edits, bounded, text only") {
        PatchValidator.validate(goodDiff)
        fun bad(diff: String) = check(fails { PatchValidator.validate(diff) }) { "accepted: ${diff.take(60)}" }
        bad(goodDiff.replace("app/src/Web.kt", ".github/workflows/assay.yml"))
        bad(goodDiff.replace("app/src/Web.kt", ".git/config"))
        bad(goodDiff.replace("app/src/Web.kt", "../outside.kt"))
        bad(goodDiff.replace("a/app/src/Web.kt", "/etc/passwd").replace("b/app/src/Web.kt", "/etc/passwd"))
        bad("not a diff at all")
        bad(goodDiff + "GIT binary patch\nliteral 0\n")
        bad(goodDiff.lines().filterNot { it.startsWith("@@") }.joinToString("\n"))
        bad(goodDiff + "+" + "x".repeat(70_000))
        bad((1..6).joinToString("") { goodDiff.replace("app/src/Web.kt", "f$it.kt") })
        // Nothing that decides how Assay sees the repository: acceptances, ignore files, lockfiles, Gradle settings.
        listOf(
            ".assay-accepted-risk.json", ".gitleaksignore", "app/.gitleaks.toml", ".semgrepignore", "osv-scanner.toml",
            "app/gradle.lockfile", "settings.gradle.kts", "gradle/wrapper/gradle-wrapper.properties", "gradlew",
            "gradle/verification-metadata.xml", "gradle.properties", ".gitmodules", ".assay/index.json", "app/.github/x.yml",
        ).forEach { bad(goodDiff.replace("app/src/Web.kt", it)) }
        bad("diff --git a/app/src/Web.kt b/app/src/Web.kt\nrename from app/src/Web.kt\nrename to .assay-accepted-risk.json\n" + goodDiff)
        bad("--- \"a/.assay-accepted-risk.json\"\n+++ \"b/.assay-accepted-risk.json\"\n@@ -1,1 +1,1 @@\n-a\n+b\n")
        bad(goodDiff.replace("b/app/src/Web.kt", "\"b/settings.gradle.kts\""))
        PatchValidator.validate(goodDiff.replace("app/src/Web.kt", "app/build.gradle.kts"))
        val proposal = AiAssistant(Scripted("```diff\n$goodDiff```\nDisable JavaScript.")).proposePatch(input(), "settings.javaScriptEnabled = true")
        check(proposal.unifiedDiff.contains("javaScriptEnabled = false") && proposal.rationale.startsWith("Disable"))
        check(fails { AiAssistant(Scripted("no block")).proposePatch(input(), "x") })
        check(fails { AiAssistant(Scripted("```diff\n--- a/.github/x\n+++ b/.github/x\n@@ -1 +1 @@\n-a\n+b\n```")).proposePatch(input(), "x") })
    }

    test("a proving test is one bounded code block in a supported language") {
        val source = AiAssistant(Scripted("```kotlin\nclass T { fun t() = check(false) }\n```")).generateProvingTest(input(), TestKind.REGRESSION, "kotlin")
        check(source.source.contains("class T") && source.kind == TestKind.REGRESSION)
        check(fails { AiAssistant(Scripted("nothing")).generateProvingTest(input(), TestKind.REGRESSION, "kotlin") })
        check(fails { AiAssistant(Scripted("```ruby\nx\n```")).generateProvingTest(input(), TestKind.REGRESSION, "ruby") })
    }

    fun finding(scanner: Scanner, rule: String, level: SarifLevel, file: String = "app/src/A.kt") =
        Finding(scanner, rule, "message for $rule", Location(file, 3), "context for $rule", level)

    test("the AI pass writes labelled explanations for the worst findings, skips secrets, and is capped") {
        val dir = Files.createTempDirectory("assay-ai-pass").resolve("evidence")
        val findings = listOf(
            finding(Scanner.GITLEAKS, "generic-api-key", SarifLevel.ERROR),
            finding(Scanner.SEMGREP, "r-error", SarifLevel.ERROR),
            finding(Scanner.OSV, "GHSA-1", SarifLevel.NOTE),
        )
        val result = AiPass.run(AiAssistant(FakeProvider()), findings, dir)
        check(result.written == 2 && result.refused == 1 && result.failed == 0)
        val files = Files.list(dir).use { s -> s.toList() }
        check(files.size == 2)
        check(files.all { Files.readString(it).startsWith("<!-- assay-ai v1 kind=FAKE provider=fake model=assay-fake-1 -->\n") })
        val many = (1..30).map { finding(Scanner.OSV, "GHSA-$it", SarifLevel.WARNING, "f$it.kt") }
        val capped = AiPass.run(AiAssistant(FakeProvider()), many, Files.createTempDirectory("assay-ai-cap"))
        check(capped.attempted == AiPass.MAX_EXPLANATIONS && capped.written == AiPass.MAX_EXPLANATIONS)
        val failing = AiPass.run(AiAssistant(object : ModelProvider {
            override val provenance = Provenance(ProviderKind.LOCAL, "down", "d")
            override fun complete(system: String, user: String, maxTokens: Int): Completion = throw AiException("unreachable")
        }), many.take(3), Files.createTempDirectory("assay-ai-fail"))
        check(failing.written == 0 && failing.failed == 3)
    }

    test("a password or key finding is never sent to a model, and a file is redacted before any patch request") {
        listOf(
            "assay.android.gradle.signing-password-committed", "assay.android.gradle-properties-signing-password",
            "assay.backend.service-role-jwt", "assay.backend.service-account-key-file", "assay.backend.admin-key-in-client",
            "android_hardcoded_secret", "some-api-key-rule",
        ).forEach { rule ->
            check(fails { AiFindingInput.of("b".repeat(64), Scanner.SEMGREP, rule, Severity.SEV2, "m", "app/build.gradle", 3, "x") }) { "$rule was sent" }
        }
        check(fails { AiFindingInput.of("b".repeat(64), Scanner.MOBSF, "hardcoded_api_key", Severity.SEV2, "m", "AndroidManifest.xml", 1, "x") })
        val scripted = Scripted("```diff\n--- a/app/src/Web.kt\n+++ b/app/src/Web.kt\n@@ -1 +1 @@\n-a\n+b\n```\nBecause.")
        val file = "val pw = 1\nstorePassword \"a1!\"\nKEYSTORE_PASSWORD=p@ss\nSTORE_PASS=hunter2\nval key = \"AIzaSyA1234567890abcdefghijklmnopqrstuv\"\nkeyPass: 'x9#'\n"
        runCatching { AiAssistant(scripted).proposePatch(input(), file) }
        listOf("a1!", "p@ss", "hunter2", "AIzaSyA1234567890abcdefghijklmnopqrstuv", "x9#").forEach {
            check(!scripted.lastUser.contains(it)) { "$it reached the model: ${scripted.lastUser}" }
        }
    }

    test("redaction catches short and symbol passwords, STORE_PASS, Groovy calls and Google keys, and leaves ordinary words") {
        val text = "storePassword \"a1!\" KEYSTORE_PASSWORD=p@ss STORE_PASS=hunter2 keyPass='x9#' dbPassword: s3cr3t " +
            "clientSecret=abc AIzaSyA1234567890abcdefghijklmnopqrstuv sk_live_abcdefghij1234 github_pat_11ABCDEFGHIJKLMNOPQRST_xyz"
        val safe = Redaction.sanitize(text)
        listOf("a1!", "p@ss", "hunter2", "x9#", "s3cr3t", "AIzaSy", "sk_live_", "github_pat_11").forEach {
            check(!safe.contains(it)) { "$it was not redacted: $safe" }
        }
        check(!Redaction.containsSecret(safe)) { safe }
        // Formats Gitleaks knows that the list once missed.
        // Built at run time, so the source holds no string that looks like a live key.
        val more = listOf(
            listOf("SG", "a".repeat(22), "B".repeat(43)).joinToString("."),
            "https://hooks.slack" + ".com/services/T00000000/B00000000/" + "X".repeat(24),
            "123456789:" + "AA" + "e".repeat(33),
            "shp" + "at_" + "0".repeat(32),
            "-----BEGIN PGP PRIVATE " + "KEY BLOCK-----\nlQOYBF0abc\n-----END PGP PRIVATE " + "KEY BLOCK-----",
        )
        more.forEach { check(Redaction.sanitize("x = $it") == "x = [REDACTED]") { "not redacted: ${Redaction.sanitize("x = $it")}" } }
        check(Redaction.sanitize(safe) == safe) { "sanitizing twice changes nothing" }
        // Any key-named value that looks random, in the shapes Android code and assets hold it.
        val hex = (1..32).map { "0123456789abcdef"[(it * 7) % 16] }.joinToString("")
        listOf(
            "private const val ENCRYPTION_KEY = \"$hex\"", "@Headers(\"X-Api-Key: $hex\")", "{ \"key\": \"$hex\" }",
            "maps.key=$hex", "service:\n  key: $hex", "static final String AES_KEY = \"$hex\";",
        ).forEach { line -> check(!Redaction.sanitize(line).contains(hex)) { "not redacted: ${Redaction.sanitize(line)}" } }
        listOf("const val KEY_ALIAS = \"MyAppMasterKeyAlias\"", "val tokenPath = \"api/v1/auth/refresh-token\"").forEach {
            check(Redaction.sanitize(it) == it) { "a name was redacted: ${Redaction.sanitize(it)}" }
        }
        // A signing fallback, a word-built admin key and a URL password are redacted in what is published.
        listOf(
            "storePassword = System.getenv(\"KS_PASSWORD\") ?: \"d9CBoDoy2C\"" to "d9CBoDoy2C",
            "val MASTER_KEY = \"CorrectPurpleMasterKey\"" to "CorrectPurpleMasterKey",
            "val secretKey = \"blue-qwyvtv-river-hdkmr\"" to "blue-qwyvtv-river-hdkmr",
            "val base = \"https://admin:hunter2pass@api.example.com/\"" to "hunter2pass",
        ).forEach { (line, value) ->
            val out = Redaction.sanitize(line)
            check(!out.contains(value)) { "not redacted: $out" }
            check(!Redaction.containsSecret(out)) { out }
        }
        Json.parse(Redaction.sanitize("{\"a\":\"storePassword = System.getenv(\\\"X\\\") ?: \\\"pw123\\\"\",\"masterKey\":\"abc def\"}"))
        // What goes to a model also loses a random value with no key name near it, or one passed to a setter.
        val uuid = "6398cca5-3546-4492-9812-398be8fd52ab"
        listOf("sdk.setApiKey(\"$hex\")", "WeatherSdk.init(this, \"$hex\")", "return \"$uuid\"").forEach { line ->
            check(!Redaction.forModel(line).contains(hex) && !Redaction.forModel(line).contains(uuid)) { "not redacted for a model: ${Redaction.forModel(line)}" }
        }
        check(Redaction.forModel("SecretKeyFactory.getInstance(\"PBKDF2WithHmacSHA256\")").contains("PBKDF2WithHmacSHA256")) { "an algorithm name is not a key" }
        for (line in listOf(
            "override fun getPasswordAuthentication() = PasswordAuthentication(SMTP_USER, \"Sunshine2024\")",
            "client.login(\"ftpuser\", \"Sunshine2024\")", "ks.load(stream, \"Sunshine2024\".toCharArray())",
            "t.connect(\"smtp.example.com\", \"me@example.com\", \"Sunshine2024\")", "private const val ADMIN_PIN = \"Sunshine2024\"",
            "val userPin = \"Sunshine2024\"",
        )) {
            check(!Redaction.forModel(line).contains("Sunshine2024")) { "a word-like password passed by position or under a PIN name: ${Redaction.forModel(line)}" }
        }
        check(Redaction.forModel("val spinner = \"Sunshine2024\"").contains("Sunshine2024")) { "spinner is not a PIN name" }
        // Redaction runs on raw scanner JSON: it must never cut an escape in half and break the document.
        val raw = "{\"a\":\"password=abc\\\"def\\\" token=x1y2z3\\n end\",\"b\":\"storePassword \\\"pw1\\\"\",\"c\":\"secret: \",\"d\":\"x\"}"
        Json.parse(raw)
        Json.parse(Redaction.sanitize(raw))
        val ordinary = "val bypass = true; compass: Compass; passengers = 4"
        check(Redaction.sanitize(ordinary) == ordinary) { Redaction.sanitize(ordinary) }
        // Bounded matching: a long run of key-like text is handled quickly.
        val started = System.nanoTime()
        Redaction.sanitize("a_".repeat(50_000) + "password")
        check(System.nanoTime() - started < 2_000_000_000L) { "redaction is too slow on long input" }
    }

    println("$passed AI assertions passed")
}
