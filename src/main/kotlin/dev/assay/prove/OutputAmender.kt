package dev.assay.prove

import dev.assay.AssayIndexV1
import dev.assay.AssayIndexV1Codec
import dev.assay.AssayOutputWriterV1
import dev.assay.FindingFileRefV1
import dev.assay.Fingerprints
import dev.assay.IntegrationSchemas
import dev.assay.ProvingTestEntryV1
import dev.assay.ProvingTestsSummaryV1
import dev.assay.ProvingTestsV1
import dev.assay.ProvingTestsV1Codec
import dev.assay.Redaction
import dev.assay.Sarif
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.UUID

/**
 * Adds evidence and proving-test files to an already staged `.assay/` tree (restored from the
 * output branch) and keeps its manifest-like fields honest: SARIF `provingTestRef`s, the proving
 * tests document, and the index's file hash and counts. The index's `assayCommit` is reset to the
 * placeholder so [dev.assay.GitBusPublisher.publishV1] can fill it in on publication.
 */
object OutputAmender {
    private val SAFE = Regex("[A-Za-z0-9._-]{1,200}")

    fun readIndex(assayDir: Path): AssayIndexV1 = AssayIndexV1Codec.decode(Files.readString(assay(assayDir).resolve("assay-index.v1.json")))

    fun writeEvidence(assayDir: Path, runId: String, fileName: String, content: String) {
        require(SAFE.matches(runId) && SAFE.matches(fileName)) { "unsafe evidence path" }
        writeText(assay(assayDir).resolve("runs/$runId/evidence/$fileName"), content, aiAuthored = true)
    }

    fun writeProvingTest(assayDir: Path, provingId: String, extension: String, source: String, planJson: String) {
        require(SAFE.matches(provingId) && extension.matches(Regex("[a-z]{1,6}"))) { "unsafe proving test path" }
        val dir = assay(assayDir).resolve("tests/proving")
        writeText(dir.resolve("$provingId.$extension"), source, aiAuthored = true)
        writeText(dir.resolve("$provingId.plan.json"), planJson, aiAuthored = true)
    }

    fun loadPlans(assayDir: Path): Map<String, ProvingPlan> {
        val dir = assay(assayDir).resolve("tests/proving")
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return emptyMap()
        return Files.list(dir).use { stream ->
            stream.filter { it.fileName.toString().endsWith(".plan.json") && Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
                .map { ProvingPlan.parse(Files.readString(it)) }
                .toList()
                .associateBy { it.provingId }
        }
    }

    /** Rewrites findings.sarif (with provingTestRef), proving-tests.v1.json and the index for [entries]. */
    fun refreshProving(assayDir: Path, entries: List<ProvingTestEntryV1>, now: Instant = Instant.now()): AssayIndexV1 {
        val root = assay(assayDir)
        val index = readIndex(assayDir)
        val runDir = root.resolve("runs/${index.runId}")
        val findings = Sarif.decodeCanonical(Files.readString(runDir.resolve("findings.sarif")))
        val sarif = writeText(runDir.resolve("findings.sarif"), Sarif.encode(findings, entries))
        val provingJson = ProvingTestsV1Codec.encode(ProvingTestsV1(runId = index.runId, generatedAt = now, tests = entries))
        IntegrationSchemas.validate(IntegrationSchemas.PROVING_TESTS, provingJson)
        writeText(runDir.resolve("proving-tests.v1.json"), provingJson)
        val updated = index.copy(
            assayCommit = AssayOutputWriterV1.ASSAY_COMMIT_PLACEHOLDER,
            findingFiles = listOf(FindingFileRefV1("findings.sarif", Fingerprints.sha256(sarif), findings.size)),
            provingTests = ProvingTestsSummaryV1("proving-tests.v1.json", entries.size),
        )
        val indexJson = AssayIndexV1Codec.encode(updated)
        IntegrationSchemas.validate(IntegrationSchemas.ASSAY_INDEX, indexJson)
        writeText(root.resolve("assay-index.v1.json"), indexJson)
        return updated
    }

    private fun assay(assayDir: Path): Path {
        val root = assayDir.toAbsolutePath().normalize().resolve(".assay")
        require(Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(root)) { ".assay/ is missing under $assayDir" }
        return root
    }

    /**
     * Scanner- and engine-written files are sanitized and must contain no secret. AI-authored files are
     * never rewritten (the test source's digest is part of the candidate's identity): they are rejected
     * if they contain a secret-shaped literal, otherwise written exactly as produced.
     */
    private fun writeText(path: Path, content: String, aiAuthored: Boolean = false): ByteArray {
        val safe = if (aiAuthored) content else Redaction.sanitize(content)
        check(!(if (aiAuthored) Redaction.containsLiteralSecret(safe) else Redaction.containsSecret(safe))) {
            "outgoing artifact contains a secret: ${path.fileName}"
        }
        val bytes = safe.toByteArray(Charsets.UTF_8)
        require(bytes.size <= 32 * 1024 * 1024) { "artifact exceeds size limit" }
        Files.createDirectories(path.parent)
        require(!Files.isSymbolicLink(path)) { "symlink rejected: ${path.fileName}" }
        val temp = path.resolveSibling(".${path.fileName}.tmp-${UUID.randomUUID()}")
        Files.write(temp, bytes)
        Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING)
        return bytes
    }
}
