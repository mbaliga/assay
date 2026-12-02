package dev.assay.ai

import dev.assay.AssayIndexV1
import dev.assay.AssayOutputWriterV1
import dev.assay.CandidateGitWorkspace
import dev.assay.CandidateIdentity
import dev.assay.CandidateLedger
import dev.assay.CandidateRecord
import dev.assay.CandidateStore
import dev.assay.Finding
import dev.assay.Fingerprints
import dev.assay.GitBusPublisher
import dev.assay.Json
import dev.assay.ProvingTestKindV1
import dev.assay.Redaction
import dev.assay.Sarif
import dev.assay.Scanner
import dev.assay.prove.Git
import dev.assay.prove.OutputAmender
import dev.assay.prove.ProvingId
import dev.assay.prove.ProvingPlan
import dev.assay.prove.ProvingTestsBuilder
import dev.assay.prove.RunnerDetector
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.Instant

/**
 * AI-assisted commands. Every one of them starts from a finding a scanner already reported,
 * reads it back from the published `.assay/` tree, and writes only advisory artifacts or an inert
 * candidate. None of them can create a finding, record proof, approve or apply.
 */
object AiCli {
    private val COMMANDS = setOf("triage", "explain", "propose", "proving-refresh", "publish-assay-tree")

    fun handles(command: String?): Boolean = command in COMMANDS

    /** [providerOverride] is a test seam; production resolves the provider from `--ai` and the environment. */
    fun run(args: Array<String>, env: Map<String, String> = System.getenv(), providerOverride: ModelProvider? = null) {
        val options = Opts(args.drop(1))
        override = providerOverride
        when (args[0]) {
            "triage" -> advise(options, env, triage = true)
            "explain" -> advise(options, env, triage = false)
            "propose" -> propose(options, env)
            "proving-refresh" -> refresh(options)
            "publish-assay-tree" -> publishTree(options)
        }
    }

    // ---- triage / explain -------------------------------------------------------------------

    private fun advise(options: Opts, env: Map<String, String>, triage: Boolean) {
        val assayDir = Path.of(options.required("--assay-dir"))
        val (index, findings) = load(assayDir)
        val advisor = AiAdvisor(provider(options, env))
        val chosen = options.optional("--finding")?.let { listOf(pick(findings, it)) }
            ?: findings.sortedWith(compareBy({ it.severity.ordinal }, { it.fingerprint })).take(options.optional("--max")?.toIntOrNull() ?: 10)
        val written = mutableListOf<String>()
        val failed = mutableListOf<String>()
        for (finding in chosen) {
            val view = FindingView.of(finding)
            try {
                if (triage) {
                    val result = advisor.triage(view)
                    OutputAmender.writeEvidence(assayDir, index.runId, "${finding.fingerprint}.triage.json", AiArtifacts.triageJson(view, result))
                } else {
                    val result = advisor.explain(view)
                    OutputAmender.writeEvidence(assayDir, index.runId, "${finding.fingerprint}.explanation.md", AiArtifacts.explanationMarkdown(view, result))
                }
                written += finding.fingerprint
            } catch (e: AiException) {
                // One finding's AI failure never blocks the others, and never changes the finding.
                if (options.optional("--finding") != null) throw e
                failed += "${finding.fingerprint}: ${e.kind}"
                System.err.println("skipped ${finding.fingerprint.take(12)}: ${e.message}")
            }
        }
        println(Json.stringify(Json.obj("written" to Json.arr(written.map { Json.str(it) }), "failed" to Json.arr(failed.map { Json.str(it) }))))
    }

    // ---- propose ----------------------------------------------------------------------------

    private fun propose(options: Opts, env: Map<String, String>) {
        val repo = Path.of(options.required("--repo")).toAbsolutePath().normalize()
        val assayDir = Path.of(options.required("--assay-dir"))
        val store = CandidateStore(Path.of(options.required("--store")))
        val sourceRepo = options.required("--source-repo")
        val at = options.optional("--at")?.let(Instant::parse) ?: Instant.now()
        // Validate inputs before looking at repository state.
        val scanDir = options.optional("--scan-dir") ?: "."
        require(scanDir == "." || (scanDir.matches(Regex("[A-Za-z0-9._/-]{1,200}")) && scanDir.split('/').none { it.isEmpty() || it == "." || it == ".." })) {
            "--scan-dir must be a relative directory inside the repository"
        }
        val provider = provider(options, env)
        val git = Git(repo)
        require(git.out("status", "--porcelain=v1", "--untracked-files=normal").isBlank()) { "the work tree must be clean" }
        val head = git.out("rev-parse", "HEAD")
        val (index, findings) = load(assayDir)
        require(index.sourceCommit == head) { "the audit was for ${index.sourceCommit}, but the work tree is at $head" }
        val finding = pick(findings, options.required("--finding"))
        val kind = options.optional("--test-kind")?.let { ProvingTestKindV1.valueOf(it) } ?: ProvingTestKindV1.REGRESSION
        require(
            kind == ProvingTestKindV1.REGRESSION ||
                (kind == ProvingTestKindV1.EXPLOIT_POC && finding.scanner == Scanner.SEMGREP &&
                    Regex("injection|sqli|xss|command|exec").containsMatchIn(finding.ruleId.lowercase())),
        ) { "EXPLOIT_POC is only allowed for Semgrep injection-class rules" }

        val view = FindingView.of(finding)
        // Finding paths are relative to the directory that was scanned; git, the model's diff and the candidate
        // identity all use repository-root-relative paths.
        val relative = finding.location.file
        val repoRelative = if (scanDir == ".") relative else "$scanDir/$relative"
        val source = readSource(repo, repoRelative, finding)
        if (provider.provenance.kind == ProvenanceKind.CLOUD && finding.scanner == Scanner.GITLEAKS && source.findingValues.isEmpty()) {
            throw AiException(
                "the leaked value on the finding's lines could not be isolated, so the file is not sent to a cloud provider",
                AiException.Kind.POLICY,
            )
        }
        val files = mapOf(repoRelative to source.shown)
        val advisor = AiAdvisor(provider)
        val provingId = ProvingId.of(finding)
        val proposal = advisor.proposePatch(view, files)
        // The model saw masked secrets; map them back so the diff applies to the real file.
        val canonicalPatch = canonicalPatch(git, source.unmask(proposal.diff))
        val runner = RunnerDetector.detect(if (scanDir == ".") repo else repo.resolve(scanDir))
        val test = advisor.generateProvingTest(
            view, provingId, files, proposal.diff, kind, runner,
            literalSha256s = source.findingValues.map { Fingerprints.sha256(it.toByteArray()) }.distinct(),
            targetFiles = listOf(relative),
        )

        val identity = CandidateIdentity.create(
            sourceRepo = sourceRepo,
            sourceCommit = head,
            findingFingerprint = finding.fingerprint,
            provingId = provingId,
            patchDigest = Fingerprints.sha256(canonicalPatch),
            testDigest = Fingerprints.sha256(test.source.toByteArray()),
        )
        // The candidate's origin is on the record: the proposing actor says whether a model or the CI fake wrote it.
        val actor = if (provider.provenance.kind == ProvenanceKind.FAKE) "system:assay-ai-fake" else "system:assay-ai"
        val ledger = CandidateLedger.create(identity, "system:assay", at)
        val genesis = ledger.snapshot()
        val proposed = ledger.propose(1, actor, at)

        val originalBranch = git.run("symbolic-ref", "--quiet", "--short", "HEAD", allowed = setOf(0, 1)).text().trim().ifEmpty { null }
        val patchFile = Files.createTempFile("assay-candidate-", ".patch")
        val stamp = mapOf(
            "GIT_AUTHOR_NAME" to "Assay", "GIT_AUTHOR_EMAIL" to "assay@localhost.invalid", "GIT_AUTHOR_DATE" to at.toString(),
            "GIT_COMMITTER_NAME" to "Assay", "GIT_COMMITTER_EMAIL" to "assay@localhost.invalid", "GIT_COMMITTER_DATE" to at.toString(),
        )
        try {
            Files.write(patchFile, canonicalPatch)
            CandidateGitWorkspace(repo).prepare(identity, patchFile)
            Git(repo, stamp).run("commit", "-q", "-m", "Assay candidate ${identity.candidateId}: ${finding.ruleId}\n\nProposed fix for a scanner finding. Not applied until proof passes and a person approves.")
        } catch (failure: Throwable) {
            // Leave the repository as it was; no candidate has been recorded yet.
            git.run("reset", "-q", "--hard", "HEAD", allowed = setOf(0, 128))
            if (originalBranch != null) git.run("switch", "-q", originalBranch, allowed = setOf(0, 1, 128))
            else git.run("switch", "-q", "--detach", head, allowed = setOf(0, 1, 128))
            git.run("branch", "-D", identity.fixBranch, allowed = setOf(0, 1, 128))
            throw failure
        } finally {
            Files.deleteIfExists(patchFile)
        }
        // Only now, with the fix commit in place, does the candidate exist.
        store.create(genesis)
        store.update(proposed, 1)
        val fixCommit = git.out("rev-parse", "HEAD")

        val plan = ProvingPlan(
            provingId = provingId,
            candidateId = identity.candidateId,
            runner = runner,
            testKind = kind,
            targetFiles = listOf(relative),
            testFile = runner.fileName,
            description = test.description,
            provenance = provider.provenance.kind.name,
            model = provider.provenance.model,
            promptVersion = test.meta.promptVersion,
        )
        OutputAmender.writeProvingTest(assayDir, provingId, runner.extension, test.source, plan.toJson())
        OutputAmender.writeEvidence(assayDir, index.runId, "${finding.fingerprint}.proposal.json", AiArtifacts.proposalJson(view, identity, proposal, plan, fixCommit))
        val entries = ProvingTestsBuilder.entries(store.list(), findings, OutputAmender.loadPlans(assayDir))
        OutputAmender.refreshProving(assayDir, entries, at)

        println(
            Json.stringify(
                Json.obj(
                    "candidateId" to Json.str(identity.candidateId),
                    "provingId" to Json.str(provingId),
                    "findingFingerprint" to Json.str(finding.fingerprint),
                    "fixBranch" to Json.str(identity.fixBranch),
                    "fixCommit" to Json.str(fixCommit),
                    "sourceCommit" to Json.str(head),
                    "patchDigest" to Json.str(identity.patchDigest),
                    "testDigest" to Json.str(identity.testDigest),
                    "runner" to Json.str(runner.wireName),
                    "scanner" to Json.str(finding.scanner.wireName),
                    "provenance" to Json.str(provider.provenance.kind.name),
                ),
            ),
        )
    }

    /**
     * Applies [diff] to the work tree and index, reads back git's own canonical diff (the form the
     * candidate identity is digested over), then restores the tree exactly. A patch that does not
     * apply is a typed AI failure, not a half-applied work tree.
     */
    private fun canonicalPatch(git: Git, diff: String): ByteArray {
        val file = Files.createTempFile("assay-proposal-", ".patch")
        try {
            Files.writeString(file, diff)
            if (git.run("apply", "--check", file.toString(), allowed = setOf(0, 1, 128)).exitCode != 0) {
                throw AiException("patch rejected: it does not apply to the audited commit", AiException.Kind.INVALID_RESPONSE)
            }
            git.run("apply", "--index", file.toString())
            val canonical = git.run("diff", "--cached", "--binary", "--full-index").bytes
            if (canonical.isEmpty()) throw AiException("patch rejected: it changes nothing", AiException.Kind.INVALID_RESPONSE)
            return canonical
        } finally {
            Files.deleteIfExists(file)
            git.run("reset", "-q", "--hard", "HEAD", allowed = setOf(0, 128))
        }
    }

    // ---- refresh / publish ------------------------------------------------------------------

    private fun refresh(options: Opts) {
        val assayDir = Path.of(options.required("--assay-dir"))
        val store = CandidateStore(Path.of(options.required("--store")))
        val (_, findings) = load(assayDir)
        val entries = ProvingTestsBuilder.entries(store.list(), findings, OutputAmender.loadPlans(assayDir))
        OutputAmender.refreshProving(assayDir, entries, options.optional("--at")?.let(Instant::parse) ?: Instant.now())
        println("proving tests: ${entries.size} (${entries.groupingBy { it.status }.eachCount()})")
    }

    private fun publishTree(options: Opts) {
        val publisher = GitBusPublisher(Path.of(options.required("--repo")), options.required("--branch"))
        val remote = options.optional("--remote") ?: "origin"
        val expected = when (val value = options.required("--expected-remote")) {
            "auto" -> publisher.observedRemoteHead(remote)
            "absent" -> null
            else -> value
        }
        val commit = publisher.publishV1(
            busRoot = Path.of(options.required("--tree")),
            remote = remote,
            expectedRemoteCommit = expected,
            indexRelativePath = ".assay/assay-index.v1.json",
            assayCommitPlaceholder = AssayOutputWriterV1.ASSAY_COMMIT_PLACEHOLDER,
            commitMessage = options.optional("--message") ?: "Assay output update",
        )
        println(commit)
    }

    // ---- helpers ----------------------------------------------------------------------------

    private var override: ModelProvider? = null

    private fun provider(options: Opts, env: Map<String, String>): ModelProvider =
        override ?: ProviderFactory.fromSpec(options.optional("--ai") ?: "off", env)
            ?: throw AiException("--ai off: nothing to ask. Use asom, cloud:<provider> or fake", AiException.Kind.NOT_CONFIGURED)

    private fun load(assayDir: Path): Pair<AssayIndexV1, List<Finding>> {
        val index = OutputAmender.readIndex(assayDir)
        val sarif = assayDir.toAbsolutePath().normalize().resolve(".assay/runs/${index.runId}/findings.sarif")
        require(Files.isRegularFile(sarif, LinkOption.NOFOLLOW_LINKS)) { "findings.sarif is missing for run ${index.runId}" }
        return index to Sarif.decodeCanonical(Files.readString(sarif))
    }

    private fun pick(findings: List<Finding>, reference: String): Finding {
        require(reference.matches(Regex("[0-9a-f]{12,64}"))) { "--finding must be a fingerprint (at least 12 hex characters)" }
        return findings.filter { it.fingerprint.startsWith(reference) }.singleOrNull() ?: error("no unique finding matches $reference")
    }

    /**
     * A source file as the model sees it: secret values masked, with the way back kept locally.
     * [findingValues] are the raw secret values on the finding's own lines (hashed for the proving test).
     */
    private class MaskedSource(val shown: String, val mapping: Map<String, String>, val findingValues: List<String>) {
        /** Restores masked secrets in context and removed lines; a diff that ADDS a placeholder is rejected. */
        fun unmask(diff: String): String = DiffParser.parse(diff).joinToString("\n", postfix = "\n") { (kind, line) ->
            if (kind == DiffLineKind.ADDED) {
                if ("{{ASSAY_MASKED_" in line) {
                    throw AiException("patch rejected: it would write a masked secret into the source", AiException.Kind.INVALID_RESPONSE)
                }
                line
            } else {
                mapping.entries.fold(line) { text, (placeholder, value) -> text.replace(placeholder, value) }
            }
        }
    }

    private val STRING_LITERAL = Regex("([\"'])((?:[^\"'\\\\\\n]|\\\\.){4,})\\1")
    private val PLACEHOLDER = Regex("\\{\\{ASSAY_MASKED_\\d+}}")

    private fun readSource(repo: Path, repoRelative: String, finding: Finding): MaskedSource {
        val realRepo = repo.toRealPath()
        val path = realRepo.resolve(repoRelative).normalize()
        require(repoRelative.split('/').none { it == ".." } && path.startsWith(realRepo)) { "finding path escapes the repository" }
        require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) { "$repoRelative is not a regular file at the audited commit" }
        // The lexical path must be the real path: a symlinked directory on the way could lead outside the checkout.
        require(path.toRealPath() == path) { "$repoRelative goes through a symlink" }
        require(Files.size(path) <= 64 * 1024) { "$repoRelative is larger than 64 KiB; the model is not shown files that large" }
        val (masked, mapping) = Redaction.maskSecrets(Files.readString(path))
        val table = LinkedHashMap(mapping)
        val lines = masked.split("\n").toMutableList()
        val values = linkedSetOf<String>()
        val first = (finding.location.startLine - 1).coerceIn(0, lines.size)
        val last = finding.location.endLine.coerceIn(first, lines.size)
        for (index in first until last) {
            // Whatever Redaction already masked on the finding's lines is a leaked value.
            PLACEHOLDER.findAll(lines[index]).forEach { table[it.value]?.let(values::add) }
            if (finding.scanner == Scanner.GITLEAKS) {
                // Gitleaks found something Redaction's patterns may not know: mask every string literal on its lines.
                lines[index] = STRING_LITERAL.replace(lines[index]) { m ->
                    val inner = m.groupValues[2]
                    if (inner.startsWith("{{ASSAY_MASKED_")) {
                        m.value
                    } else {
                        val placeholder = table.entries.firstOrNull { it.value == inner }?.key
                            ?: "{{ASSAY_MASKED_${table.size + 1}}}".also { table[it] = inner }
                        values += inner
                        m.groupValues[1] + placeholder + m.groupValues[1]
                    }
                }
            }
        }
        val shown = lines.joinToString("\n")
        require(!Redaction.containsSecret(shown)) { "$repoRelative still contains secret-like text after masking; it cannot be shown to a model" }
        return MaskedSource(shown, table, values.toList())
    }

    private class Opts(args: List<String>) {
        private val values = linkedMapOf<String, String>()
        init {
            var i = 0
            while (i < args.size) {
                require(args[i].startsWith("--")) { "unexpected argument '${args[i]}'" }
                require(i + 1 < args.size && !args[i + 1].startsWith("--")) { "missing value for ${args[i]}" }
                require(args[i] !in values) { "duplicate option ${args[i]}" }
                values[args[i]] = args[i + 1]
                i += 2
            }
        }
        fun required(name: String): String = values[name] ?: error("missing $name")
        fun optional(name: String): String? = values[name]
    }
}

/** Renders AI output as files. Every one names its source, model and prompt, and says it is advisory. */
object AiArtifacts {
    private fun banner(meta: AiMeta): String = when (meta.provenance.kind) {
        ProvenanceKind.FAKE -> "FAKE provider (CI only). Canned text, not model output."
        ProvenanceKind.LOCAL -> "AI-generated on a local model (${meta.provenance.providerId}: ${meta.provenance.model})."
        ProvenanceKind.CLOUD -> "AI-generated by a CLOUD model (${meta.provenance.providerId}: ${meta.provenance.model}). The finding text was sent to that provider."
    } + " Advisory only: it did not create, change or re-score this finding."

    private fun header(meta: AiMeta, fingerprint: String) =
        "<!-- assay-ai-artifact provenance=${meta.provenance.kind} provider=${meta.provenance.providerId} model=${meta.provenance.model} " +
            "promptVersion=${meta.promptVersion} promptSha256=${meta.promptSha256} finding=$fingerprint -->"

    fun explanationMarkdown(view: FindingView, explanation: Explanation): String =
        header(explanation.meta, view.fingerprint) + "\n# Explanation: ${view.ruleId}\n\n> ${banner(explanation.meta)}\n\n${explanation.markdown}\n"

    private fun metaJson(meta: AiMeta) = Json.obj(
        "provenance" to Json.str(meta.provenance.kind.name),
        "provider" to Json.str(meta.provenance.providerId),
        "model" to Json.str(meta.provenance.model),
        "promptVersion" to Json.str(meta.promptVersion),
        "promptSha256" to Json.str(meta.promptSha256),
        "notice" to Json.str(banner(meta)),
    )

    fun triageJson(view: FindingView, triage: Triage): String = Json.stringify(
        Json.obj(
            "schemaVersion" to Json.str("1.0.0"),
            "findingFingerprint" to Json.str(view.fingerprint),
            "scannerSeverity" to Json.str(view.severity.name),
            "suggestedSeverity" to (triage.suggestedSeverity?.let { Json.str(it.name) } ?: Json.nullValue),
            "effectiveSeverity" to Json.str(triage.effectiveSeverity.name),
            "exploitability" to Json.str(triage.exploitability),
            "note" to Json.str(triage.note),
            "ai" to metaJson(triage.meta),
        ),
        pretty = true,
    ) + "\n"

    fun proposalJson(view: FindingView, identity: CandidateIdentity, proposal: PatchProposal, plan: ProvingPlan, fixCommit: String): String =
        Json.stringify(
            Json.obj(
                "schemaVersion" to Json.str("1.0.0"),
                "findingFingerprint" to Json.str(view.fingerprint),
                "candidateId" to Json.str(identity.candidateId),
                "provingId" to Json.str(identity.provingId),
                "fixBranch" to Json.str(identity.fixBranch),
                "fixCommit" to Json.str(fixCommit),
                "patchDigest" to Json.str(identity.patchDigest),
                "testDigest" to Json.str(identity.testDigest),
                "files" to Json.arr(proposal.files.map { Json.str(it) }),
                "rationale" to Json.str(proposal.rationale),
                "runner" to Json.str(plan.runner.wireName),
                "ai" to metaJson(proposal.meta),
            ),
            pretty = true,
        ) + "\n"
}

internal fun CandidateRecord.isProposedByAi(): Boolean = events.any { it.actor.startsWith("system:assay-ai") }
