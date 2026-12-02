package dev.assay.prove

import dev.assay.Redaction
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Minimal bounded `git -C <root>` runner for the propose pipeline. */
internal class Git(private val root: Path, private val environment: Map<String, String> = emptyMap()) {
    data class Result(val exitCode: Int, val bytes: ByteArray) {
        fun text(): String = bytes.toString(Charsets.UTF_8)
    }

    fun run(vararg args: String, allowed: Set<Int> = setOf(0)): Result {
        val builder = ProcessBuilder(listOf("git", "-C", root.toString()) + args).redirectErrorStream(true)
        builder.environment().putAll(environment)
        val process = builder.start()
        val executor = Executors.newSingleThreadExecutor()
        val output = executor.submit<ByteArray> { process.inputStream.use { it.readAllBytes() } }
        try {
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                error("git command timed out")
            }
            val result = Result(process.exitValue(), output.get(10, TimeUnit.SECONDS))
            require(result.exitCode in allowed) {
                "git ${args.first()} failed (${result.exitCode}): ${Redaction.sanitize(result.text()).take(2_000)}"
            }
            return result
        } finally {
            executor.shutdownNow()
        }
    }

    fun out(vararg args: String): String = run(*args).text().trim()
}
