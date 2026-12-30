package dev.assay.prove

import dev.assay.CandidateGitWorkspace
import dev.assay.CredentialRules
import dev.assay.CandidateIdentity
import dev.assay.CandidateLedger
import dev.assay.CandidateStore
import dev.assay.Fingerprints
import dev.assay.Json
import dev.assay.JsonValue
import dev.assay.Redaction
import dev.assay.Scanner
import dev.assay.Severity
import dev.assay.ai.AiAssistant
import dev.assay.ai.AiException
import dev.assay.ai.AiFindingInput
import dev.assay.requireArray
import dev.assay.requireObject
import dev.assay.string
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.TimeUnit

/** A finding as the scanners published it, read back from a ratified `.assay/` tree. Read-only. */
data class PublishedFinding(
    val fingerprint: String,
    val scanner: Scanner,
    val ruleId: String,
    val severity: Severity,
    val message: String,
    val file: String,
    val line: Int,
    val snippet: String,
)

object PublishedFindings {
    fun find(assayOutput: Path, fingerprint: String): PublishedFinding =
        all(assayOutput).firstOrNull { it.fingerprint == fingerprint } ?: error("finding $fingerprint is not in the published findings")

    fun all(assayOutput: Path): List<PublishedFinding> {
        val out = mutableListOf<PublishedFinding>()
        val index = Json.parse(Files.readString(assayOutput.resolve(".assay/assay-index.v1.json"))).requireObject()
        val runId = index.string("runId")
        require(runId.matches(Regex("[A-Za-z0-9._-]{1,100}"))) { "invalid run id" }
        for (entry in index.required("findingFiles").requireArray("$.findingFiles").values) {
            val file = entry.requireObject()
            val path = file.string("path")
            require(path.matches(Regex("[A-Za-z0-9._-]{1,100}"))) { "invalid findings path" }
            val bytes = Files.readAllBytes(assayOutput.resolve(".assay/runs/$runId/$path"))
            require(Fingerprints.sha256(bytes) == file.string("sha256")) { "findings do not match their digest" }
            val runs = Json.parse(bytes.toString(Charsets.UTF_8)).requireObject().required("runs").requireArray("$.runs").values
            for (run in runs) for (result in run.requireObject().required("results").requireArray("$.results").values) {
                val r = result.requireObject()
                val fp = (r.required("partialFingerprints").requireObject().values["assayFingerprint/v1"] as? JsonValue.Str)?.value ?: continue
                val props = r.required("properties").requireObject()
                val physical = r.required("locations").requireArray().values.first().requireObject().required("physicalLocation").requireObject()
                val region = physical.required("region").requireObject()
                out += PublishedFinding(
                    fingerprint = fp,
                    scanner = Scanner.fromWireName(props.values["originatingScanner"].let { (it as? JsonValue.Str)?.value } ?: props.string("scannerName")),
                    ruleId = r.string("ruleId"),
                    severity = Severity.valueOf(props.string("assaySeverity")),
                    message = r.required("message").requireObject().string("text"),
                    file = physical.required("artifactLocation").requireObject().string("uri"),
                    line = (region.values["startLine"] as JsonValue.Num).value.toInt(),
                    snippet = (region.values["snippet"] as? JsonValue.Obj)?.values?.get("text").let { (it as? JsonValue.Str)?.value }.orEmpty(),
                )
            }
        }
        return out
    }

    private fun JsonValue.Obj.required(name: String): JsonValue = values[name] ?: error("missing $name")
}

/**
 * One finding in, one reviewable candidate out: the model proposes a patch and a proving test, the
 * engine combines them into the canonical patch on the candidate's fix branch, and the candidate is
 * recorded as `proposed` by `system:assay-ai`. Nothing here proves anything or approves anything: that
 * is the isolated proving job and then a human.
 */
object Remediate {
    data class Result(
        val candidateId: String,
        val fixBranch: String,
        val fixCommit: String,
        val provingId: String,
        val testPath: String,
        val testName: String,
        val testCommand: List<String>,
        val junitDir: String,
        /** The candidate's ledger revision after it was proposed; a later proof or decision names it. */
        val revision: Int,
        val patchDigest: String,
        val testDigest: String,
        val rationale: String,
        val provenance: String,
    )

    fun run(
        repo: Path,
        sourceCommit: String,
        sourceRepo: String,
        assayOutput: Path,
        fingerprint: String,
        store: CandidateStore,
        assistant: AiAssistant,
        now: Instant = Instant.now(),
    ): Result {
        require(sourceCommit.matches(Regex("[0-9a-f]{40}"))) { "invalid source commit" }
        val root = repo.toAbsolutePath().normalize()
        require(git(root, "rev-parse", "HEAD").text().trim() == sourceCommit) { "the repository is not at the audited source commit" }
        require(git(root, "status", "--porcelain").text().isBlank()) { "the repository has uncommitted changes" }

        // A fix is proposed only against a complete audit of this very commit: the model is not called (or billed) for
        // a result the app would not show, and the candidate it makes can be judged against the same run.
        val index = Json.parse(Files.readString(assayOutput.resolve(".assay/assay-index.v1.json"))).requireObject()
        require(index.string("completeness") == "COMPLETE") { "the published audit is not complete, so no fix is proposed; run a complete check first" }
        require(index.string("sourceCommit") == sourceCommit) { "the published audit is for another commit; run a check of this commit first" }
        val published = PublishedFindings.all(assayOutput)
        val finding = published.firstOrNull { it.fingerprint == fingerprint } ?: error("finding $fingerprint is not in the published findings")
        val input = AiFindingInput.of(
            finding.fingerprint, finding.scanner, finding.ruleId, finding.severity, finding.message,
            finding.file, finding.line, finding.snippet,
        )
        // Redaction knows a dozen key formats; Gitleaks knows hundreds. A file in which the audit found any secret or
        // committed credential is never sent to a model, whichever finding the fix is for.
        require(published.none { it.file == finding.file && (it.scanner == Scanner.GITLEAKS || CredentialRules.isCredential(it.scanner, it.ruleId)) }) {
            "${finding.file} holds a secret or credential the audit found; remove and rotate it before asking for a fix in this file"
        }
        // A finding with no proving-test layout (a manifest, build or config file, or a module with flavours) is refused
        // before the model is called, so nothing is sent or billed for a fix that could never be proven.
        TestTargets.detect(root, finding.file, finding.fingerprint)
        val current = git(root, "show", "$sourceCommit:${finding.file}", allowed = setOf(0, 128)).let { if (it.exitCode == 0) it.text() else "" }
        // The file goes to the model only after every credential in it is redacted (strict review M2). A patch whose
        // context lines touch a redacted value will not apply, which fails closed.
        val proposal = assistant.proposePatch(input, Redaction.forModel(current))
        val test = ProvingTestGenerator.generate(assistant, input, root)

        val patch = canonicalPatch(root, sourceCommit, proposal.unifiedDiff, test)
        val patchDigest = Fingerprints.sha256(patch)
        val identity = CandidateIdentity.create(sourceRepo, sourceCommit, fingerprint, test.provingId, patchDigest, test.testDigest)
        val created = CandidateLedger.create(identity, "system:assay", now).snapshot()
        store.create(created)
        val proposed = CandidateLedger.restore(store.read(identity.candidateId)).propose(created.revision, "system:assay-ai", now)
        store.update(proposed, created.revision)

        val patchFile = Files.createTempFile("assay-candidate", ".patch")
        try {
            Files.write(patchFile, patch)
            CandidateGitWorkspace(root).prepare(identity, patchFile)
        } finally {
            Files.deleteIfExists(patchFile)
        }
        git(root, "-c", "user.name=Assay", "-c", "user.email=assay@localhost.invalid", "commit", "-q", "-m", "Assay candidate ${identity.candidateId}")
        val fixCommit = git(root, "rev-parse", "HEAD").text().trim()
        return Result(
            identity.candidateId, identity.fixBranch, fixCommit, test.provingId, test.target.testPath, test.target.testName,
            test.target.command, test.target.junitDir, proposed.revision, patchDigest, test.testDigest, proposal.rationale, proposal.provenance.label(),
        )
    }

    /** Applies the model's diff and adds the test in a scratch worktree, then returns `git diff --binary --full-index`. */
    private fun canonicalPatch(repo: Path, sourceCommit: String, diff: String, test: GeneratedTest): ByteArray {
        val scratch = Files.createTempDirectory("assay-remediate")
        val worktree = scratch.resolve("wt")
        git(repo, "worktree", "add", "--detach", worktree.toString(), sourceCommit)
        try {
            val diffFile = scratch.resolve("proposal.diff")
            Files.writeString(diffFile, if (diff.endsWith("\n")) diff else diff + "\n")
            git(worktree, "apply", "--check", diffFile.toString())
            git(worktree, "apply", diffFile.toString())
            val testFile = worktree.resolve(test.target.testPath).normalize()
            require(testFile.startsWith(worktree)) { "the proving test path leaves the repository" }
            require(!Files.exists(testFile)) { "a file already exists at the proving test path" }
            Files.createDirectories(testFile.parent)
            Files.writeString(testFile, test.source.trimEnd() + "\n")
            git(worktree, "add", "-A")
            git(worktree, "-c", "user.name=Assay", "-c", "user.email=assay@localhost.invalid", "commit", "-q", "-m", "scratch")
            val bytes = git(worktree, "diff", "--binary", "--full-index", sourceCommit, "HEAD").bytes
            require(bytes.isNotEmpty()) { "the proposed patch changes nothing" }
            return bytes
        } finally {
            git(repo, "worktree", "remove", "--force", worktree.toString(), allowed = setOf(0, 128))
            scratch.toFile().deleteRecursively()
        }
    }

    private class GitResult(val exitCode: Int, val bytes: ByteArray) {
        fun text(): String = bytes.toString(Charsets.UTF_8)
    }

    private fun git(dir: Path, vararg args: String, allowed: Set<Int> = setOf(0)): GitResult {
        val process = ProcessBuilder(listOf("git", "-C", dir.toString()) + args).redirectErrorStream(true).start()
        val output = process.inputStream.use { it.readAllBytes() }
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            throw AiException("git timed out")
        }
        val result = GitResult(process.exitValue(), output)
        require(result.exitCode in allowed) { "git ${args.first()} failed (${result.exitCode}): ${Redaction.sanitize(result.text()).take(600)}" }
        return result
    }
}
