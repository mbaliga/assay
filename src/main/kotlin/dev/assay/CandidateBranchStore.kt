package dev.assay

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Carries the candidate store (one `cand1-*.json` ledger per candidate, see [CandidateStore])
 * through the internal bus branch (`assay/audit`), so a hosted CI job with no disk between runs
 * can restore it at job start and persist it at job end.
 *
 * Layout inside the bus tree (this is the internal bus contract 1.1.0, not the external
 * `.assay/` shape):
 *
 *     candidates/<candidateId>.json   exact [CandidateCodec] text
 *     candidates/manifest.sha256      lines "<name> <sha256> <size>", sorted by name
 *
 * [persist] decodes and hash-chain validates every record (through [CandidateStore.list]) and
 * swaps `candidates/` for a fresh directory (temp dir, then move). An empty store is refused
 * when the bus already holds a `candidates/` directory, because that would silently erase the
 * branch's candidates (typical cause: the restore step was skipped). An empty store over a bus
 * without `candidates/` is a no-op.
 *
 * [restore] is fail-closed and verifies, before writing anything: manifest present and well
 * formed, every listed file present with matching sha256 and size, no unlisted file, no symlink
 * or subdirectory, size limits, canonical [CandidateCodec] text that decodes and passes
 * [CandidateLedger.validate], and file name equal to `candidateId`. A missing `candidates/`
 * means "no candidates yet" and yields an empty store.
 *
 * NOT detected: a whole-branch rollback or replacement by someone who can push to the branch.
 * A consistent older (or forged-but-self-consistent) `candidates/` directory with a matching
 * manifest passes every check here. The hash chain protects history inside one record (events
 * cannot be edited or reordered undetected) and the manifest protects against partial edits;
 * branch protection on the bus branch (no force-push, restricted writers) is the control for
 * everything else.
 */
object CandidateBranchStore {
    const val DIRECTORY = "candidates"
    const val MANIFEST = "manifest.sha256"

    private const val MAX_FILE_BYTES = 1_048_576L
    private const val MAX_FILES = 10_000
    private val NAME = Regex("cand1-[0-9a-f]{20}\\.json")

    fun persist(store: Path, bus: Path) {
        val busRoot = bus.toAbsolutePath().normalize()
        require(Files.isDirectory(busRoot, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(busRoot)) {
            "bus root must be a real directory"
        }
        val records = CandidateStore(store).list()
        val target = busRoot.resolve(DIRECTORY)
        val existing = Files.exists(target, LinkOption.NOFOLLOW_LINKS)
        if (records.isEmpty()) {
            require(!existing) {
                "refusing to persist an empty candidate store over an existing candidates/ directory"
            }
            return
        }
        require(records.size <= MAX_FILES) { "too many candidates" }
        if (existing) {
            require(!Files.isSymbolicLink(target) && Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
                "bus candidates path is not a real directory"
            }
        }

        val files = records.associate { it.identity.candidateId + ".json" to CandidateCodec.encode(it).toByteArray(Charsets.UTF_8) }
        files.forEach { (name, bytes) ->
            require(bytes.size.toLong() in 1..MAX_FILE_BYTES) { "candidate exceeds size limit: $name" }
        }
        val manifest = files.toSortedMap().entries.joinToString(separator = "\n", postfix = "\n") { (name, bytes) ->
            "$name ${Fingerprints.sha256(bytes)} ${bytes.size}"
        }

        val stage = busRoot.resolve(".candidates-stage-${UUID.randomUUID()}")
        val old = busRoot.resolve(".candidates-old-${UUID.randomUUID()}")
        var movedOld = false
        try {
            Files.createDirectory(stage)
            files.forEach { (name, bytes) -> Files.write(stage.resolve(name), bytes) }
            Files.write(stage.resolve(MANIFEST), manifest.toByteArray(Charsets.UTF_8))
            if (existing) {
                Files.move(target, old, StandardCopyOption.ATOMIC_MOVE)
                movedOld = true
            }
            try {
                Files.move(stage, target, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: Exception) {
                if (movedOld) {
                    Files.move(old, target, StandardCopyOption.ATOMIC_MOVE)
                    movedOld = false
                }
                throw e
            }
        } finally {
            deleteTree(stage)
            if (movedOld) deleteTree(old)
        }
    }

    fun restore(bus: Path, store: Path) {
        val busRoot = bus.toAbsolutePath().normalize()
        val storeRoot = store.toAbsolutePath().normalize()
        require(Files.isDirectory(busRoot, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(busRoot)) {
            "bus root must be a real directory"
        }
        val storeExisted = Files.exists(storeRoot, LinkOption.NOFOLLOW_LINKS)
        if (storeExisted) {
            require(Files.isDirectory(storeRoot, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(storeRoot)) {
                "candidate store is not a real directory"
            }
            Files.list(storeRoot).use { require(!it.findAny().isPresent) { "candidate store is not empty" } }
        }

        val verified = verify(busRoot.resolve(DIRECTORY))

        try {
            val candidateStore = CandidateStore(storeRoot)
            verified.forEach { candidateStore.create(it) }
        } catch (e: Exception) {
            if (storeExisted) {
                Files.list(storeRoot).use { it.toList() }.forEach(::deleteTree)
            } else {
                deleteTree(storeRoot)
            }
            throw e
        }
    }

    /** Returns decoded, validated records, or throws with a precise reason. Writes nothing. */
    private fun verify(directory: Path): List<CandidateRecord> {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return emptyList()
        require(!Files.isSymbolicLink(directory)) { "candidates/ is a symlink" }
        require(Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) { "candidates/ is not a directory" }

        val present = linkedSetOf<String>()
        Files.list(directory).use { stream ->
            stream.forEach { path ->
                val name = path.fileName.toString()
                require(!Files.isSymbolicLink(path)) { "symlink in candidates/: $name" }
                require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    "non-regular entry in candidates/: $name"
                }
                present += name
                require(present.size <= MAX_FILES + 1) { "candidates/ holds too many files" }
            }
        }
        require(MANIFEST in present) { "candidates/$MANIFEST is missing" }
        val manifestPath = directory.resolve(MANIFEST)
        require(Files.size(manifestPath) in 1..MAX_FILE_BYTES * 16) { "candidates manifest size rejected" }
        val manifestText = Files.readString(manifestPath)
        require(manifestText.endsWith("\n")) { "candidates manifest is malformed: missing trailing newline" }

        data class Listed(val sha: String, val size: Long)
        val listed = linkedMapOf<String, Listed>()
        var previous: String? = null
        manifestText.removeSuffix("\n").split('\n').forEachIndexed { index, line ->
            val parts = line.split(' ')
            require(parts.size == 3) { "candidates manifest is malformed at line ${index + 1}" }
            val (name, sha, sizeText) = parts
            require(NAME.matches(name)) { "candidates manifest lists an invalid file name at line ${index + 1}" }
            require(sha.matches(Regex("[0-9a-f]{64}"))) { "candidates manifest has an invalid digest at line ${index + 1}" }
            val size = sizeText.toLongOrNull()
            require(size != null && size in 1..MAX_FILE_BYTES && sizeText == size.toString()) {
                "candidates manifest has an invalid size at line ${index + 1}"
            }
            require(previous == null || previous!! < name) {
                "candidates manifest is not sorted or has duplicate entries at line ${index + 1}"
            }
            previous = name
            listed[name] = Listed(sha, size)
        }
        require(listed.size <= MAX_FILES) { "candidates manifest lists too many files" }

        (present - MANIFEST).forEach { name ->
            require(name in listed) { "unlisted file in candidates/: $name" }
        }
        val records = mutableListOf<CandidateRecord>()
        listed.forEach { (name, expected) ->
            val path = directory.resolve(name)
            require(name in present) { "listed candidate file is missing: $name" }
            val actualSize = Files.size(path)
            require(actualSize == expected.size) {
                "candidate file size mismatch: $name (manifest ${expected.size}, actual $actualSize)"
            }
            val bytes = Files.readAllBytes(path)
            require(Fingerprints.sha256(bytes) == expected.sha) { "candidate file digest mismatch: $name" }
            val text = bytes.toString(Charsets.UTF_8)
            val record = try {
                CandidateCodec.decode(text)
            } catch (e: Exception) {
                throw IllegalArgumentException("candidate file failed validation: $name: ${e.message}", e)
            }
            require(record.identity.candidateId + ".json" == name) {
                "candidate file name does not match its candidateId: $name"
            }
            require(CandidateCodec.encode(record) == text) { "candidate file is not canonical: $name" }
            records += record
        }
        return records
    }

    private fun deleteTree(path: Path) {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
        Files.walk(path).use { stream -> stream.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
    }
}
