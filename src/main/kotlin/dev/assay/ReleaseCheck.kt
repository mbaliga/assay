package dev.assay

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.name

/**
 * What a pre-release check needs on top of raw scanner output, kept honest:
 *
 * - which APK variant MobSF scanned, and which of its findings a debug build causes by construction;
 * - which Gradle dependencies OSV-Scanner could not see (no lockfile, or a configuration that did not resolve);
 * - npm packages installed from a non-registry tarball, where a registry advisory may not describe what is installed.
 *
 * Every function here only adds properties to findings the four scanners produced. None creates, drops or moves a
 * finding, and none changes a fingerprint (the fingerprint covers scanner, rule, location and context only).
 * [SeverityPolicy] reads two of these properties to lower a severity; the reason is always written beside it.
 */
object ReleaseCheck {
    const val APK_VARIANT = "assay.apkVariant"
    const val EXPECTED_IN_DEBUG_BUILD = "assay.expectedInDebugBuild"
    const val PACKAGE_SOURCE = "assay.packageSource"
    const val VERSION_PAST_ADVISORY_RANGE = "assay.versionPastAdvisoryRange"
    const val SEVERITY_REASON = "assay.severityReason"
    const val PACKAGE_SOURCE_NOTE = "assay.packageSourceNote"

    /** MobSF rules a debug APK raises by construction: a debug build is debuggable. */
    val DEBUG_BUILD_RULES = setOf("app_is_debuggable")

    val APK_VARIANTS = setOf("release", "debug")

    // ---- APK variant ---------------------------------------------------------------------------------------------

    fun annotateApkVariant(findings: List<Finding>, variant: String?): List<Finding> {
        if (variant == null) return findings
        require(variant in APK_VARIANTS) { "apk variant must be release or debug" }
        return findings.map { f ->
            if (f.scanner != Scanner.MOBSF) return@map f
            val extra = mutableMapOf(APK_VARIANT to variant)
            if (variant == "debug" && f.ruleId in DEBUG_BUILD_RULES) {
                extra[EXPECTED_IN_DEBUG_BUILD] = "true"
                extra[SEVERITY_REASON] = "MobSF scanned a debug APK (the release build was not available), and every " +
                    "debug build is debuggable. Kept as SEV4 so it stays visible; it says nothing about the release build."
            }
            f.copy(properties = (f.properties + extra).toSortedMap())
        }
    }

    /**
     * A build can make several APKs that ship (another app module, a product flavour). MobSF scans one; the others
     * were not checked, so they are a gap until each is audited (the reusable workflow's apk input picks one).
     */
    fun otherApksGap(notScanned: List<String>): String? {
        if (notScanned.isEmpty()) return null
        val shown = notScanned.take(3).joinToString(", ")
        val more = if (notScanned.size > 3) " and ${notScanned.size - 3} more" else ""
        return "the build made more than one APK and MobSF scanned one; $shown$more ${if (notScanned.size == 1) "was" else "were"} " +
            "not checked (if only one of them ships, name it in the apk setting of .github/workflows/assay.yml; if more than " +
            "one ships, Assay scans one per run and this check stays incomplete)"
    }

    /**
     * Semgrep reports, in its SARIF, the checks it could not finish (a rule that timed out on a file, a file it ran out
     * of memory on) and still exits as if the scan were complete. Those files were not fully checked, so they are a gap.
     *
     * A syntax or lexical error is a gap too, naming the file, unless the file holds nothing any blocking rule looks
     * for. Semgrep quotes only part of what it could not parse: newer Kotlin syntax can make it skip the rest of a file
     * (a multi-dollar string) or a whole branch while quoting one line (a `when` guard), so the extent of a skip is
     * unknown. Its parser also stumbles on ordinary Kotlin now and then (a `->` or a `<` in real apps), and a file in
     * which no blocking rule's subject appears at all (no WebView, TLS, file-mode, PendingIntent, signing or admin-key
     * code) could not have produced a blocking finding, skipped part or not, so that file is no gap. A file that can't
     * be read is a gap.
     */
    fun semgrepGap(rawSarif: String?, root: Path): String? {
        val runs = rawSarif?.let { raw -> runCatching { Json.parse(raw).requireObject().value("runs") as? JsonValue.Arr }.getOrNull() }
            ?: return "Semgrep's report could not be read, so it is unknown whether every file was checked"
        val invocations = runs.values.mapNotNull { (it as? JsonValue.Obj)?.value("invocations") as? JsonValue.Arr }.flatMap { it.values }
            .mapNotNull { it as? JsonValue.Obj }
        val failed = invocations.any { it.boolOrNull("executionSuccessful") == false }
        val notes = invocations.flatMap { (it.value("toolExecutionNotifications") as? JsonValue.Arr)?.values.orEmpty() }
            .mapNotNull { it as? JsonValue.Obj }
            .map { n -> ((n.value("descriptor") as? JsonValue.Obj)?.stringOrNull("id").orEmpty()) to ((n.value("message") as? JsonValue.Obj)?.stringOrNull("text").orEmpty()) }
        val prefix = root.toAbsolutePath().normalize().toString().trimEnd('/') + "/"
        val parse = notes.filter { (id, _) -> id.equals("Syntax error", ignoreCase = true) || id.equals("Lexical error", ignoreCase = true) }
        val skipped = parse.map { (_, text) -> skippedRegion(text) }.map { it.removePrefix(prefix) }.distinct()
            .filter { file -> mayHideBlockingFinding(root, file) }
        val unfinished = notes.filterNot { it in parse }
        val unfinishedFiles = unfinished.mapNotNull { (_, text) -> SEMGREP_FILE.find(text)?.groupValues?.get(1)?.removePrefix(prefix) }.distinct()
        fun list(files: List<String>) = files.take(3).joinToString(", ") + if (files.size > 3) " and ${files.size - 3} more" else ""
        val parts = buildList {
            if (unfinishedFiles.isNotEmpty()) {
                add("Semgrep could not finish checking ${list(unfinishedFiles)} (it timed out or ran out of memory), so ${if (unfinishedFiles.size == 1) "that file was" else "those files were"} not fully checked")
            } else if (unfinished.isNotEmpty() || failed) {
                add("Semgrep reported that it could not finish part of the scan, so some files were not fully checked")
            }
            if (skipped.isNotEmpty()) {
                add("Semgrep could not read part of ${list(skipped)} (syntax it does not know), so the code it skipped there was not checked")
            }
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString("; ")
    }

    /**
     * Each Semgrep parse error for the log: where it is, how many lines Semgrep quoted and the start of the quoted
     * text (credentials redacted, cut short), so the syntax Semgrep does not know can be seen.
     */
    fun semgrepParseErrors(rawSarif: String, root: Path): List<String> = runCatching {
        val prefix = root.toAbsolutePath().normalize().toString().trimEnd('/') + "/"
        val runs = Json.parse(rawSarif).requireObject().value("runs") as? JsonValue.Arr ?: return emptyList()
        runs.values.mapNotNull { (it as? JsonValue.Obj)?.value("invocations") as? JsonValue.Arr }.flatMap { it.values }
            .mapNotNull { it as? JsonValue.Obj }
            .flatMap { (it.value("toolExecutionNotifications") as? JsonValue.Arr)?.values.orEmpty() }
            .mapNotNull { it as? JsonValue.Obj }
            .filter { n -> (n.value("descriptor") as? JsonValue.Obj)?.stringOrNull("id").orEmpty().let { it.equals("Syntax error", true) || it.equals("Lexical error", true) } }
            .map { n ->
                val text = (n.value("message") as? JsonValue.Obj)?.stringOrNull("text").orEmpty()
                val m = SEMGREP_PARSE.find(text)
                if (m == null) Redaction.sanitize(text.replace(prefix, "")).replace(Regex("\\s+"), " ").take(160)
                else {
                    val quoted = m.groupValues[2]
                    val where = Regex("""at line (.+?:\d+)""").find(text)?.groupValues?.get(1)?.removePrefix(prefix).orEmpty()
                    "$where (${quoted.lines().size} line(s) quoted): " + Redaction.sanitize(quoted).replace(Regex("\\s+"), " ").take(120)
                }
            }
    }.getOrElse { emptyList() }

    // What any blocking (ERROR) Kotlin, Java or JSON rule in rules/android-baseline.yml looks for. A file with none of
    // these could not have produced a blocking finding however much of it Semgrep skipped. Kept beside the rules:
    // sample-e2e checks every blocking rule's fixture contains one of them.
    val BLOCKING_SUBJECTS = Regex(
        "(?i)addJavascriptInterface|FileAccessFromFileURLs|checkServerTrusted|HostnameVerifier|onReceivedSslError|" +
            "\\.proceed\\(|loadUrl|MODE_WORLD_|debuggable|storePassword|keyPassword|FLAG_MUTABLE|PendingIntent|private_key|" +
            "service_?role|admin_?(?:api_?)?(?:key|secret)|master_?key|server_?(?:api_?)?key|secret_?key",
    )

    private fun mayHideBlockingFinding(root: Path, file: String): Boolean {
        if (file == "a file") return true
        val path = root.toAbsolutePath().normalize().resolve(file).normalize()
        if (!path.startsWith(root.toAbsolutePath().normalize())) return true
        val text = runCatching { Files.readString(path) }.getOrNull() ?: return true
        return BLOCKING_SUBJECTS.containsMatchIn(text)
    }

    /** The file of a Semgrep parse error ("Syntax error at line FILE:LINE: ..."), or "a file" when it names none. */
    private fun skippedRegion(text: String): String =
        SEMGREP_PARSE.find(text)?.groupValues?.get(1) ?: SEMGREP_PARSE_FILE.find(text)?.groupValues?.get(1) ?: "a file"

    private val SEMGREP_PARSE = Regex("""^(?:Syntax|Lexical) error at line (.+?):\d+:\s*\n\s*`([\s\S]*)` was unexpected\s*$""")
    private val SEMGREP_PARSE_FILE = Regex("""at line (\S+?):\d+""")

    private val SEMGREP_FILE = Regex(""" on (\S+?):(?:\s|$)""")

    /**
     * MobSF reports the APK's manifest even when it could not decompile the code (JADX failed or timed out), and
     * then its code analysis is missing or empty. An APK whose code was read always uses some Android API, so a
     * report with neither code findings nor Android API use is read as code that was not analysed: a gap.
     */
    /** Each top-level section of a MobSF report and how many entries it holds (names and counts only), for the log. */
    fun mobSfShape(report: String): String = runCatching {
        Json.parse(report).requireObject().values.toSortedMap().entries.joinToString(", ") { (key, value) ->
            val size = when (value) {
                is JsonValue.Obj -> (value.value("findings") as? JsonValue.Obj)?.values?.size?.let { "findings=$it" } ?: value.values.size.toString()
                is JsonValue.Arr -> value.values.size.toString()
                else -> "-"
            }
            "$key:$size"
        }
    }.getOrElse { "unreadable" }

    /** MobSF's own progress log from the report (status and any exception, one line each, cut short), for the log. */
    fun mobSfLogLines(report: String): List<String> = runCatching {
        val logs = Json.parse(report).requireObject().value("logs") as? JsonValue.Arr ?: return emptyList()
        logs.values.mapNotNull { it as? JsonValue.Obj }.map { entry ->
            val status = entry.stringOrNull("status").orEmpty()
            val exception = entry.stringOrNull("exception").orEmpty()
            (status + if (exception.isNotBlank()) " | $exception" else "").replace(Regex("[\\r\\n]+"), " ").take(200)
        }
    }.getOrElse { emptyList() }

    /** MobSF's manifest findings, one line each (rule, severity, title without markup), for the log. */
    fun mobSfManifestLines(report: String): List<String> = runCatching {
        val manifest = Json.parse(report).requireObject().value("manifest_analysis") as? JsonValue.Obj ?: return emptyList()
        val entries = (manifest.value("manifest_findings") as? JsonValue.Arr)?.values.orEmpty().mapNotNull { it as? JsonValue.Obj }
        entries.take(40).map { e ->
            listOf("rule", "severity", "title").joinToString(" | ") { k -> e.stringOrNull(k).orEmpty() }
                .replace(Regex("<[^>]{0,200}>"), " ").replace(Regex("\\s+"), " ").take(200)
        }
    }.getOrElse { emptyList() }

    fun mobSfCodeGap(report: String): String? {
        val root = runCatching { Json.parse(report).requireObject() }.getOrNull()
            ?: return "MobSF's report could not be read, so it is unknown whether the APK's code was analysed"
        val code = root.value("code_analysis") as? JsonValue.Obj
            ?: return "MobSF's report has no code analysis, so the APK's code was not checked"
        val findings = (code.value("findings") as? JsonValue.Obj)?.values.orEmpty()
        val api = when (val v = root.value("android_api")) {
            is JsonValue.Obj -> v.values.size
            is JsonValue.Arr -> v.values.size
            else -> 0
        }
        return if (findings.isEmpty() && api == 0) {
            "MobSF found no code to analyse in the APK (decompiling it probably failed or timed out), so the APK's code was not checked"
        } else {
            null
        }
    }

    /** The coverage gap a MobSF pass leaves when it did not scan the release APK; null when it did. */
    fun apkGap(variant: String?): String? = when (variant) {
        "release" -> null
        "debug" -> "MobSF scanned the debug APK, not the release APK, so the build that ships was not checked"
        else -> "which APK MobSF scanned was not stated, so the release build was not shown to be checked (pass --apk-variant release)"
    }

    /**
     * Gitleaks always honours a `.gitleaksignore` at the root it scans, whatever `--gitleaks-ignore-path` says, so a
     * repository that has one can hide secrets from the check. Nested ones are not read and leave no gap.
     */
    fun gitleaksIgnoreGap(repo: Path): String? =
        if (Files.exists(repo.resolve(".gitleaksignore"), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            "the repository has a .gitleaksignore at its root, which Gitleaks always honours, so secrets listed there " +
                "were not checked; delete it and record decisions in .assay-accepted-risk.json instead"
        } else {
            null
        }

    // ---- Gradle dependency coverage ------------------------------------------------------------------------------

    private val GRADLE_BUILD_FILES = listOf("settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts")
    private val SKIPPED_DIRS = setOf("build", "node_modules", ".git", ".gradle", ".idea")
    private val REPORT_LINE = Regex("""^(resolved|unresolved|failed|files)\t(:[A-Za-z0-9:_.\-]*)\t([A-Za-z0-9_]{1,200})\t(\d{1,9})$""")
    // Gradle's own list of the modules that ship, by path and folder relative to the root project.
    private val MODULE_LINE = Regex("""^module\t(:[A-Za-z0-9:_.\-]*)\t([A-Za-z0-9._/\-]{0,300})\t0$""")

    fun isGradleBuild(repo: Path): Boolean = GRADLE_BUILD_FILES.any { repo.resolve(it).isRegularFile() }

    /**
     * The folder of the Gradle build: [gradleDir] when given; otherwise the repository root when it is a Gradle build,
     * or android/ when only that is (React Native, Flutter, Capacitor). The workflow finds it the same way.
     */
    fun gradleRoot(repo: Path, gradleDir: String?): Path {
        if (!gradleDir.isNullOrBlank() && gradleDir != ".") {
            val dir = repo.resolve(gradleDir).normalize()
            require(dir.startsWith(repo.normalize())) { "the Gradle folder must be inside the repository" }
            return dir
        }
        if (isGradleBuild(repo)) return repo
        return listOf("android").map(repo::resolve).firstOrNull { isGradleBuild(it) } ?: repo
    }

    /**
     * True when a gradle.lockfile is somewhere in the repository. Gradle's verification metadata does not count: it
     * can cover a whole group by a trusted key and list none of its versions, so it says nothing about which
     * dependencies ship. OSV-Scanner still reads it, as an extra.
     */
    fun hasGradleLockfile(repo: Path): Boolean {
        var found = false
        Files.walkFileTree(
            repo,
            emptySet(),
            12,
            object : java.nio.file.SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult =
                    if (dir != repo && dir.name in SKIPPED_DIRS) java.nio.file.FileVisitResult.SKIP_SUBTREE
                    else java.nio.file.FileVisitResult.CONTINUE

                override fun visitFile(file: Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
                    if (attrs.isRegularFile && (file.name == "gradle.lockfile" || file.name == "buildscript-gradle.lockfile")) {
                        found = true
                        return java.nio.file.FileVisitResult.TERMINATE
                    }
                    return java.nio.file.FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: java.io.IOException): java.nio.file.FileVisitResult =
                    java.nio.file.FileVisitResult.CONTINUE
            },
        )
        return found
    }

    /**
     * Gaps in OSV-Scanner's view of a Gradle build. Each gap turns the audit PARTIAL: dependencies that were never
     * checked must not read as clean. [lockReport] is the TSV the lockfile step writes (rules/gradle/).
     */
    // An include statement: its arguments run to the closing parenthesis (which may be lines later) or, without
    // parentheses, to the end of the line and on through lines that end with a comma.
    private val INCLUDE_LINE = Regex("""(?m)^\s*include(?:Flat)?\b\s*(\((?:[^()]|\([^()]*\))*\)|[^\n]*(?:,[ \t]*\n[^\n]*)*)""")
    private val QUOTED = Regex("""["']([^"'\s]+)["']""")
    private val PROJECT_DIR = Regex("""project\(\s*["'](:[^"']+)["']\s*\)\.projectDir\s*=\s*(?:file|File)\(\s*["']([^"']+)["']""")

    /**
     * The shipping Gradle modules of [repo] (by path, ":" for the root) whose folder has no gradle.lockfile: the
     * application modules when there are any, otherwise every module. Modules come from
     * the settings file's include lines (with any projectDir override); a build with no included module is the root
     * alone. A module whose folder is missing counts as not covered: nothing shows its dependencies were checked.
     */
    fun modulesWithoutLockfile(repo: Path): List<String> {
        val settings = listOf("settings.gradle.kts", "settings.gradle").map(repo::resolve).firstOrNull { it.isRegularFile() }
        val text = settings?.let { runCatching { Files.readString(it) }.getOrNull() }.orEmpty()
        val overrides = PROJECT_DIR.findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
        val included = INCLUDE_LINE.findAll(text).flatMap { line -> QUOTED.findAll(line.groupValues[1]).map { it.groupValues[1] } }
            .map { if (it.startsWith(":")) it else ":$it" }
            .filter { it.length > 1 }
            .distinct().toList()
        val modules = if (included.isEmpty()) listOf(":" to repo) else included.map { path ->
            path to repo.resolve(overrides[path] ?: path.removePrefix(":").replace(':', '/')).normalize()
        }
        val inRepo = modules.filter { (_, dir) -> dir.startsWith(repo) }
        // What ships is the application (and dynamic-feature) modules: their release runtime classpath holds every
        // library module they use, which is what the lockfile step locks (rules/gradle/assay-lockfiles.init.gradle).
        // A build with no application module is a library, and every module counts.
        val shipping = inRepo.filter { (_, dir) -> isApplicationModule(dir) }.ifEmpty { inRepo }
        return shipping
            .filterNot { (_, dir) -> dir.resolve("gradle.lockfile").isRegularFile() }
            .map { it.first }
    }

    // Read from text, so it leans towards "application": a module that might be one must carry a lockfile. Convention
    // plugins (id("acme.android.application")) and version-catalog aliases match too. When the lockfile step ran,
    // Gradle's own list of modules (the report's module lines) is used instead of this.
    private val APPLICATION_PLUGIN = Regex("""(?i)android[._-]?application|dynamic[._-]?feature|\bapplicationId\b""")

    private fun isApplicationModule(dir: Path): Boolean = listOf("build.gradle.kts", "build.gradle").map(dir::resolve)
        .filter { it.isRegularFile() }
        .any { file -> runCatching { APPLICATION_PLUGIN.containsMatchIn(Files.readString(file)) }.getOrDefault(false) }

    fun gradleGaps(repo: Path, lockReport: Path?): List<String> {
        if (!isGradleBuild(repo)) return emptyList()
        val gaps = mutableListOf<String>()
        // Coverage is judged per module (strict review M1): one module's lockfile says nothing about another's
        // dependencies. Gradle's verification metadata never counts as coverage (see hasGradleLockfile).
        val reportLines = lockReport?.let { runCatching { Files.readAllLines(it) }.getOrNull() }?.filter { it.isNotBlank() }
        val gradleModules = reportLines?.mapNotNull { MODULE_LINE.matchEntire(it) }.orEmpty()
        val missing = when {
            // Gradle's own view of what ships, from the lockfile step; the settings-file reading is the fallback.
            gradleModules.isNotEmpty() -> gradleModules.filter { m ->
                val dir = repo.resolve(m.groupValues[2]).normalize()
                !dir.startsWith(repo.normalize()) || !dir.resolve("gradle.lockfile").isRegularFile()
            }.map { it.groupValues[1] }.distinct()
            else -> modulesWithoutLockfile(repo)
        }
        if (reportLines != null && reportLines.isEmpty()) {
            gaps += "Gradle dependency resolution did not run to the end, so it is unknown which dependencies were checked"
        }
        if (missing.isNotEmpty() && !hasGradleLockfile(repo)) {
            gaps += "the Gradle dependencies were not checked: no gradle.lockfile was committed or could be written " +
                "(commit lockfiles, or run the audit with resolve_dependencies)"
        } else if (missing.isNotEmpty()) {
            val shown = missing.take(5).joinToString(", ")
            val more = if (missing.size > 5) " and ${missing.size - 5} more" else ""
            gaps += "the Gradle dependencies of $shown$more were not checked: ${if (missing.size == 1) "that module has" else "those modules have"} " +
                "no gradle.lockfile (commit one for every module, or run the audit with resolve_dependencies)"
        }
        if (lockReport != null) {
            val lines = runCatching { Files.readAllLines(lockReport) }.getOrElse {
                return gaps + "the Gradle dependency resolution report could not be read, so it is unknown which dependencies were checked"
            }.filter { it.isNotBlank() }
            val parsed = lines.filterNot { MODULE_LINE.matches(it) }.map { REPORT_LINE.matchEntire(it) }
            if (parsed.any { it == null }) {
                return gaps + "the Gradle dependency resolution report is malformed, so it is unknown which dependencies were checked"
            }
            val vendored = parsed.filterNotNull().filter { it.groupValues[1] == "files" }.map { it.groupValues[2] }.distinct()
            if (vendored.isNotEmpty()) {
                gaps += "${vendored.take(5).joinToString(", ")} ${if (vendored.size == 1) "ships" else "ship"} jars or AARs added as files " +
                    "(vendored libraries), which no lockfile lists, so no advisory check read them"
            }
            val missing = parsed.filterNotNull().filter { it.groupValues[1] != "resolved" && it.groupValues[1] != "files" }
                .map { "${it.groupValues[2]} ${it.groupValues[3]}" }
                .distinct()
            if (missing.isNotEmpty()) {
                val shown = missing.take(5).joinToString(", ")
                val more = if (missing.size > 5) " and ${missing.size - 5} more" else ""
                gaps += "Gradle dependencies of $shown$more could not be resolved, so they were not checked"
            }
        }
        return gaps
    }

    // ---- npm packages from a non-registry tarball ----------------------------------------------------------------

    private val REGISTRY_PREFIXES = listOf("https://registry.npmjs.org/", "https://registry.yarnpkg.com/")
    private val NPM_LOCKFILES = setOf("package-lock.json", "npm-shrinkwrap.json")

    data class NpmLockEntry(val name: String, val version: String, val resolved: String)

    /** Packages in an npm lockfile whose `resolved` URL is not the public npm registry (a vendor CDN, a Git URL). */
    fun nonRegistryNpmEntries(lockfile: Path): List<NpmLockEntry> {
        val root = runCatching { Json.parse(Files.readString(lockfile)).requireObject() }.getOrNull() ?: return emptyList()
        fun entryOf(name: String, entry: JsonValue.Obj): NpmLockEntry? {
            val version = entry.stringOrNull("version") ?: return null
            val resolved = entry.stringOrNull("resolved") ?: return null
            return if (REGISTRY_PREFIXES.any { resolved.startsWith(it) }) null else NpmLockEntry(name, version, resolved)
        }
        // lockfileVersion 2 and 3: a flat "packages" map keyed by install path.
        root.objectOrNull("packages")?.let { packages ->
            return packages.values.mapNotNull { (key, value) ->
                val entry = value as? JsonValue.Obj ?: return@mapNotNull null
                if (!key.contains("node_modules/")) return@mapNotNull null
                entryOf(entry.stringOrNull("name") ?: key.substringAfterLast("node_modules/"), entry)
            }
        }
        // lockfileVersion 1: nested "dependencies" keyed by package name.
        val out = mutableListOf<NpmLockEntry>()
        fun walk(deps: JsonValue.Obj?, depth: Int) {
            if (deps == null || depth > 64) return
            deps.values.forEach { (name, value) ->
                val entry = value as? JsonValue.Obj ?: return@forEach
                entryOf(name, entry)?.let { out += it }
                walk(entry.objectOrNull("dependencies"), depth + 1)
            }
        }
        walk(root.objectOrNull("dependencies"), 0)
        return out
    }

    /** Lockfiles (relative to [repo]) that hold OSV findings and at least one non-registry package. */
    fun lockfilesNeedingAdvisories(findings: List<Finding>, repo: Path): List<String> =
        findings.asSequence()
            .filter { it.scanner == Scanner.OSV && Path.of(it.location.file).name in NPM_LOCKFILES }
            .map { it.location.file }
            .distinct()
            .filter { rel ->
                val path = repo.resolve(rel).normalize()
                path.startsWith(repo.normalize()) && path.isRegularFile() && nonRegistryNpmEntries(path).isNotEmpty()
            }
            .sorted()
            .toList()

    /**
     * Annotates OSV findings on non-registry npm packages. [advisoriesByLockfile] holds OSV-Scanner's own JSON output
     * for each lockfile (the full advisory records), or null where that second run failed.
     *
     * A finding is lowered only when all of this holds: OSV-Scanner's JSON ties the advisory to exactly one package of
     * that lockfile; the lockfile installs that package from a non-registry URL; the advisory's affected range for the
     * package names no fixed version in the registry (so the registry cannot say what is fixed); the advisory itself
     * states the last affected versions (`database_specific.last_known_affected_version_range` of `< X` or `<= X`); and
     * the installed version is past that bound. Anything less keeps the severity and says why.
     */
    const val BUILD_TOOL_METADATA = "assay.buildToolMetadata"

    /**
     * Gradle's verification metadata lists every artifact the build downloads, the Android Gradle Plugin and other build
     * tools included, not what the app ships; the shipping dependencies are checked through the lockfiles. An advisory
     * found only there is kept as SEV4, with the reason.
     */
    fun annotateBuildToolMetadata(findings: List<Finding>): List<Finding> = findings.map { f ->
        if (f.scanner == Scanner.OSV && (f.location.file == "gradle/verification-metadata.xml" || f.location.file.endsWith("/verification-metadata.xml"))) {
            f.with(
                BUILD_TOOL_METADATA to "true",
                SEVERITY_REASON to "Found only in Gradle's verification metadata, which lists the build's own tools as well as the app's " +
                    "libraries. The libraries the release ships are checked through the lockfiles, so this is kept as SEV4.",
            )
        } else {
            f
        }
    }

    fun annotateNonRegistryPackages(
        findings: List<Finding>,
        repo: Path,
        advisoriesByLockfile: Map<String, String?>,
    ): List<Finding> = findings.map { f ->
        if (f.scanner != Scanner.OSV || f.location.file !in advisoriesByLockfile) return@map f
        val lockfile = repo.resolve(f.location.file).normalize()
        val entries = nonRegistryNpmEntries(lockfile).associateBy { "${it.name}@${it.version}" }
        val raw = advisoriesByLockfile[f.location.file]
        if (entries.isEmpty()) return@map f
        if (raw == null) {
            return@map f.with(
                PACKAGE_SOURCE_NOTE to "This lockfile installs packages from outside the npm registry, and " +
                    "OSV-Scanner's advisory details could not be read, so severity is unchanged.",
            )
        }
        val matches = osvPackagesFor(raw, f.ruleId)
        val match = matches.singleOrNull()
            ?: return@map if (matches.any { "${it.name}@${it.version}" in entries }) {
                f.with(
                    PACKAGE_SOURCE_NOTE to "OSV-Scanner ties this advisory to more than one package in this lockfile, " +
                        "at least one installed from outside the npm registry, so severity is unchanged.",
                )
            } else {
                f // An advisory on a package installed from the npm registry: nothing to add.
            }
        val entry = entries["${match.name}@${match.version}"] ?: return@map f
        val source = entry.resolved.substringBefore('?').substringBefore('#')
        val bound = match.lastAffectedBound
        val past = bound != null && !match.registryHasFix && versionPast(entry.version, bound)
        if (past) {
            f.with(
                PACKAGE_SOURCE to source,
                VERSION_PAST_ADVISORY_RANGE to "true",
                SEVERITY_REASON to "${entry.name} ${entry.version} is installed from $source, not the npm registry. " +
                    "The advisory ${match.advisoryId} lists no patched npm release but states the affected versions are " +
                    "${bound!!.first} ${bound.second}; ${entry.version} is past that, so this is kept as SEV4.",
            )
        } else {
            f.with(
                PACKAGE_SOURCE to source,
                PACKAGE_SOURCE_NOTE to "Installed from outside the npm registry. Assay could not prove from the advisory " +
                    "that ${entry.version} is past the affected range, so severity is unchanged; check the vendor's own " +
                    "advisory and, if it is fixed, record that in .assay-accepted-risk.json.",
            )
        }
    }

    private fun Finding.with(vararg pairs: Pair<String, String>): Finding =
        copy(properties = (properties + pairs.map { (k, v) -> k to Redaction.sanitize(v) }).toSortedMap())

    data class OsvPackageMatch(
        val name: String,
        val version: String,
        val advisoryId: String,
        val registryHasFix: Boolean,
        val lastAffectedBound: Pair<String, String>?,
    )

    /** Packages in OSV-Scanner JSON output that carry an advisory whose id or alias is [ruleId]. */
    fun osvPackagesFor(raw: String, ruleId: String): List<OsvPackageMatch> {
        val root = runCatching { Json.parse(raw).requireObject() }.getOrNull() ?: return emptyList()
        val out = mutableListOf<OsvPackageMatch>()
        root.arrayOrNull("results")?.values.orEmpty().forEach { result ->
            (result as? JsonValue.Obj)?.arrayOrNull("packages")?.values.orEmpty().forEach { pkgValue ->
                val pkgObj = pkgValue as? JsonValue.Obj ?: return@forEach
                val pkg = pkgObj.objectOrNull("package") ?: return@forEach
                val name = pkg.stringOrNull("name") ?: return@forEach
                val version = pkg.stringOrNull("version") ?: return@forEach
                pkgObj.arrayOrNull("vulnerabilities")?.values.orEmpty().forEach { vulnValue ->
                    val vuln = vulnValue as? JsonValue.Obj ?: return@forEach
                    val id = vuln.stringOrNull("id") ?: return@forEach
                    val aliases = vuln.arrayOrNull("aliases")?.values.orEmpty().mapNotNull { it.stringOrNull() }
                    if (ruleId != id && ruleId !in aliases) return@forEach
                    val affected = vuln.arrayOrNull("affected")?.values.orEmpty()
                        .mapNotNull { it as? JsonValue.Obj }
                        .filter { it.objectOrNull("package")?.stringOrNull("name") == name }
                    val events = affected.flatMap { a ->
                        a.arrayOrNull("ranges")?.values.orEmpty().mapNotNull { it as? JsonValue.Obj }
                            .flatMap { r -> r.arrayOrNull("events")?.values.orEmpty().mapNotNull { it as? JsonValue.Obj } }
                    }
                    val hasFix = events.any { it.value("fixed") != null || it.value("last_affected") != null } ||
                        affected.any { a -> a.arrayOrNull("versions") != null }
                    val bounds = affected.mapNotNull { a ->
                        a.objectOrNull("database_specific")?.stringOrNull("last_known_affected_version_range")?.let(::parseBound)
                    }.distinct()
                    out += OsvPackageMatch(name, version, id, hasFix, bounds.singleOrNull())
                }
            }
        }
        return out.distinctBy { "${it.name}@${it.version}|${it.advisoryId}" }
    }

    /** `< 0.19.3` or `<= 0.19.2` (GitHub advisory wording); anything else is not a bound Assay will reason about. */
    fun parseBound(text: String): Pair<String, String>? {
        val m = Regex("""^\s*(<=|<)\s*v?(\d+(?:\.\d+){0,3})\s*$""").matchEntire(text) ?: return null
        return m.groupValues[1] to m.groupValues[2]
    }

    /** True when [installed] is outside `bound` (i.e. not covered by `< X` / `<= X`). Pre-release or odd versions: false. */
    fun versionPast(installed: String, bound: Pair<String, String>): Boolean {
        val a = numeric(installed) ?: return false
        val b = numeric(bound.second) ?: return false
        val cmp = compare(a, b)
        return if (bound.first == "<") cmp >= 0 else cmp > 0
    }

    private fun numeric(v: String): List<Int>? =
        Regex("""^v?(\d+(?:\.\d+){0,3})$""").matchEntire(v.trim())?.groupValues?.get(1)?.split('.')?.map { it.toInt() }

    private fun compare(a: List<Int>, b: List<Int>): Int {
        for (i in 0 until maxOf(a.size, b.size)) {
            val c = (a.getOrElse(i) { 0 }).compareTo(b.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }
}
