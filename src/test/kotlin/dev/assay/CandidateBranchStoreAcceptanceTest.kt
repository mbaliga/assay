package dev.assay

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Candidate store carried through the internal bus branch, against a real local bare remote:
 * persist -> publish -> restore round trip, tamper detection, restoreTree safety, stale lease,
 * and the three CLI commands.
 */
fun main() {
    val base = Files.createTempDirectory("assay-candidate-branch-")
    val repository = base.resolve("source")
    val remote = base.resolve("audit.git")
    cbGit(base, "init", "-q", "-b", "main", repository.toString())
    cbGit(repository, "config", "user.email", "assay@example.invalid")
    cbGit(repository, "config", "user.name", "Assay Acceptance")
    Files.writeString(repository.resolve("README.md"), "source\n")
    cbGit(repository, "add", "README.md")
    cbGit(repository, "commit", "-q", "-m", "source")
    val sourceCommit = cbGit(repository, "rev-parse", "HEAD")
    cbGit(base, "init", "-q", "--bare", remote.toString())
    cbGit(repository, "remote", "add", "audit", remote.toString())
    val publisher = GitBusPublisher(repository)

    fun identity(seed: Char) = CandidateIdentity.create(
        sourceRepo = "mbaliga/example",
        sourceCommit = sourceCommit,
        findingFingerprint = seed.toString().repeat(64),
        provingId = "pt1-gitleaks-assay-rule-${seed.toString().repeat(16)}",
        patchDigest = "3".repeat(64),
        testDigest = "4".repeat(64),
    )

    val created = CandidateLedger.create(identity('a'), "system:assay", Instant.parse("2026-08-03T00:00:00Z")).snapshot()
    val proposed = CandidateLedger.create(identity('b'), "system:assay", Instant.parse("2026-08-03T00:00:00Z"))
        .propose(1, "human:reviewer", Instant.parse("2026-08-03T00:01:00Z"))
    val expected = listOf(created, proposed).sortedBy { it.identity.candidateId }

    fun sourceStore(): Path {
        val dir = Files.createTempDirectory(base, "store-")
        val store = CandidateStore(dir)
        store.create(created)
        store.create(proposed)
        return dir
    }

    fun newBus(): Path {
        val bus = Files.createTempDirectory(base, "bus-").resolve("bus")
        BusWriter(bus).publish(
            sourceRepo = "mbaliga/example",
            sourceCommit = sourceCommit,
            findings = emptyList(),
            now = Instant.parse("2026-08-03T12:00:00Z"),
        )
        return bus
    }

    // (a) round trip
    val bus = newBus()
    CandidateBranchStore.persist(sourceStore(), bus)
    check(Files.isRegularFile(bus.resolve("candidates/manifest.sha256")))
    check(Files.readString(bus.resolve("candidates/manifest.sha256")).lines().filter { it.isNotBlank() }.size == 2)
    val first = publisher.publish(bus, "audit", null, sourceCommit)
    check(cbGit(repository, "show", "$first:candidates/manifest.sha256").contains(".json"))
    val restoredBus = base.resolve("restored-bus")
    check(publisher.restoreTree("audit", restoredBus) == first)
    check(Files.readString(restoredBus.resolve("index.json")) == Files.readString(bus.resolve("index.json")))
    val restoredStoreDir = base.resolve("restored-store")
    CandidateBranchStore.restore(restoredBus, restoredStoreDir)
    check(CandidateStore(restoredStoreDir).list() == expected) { "restored records differ" }
    CandidateBranchStore.persist(restoredStoreDir, restoredBus) // idempotent re-persist replaces candidates/
    check(CandidateStore(restoredStoreDir).list() == expected)
    println("PASS persist -> publish -> restore round trip keeps records equal")

    // persist refuses to wipe an existing candidates/ with an empty store
    val emptyStore = Files.createTempDirectory(base, "empty-")
    check(runCatching { CandidateBranchStore.persist(emptyStore, restoredBus) }.exceptionOrNull()?.message!!.contains("empty candidate store"))
    check(Files.isDirectory(restoredBus.resolve("candidates")))
    // a missing candidates/ restores an empty store
    val noCandidatesBus = newBus()
    val noStore = base.resolve("no-candidates-store")
    CandidateBranchStore.restore(noCandidatesBus, noStore)
    check(CandidateStore(noStore).list().isEmpty())
    println("PASS empty store never wipes candidates/, absent candidates/ restores empty")

    // (b) tamper detection
    fun copyTree(from: Path): Path {
        val to = Files.createTempDirectory(base, "tamper-").resolve("bus")
        Files.walk(from).use { stream ->
            stream.forEach { path ->
                val target = to.resolve(from.relativize(path).toString())
                if (Files.isDirectory(path)) Files.createDirectories(target) else Files.copy(path, target)
            }
        }
        return to
    }

    fun rehash(candidates: Path) {
        val lines = Files.list(candidates).use { it.toList() }
            .filter { it.fileName.toString().startsWith("cand1-") }
            .map { it.fileName.toString() }.sorted()
            .map { name ->
                val bytes = Files.readAllBytes(candidates.resolve(name))
                "$name ${Fingerprints.sha256(bytes)} ${bytes.size}"
            }
        Files.writeString(candidates.resolve("manifest.sha256"), lines.joinToString("\n", postfix = "\n"))
    }

    fun expectFailure(label: String, fragment: String, mutate: (candidates: Path) -> Unit): String {
        val copy = copyTree(restoredBus)
        mutate(copy.resolve("candidates"))
        val storeDir = base.resolve("tamper-store-${System.nanoTime()}")
        val failure = runCatching { CandidateBranchStore.restore(copy, storeDir) }.exceptionOrNull()
        check(failure != null) { "$label: restore unexpectedly succeeded" }
        check(failure.message!!.contains(fragment)) { "$label: wrong message: ${failure.message}" }
        check(!Files.exists(storeDir) || Files.list(storeDir).use { it.toList() }.isEmpty()) { "$label: store not left empty" }
        return failure.message!!
    }

    val firstId = expected.first().identity.candidateId
    val messages = mutableSetOf<String>()
    messages += expectFailure("flipped byte", "digest mismatch") { dir ->
        val file = dir.resolve("$firstId.json")
        val bytes = Files.readAllBytes(file)
        bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 1).toByte()
        Files.write(file, bytes)
    }.substringBefore(':')
    messages += expectFailure("deleted manifest line", "unlisted file") { dir ->
        val manifest = dir.resolve("manifest.sha256")
        Files.writeString(manifest, Files.readString(manifest).lines().filter { it.isNotBlank() }.drop(1).joinToString("\n", postfix = "\n"))
    }.substringBefore(':')
    messages += expectFailure("unlisted file", "unlisted file") { dir ->
        Files.writeString(dir.resolve("extra.txt"), "x")
    }.substringBefore(':')
    messages += expectFailure("missing file", "listed candidate file is missing") { dir ->
        Files.delete(dir.resolve("$firstId.json"))
    }.substringBefore(':')
    messages += expectFailure("missing manifest", "manifest.sha256 is missing") { dir ->
        Files.delete(dir.resolve("manifest.sha256"))
    }.substringBefore(':')
    messages += expectFailure("malformed manifest", "malformed") { dir ->
        Files.writeString(dir.resolve("manifest.sha256"), "garbage\n")
    }.substringBefore(':')
    messages += expectFailure("size mismatch", "size mismatch") { dir ->
        val manifest = dir.resolve("manifest.sha256")
        val lines = Files.readString(manifest).lines().filter { it.isNotBlank() }.toMutableList()
        val parts = lines[0].split(' ')
        lines[0] = "${parts[0]} ${parts[1]} ${parts[2].toLong() + 1}"
        Files.writeString(manifest, lines.joinToString("\n", postfix = "\n"))
    }.substringBefore(':')
    messages += expectFailure("broken hash chain", "failed validation") { dir ->
        val file = dir.resolve("${proposed.identity.candidateId}.json")
        Files.writeString(file, Files.readString(file).replace("human:reviewer", "human:mallory"))
        rehash(dir)
    }.substringBefore(':')
    messages += expectFailure("renamed file", "does not match its candidateId") { dir ->
        val other = expected.last().identity.candidateId
        // file content of one candidate under the other's name, manifest re-hashed to match
        Files.copy(dir.resolve("$other.json"), dir.resolve("$firstId.json"), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        rehash(dir)
    }.substringBefore(':')
    val linkProbe = runCatching { Files.createSymbolicLink(base.resolve("probe-link"), base.resolve("probe-target")) }
    if (linkProbe.isSuccess) {
        messages += expectFailure("symlink", "symlink in candidates/") { dir ->
            val file = dir.resolve("$firstId.json")
            val outside = Files.createTempFile(base, "outside-", ".json")
            Files.writeString(outside, Files.readString(file))
            Files.delete(file)
            Files.createSymbolicLink(file, outside)
        }.substringBefore(':')
    } else {
        println("SKIP symlink tamper case unsupported")
    }
    check(messages.size >= 9) { "tamper failures are not distinct: $messages" }

    // byte flipped ON the branch, then restored through the CLI's --from-branch path
    run {
        val onBranch = copyTree(restoredBus)
        val file = onBranch.resolve("candidates/$firstId.json")
        val bytes = Files.readAllBytes(file)
        bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 1).toByte()
        Files.write(file, bytes)
        val tampered = publisher.publish(onBranch, "audit", first, sourceCommit)
        val failure = runCatching {
            CandidateBranchCli.run(arrayOf("candidate-restore", "--store", base.resolve("branch-tamper-store").toString(),
                "--from-branch", "assay/audit", "--repo", repository.toString(), "--remote", "audit"))
        }.exceptionOrNull()
        check(failure != null && failure.message!!.contains("digest mismatch")) { "branch tamper: $failure" }
        check(!Files.exists(base.resolve("branch-tamper-store")) || Files.list(base.resolve("branch-tamper-store")).use { it.toList() }.isEmpty())
        // put the good tree back so later steps have a clean tip
        val repaired = publisher.publish(restoredBus, "audit", tampered, sourceCommit)
        check(publisher.restoreTree("audit", base.resolve("repaired")) == repaired)
    }
    println("PASS tamper detection: ${messages.size} distinct failures, store left empty")

    // (c) restoreTree: absent -> null; present -> tip; caller repo untouched
    val absentPublisher = GitBusPublisher(repository, "assay/never-published")
    val absentTarget = base.resolve("absent-restore")
    check(absentPublisher.restoreTree("audit", absentTarget) == null)
    check(!Files.exists(absentTarget))
    val statusBefore = cbGit(repository, "status", "--porcelain=v1", "--untracked-files=all")
    val headBefore = cbGit(repository, "rev-parse", "HEAD")
    val indexBefore = cbGit(repository, "ls-files", "-s")
    val tipNow = cbGit(repository, "ls-remote", "audit", "refs/heads/assay/audit").substringBefore('\t')
    val target = base.resolve("restore-clean")
    check(publisher.restoreTree("audit", target) == tipNow)
    check(cbGit(repository, "status", "--porcelain=v1", "--untracked-files=all") == statusBefore)
    check(statusBefore.isEmpty() && cbGit(repository, "rev-parse", "HEAD") == headBefore && cbGit(repository, "ls-files", "-s") == indexBefore)
    check(runCatching { publisher.restoreTree("audit", target) }.exceptionOrNull()?.message!!.contains("not empty"))
    println("PASS restoreTree: null for absent branch, tip for present, caller work tree and index untouched")

    // restoreTree rejects a symlink and a submodule-like entry on the branch
    if (linkProbe.isSuccess) {
        val evilBus = copyTree(restoredBus)
        Files.createSymbolicLink(evilBus.resolve("link"), Path.of("index.json"))
        val evilBranch = GitBusPublisher(repository, "assay/evil")
        // publish() refuses symlinks, so build the commit by hand with plumbing
        val blob = cbGit(repository, "hash-object", "-w", "--stdin", input = "target").trim()
        val tree = cbGit(repository, "mktree", input = "120000 blob $blob\tlink\n").trim()
        val commit = cbGit(repository, "commit-tree", tree, "-m", "evil").trim()
        cbGit(repository, "push", "audit", "$commit:refs/heads/assay/evil")
        val failure = runCatching { evilBranch.restoreTree("audit", base.resolve("evil-restore")) }.exceptionOrNull()
        check(failure != null && failure.message!!.contains("non-regular entry")) { "symlink branch: $failure" }
        check(!Files.exists(base.resolve("evil-restore").resolve("link")))
        check(runCatching { evilBranch.publish(evilBus, "audit", commit, sourceCommit) }.isFailure)
    }

    // (d) stale lease still rejected with candidates/ present
    val before = publisher.observedRemoteHead("audit")
    val stale = runCatching { publisher.publish(bus, "audit", first, sourceCommit) }
    check(stale.isFailure)
    check(publisher.observedRemoteHead("audit") == before)
    println("PASS stale publication lease is still rejected with candidates/ present")

    // (e) CLI round trip
    fun capture(args: Array<String>): List<String> {
        val buffer = ByteArrayOutputStream()
        val original = System.out
        System.setOut(PrintStream(buffer, true, "UTF-8"))
        try {
            CandidateBranchCli.run(args)
        } finally {
            System.setOut(original)
        }
        return buffer.toString("UTF-8").lines().filter { it.isNotBlank() }
    }
    check(CandidateBranchCli.handles("bus-restore") && CandidateBranchCli.handles("candidate-persist") &&
        CandidateBranchCli.handles("candidate-restore") && !CandidateBranchCli.handles("candidate-list") && !CandidateBranchCli.handles(null))
    val cliBus = base.resolve("cli-bus")
    val out = capture(arrayOf("bus-restore", "--repo", repository.toString(), "--branch", "assay/audit", "--remote", "audit", "--into", cliBus.toString()))
    check(out.last() == publisher.observedRemoteHead("audit")) { "bus-restore output: $out" }
    check(capture(arrayOf("bus-restore", "--repo", repository.toString(), "--branch", "assay/nothing-here", "--remote", "audit", "--into", base.resolve("cli-absent").toString())).last() == "absent")
    val cliStore = base.resolve("cli-store")
    capture(arrayOf("candidate-restore", "--store", cliStore.toString(), "--bus", cliBus.toString()))
    check(CandidateStore(cliStore).list() == expected)
    val cliStore2 = base.resolve("cli-store-2")
    capture(arrayOf("candidate-restore", "--store", cliStore2.toString(), "--from-branch", "assay/audit", "--repo", repository.toString(), "--remote", "audit"))
    check(CandidateStore(cliStore2).list() == expected)
    // advance one candidate in the store, persist through the CLI, and publish the result
    val advanced = CandidateLedger.create(identity('c'), "system:assay", Instant.parse("2026-08-04T00:00:00Z")).snapshot()
    CandidateStore(cliStore).create(advanced)
    capture(arrayOf("candidate-persist", "--store", cliStore.toString(), "--bus", cliBus.toString()))
    val cliTip = publisher.publish(cliBus, "audit", publisher.observedRemoteHead("audit"), sourceCommit)
    val cliStore3 = base.resolve("cli-store-3")
    capture(arrayOf("candidate-restore", "--store", cliStore3.toString(), "--from-branch", "assay/audit", "--repo", repository.toString(), "--remote", "audit"))
    check(CandidateStore(cliStore3).list().size == 3 && publisher.observedRemoteHead("audit") == cliTip)
    check(runCatching { capture(arrayOf("bus-restore", "--repo", "x", "--repo", "y", "--branch", "b", "--remote", "r", "--into", "i")) }.exceptionOrNull()?.message!!.contains("duplicate option"))
    check(runCatching { capture(arrayOf("candidate-persist", "--store")) }.exceptionOrNull()?.message!!.contains("missing value"))
    check(runCatching { capture(arrayOf("candidate-restore", "--store", "s", "--bus", "b", "--from-branch", "x")) }.exceptionOrNull()?.message!!.contains("exactly one"))
    println("PASS CLI bus-restore / candidate-persist / candidate-restore round trip with strict options")
}

private fun cbGit(dir: Path, vararg args: String, input: String? = null): String {
    val process = ProcessBuilder(listOf("git", "-C", dir.toString()) + args).redirectErrorStream(true).start()
    if (input != null) process.outputStream.use { it.write(input.toByteArray()) } else process.outputStream.close()
    val output = process.inputStream.use { it.readAllBytes() }.toString(Charsets.UTF_8).trim()
    check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { "git ${args.toList()} failed: $output" }
    return output
}
