package dev.assay.prove

import java.nio.file.Files
import java.nio.file.Path

/** The repository is not a kind the proving pipeline can run tests in. Reported, never guessed around. */
class ProvingUnsupported(message: String) : Exception(message)

/** Where a proving test goes, what it is called, and the command that runs just that test. */
data class TestTarget(
    val language: String,
    /** Repository-relative path of the test file. */
    val testPath: String,
    /** The name evidence is matched on: the test class (JUnit) or module (pytest) the result XML reports. */
    val testName: String,
    /** The command that runs only this test, as an argv list. The runner executes it with the network off. */
    val command: List<String>,
    /** Extra instructions for the model about the file it must write. */
    val constraints: String,
    /** Directory, relative to the repository root, where the command leaves its JUnit XML. */
    val junitDir: String,
)

object ProvingIds {
    /** `pt1-<scanner>-<rule slug>-<first 16 of the finding fingerprint>`, the contract's proving id. */
    fun derive(scannerWire: String, ruleId: String, fingerprint: String): String {
        require(fingerprint.matches(Regex("[0-9a-f]{64}"))) { "invalid fingerprint" }
        val slug = ruleId.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).trim('-').ifEmpty { "rule" }
        return "pt1-$scannerWire-$slug-${fingerprint.take(16)}"
    }

    fun className(fingerprint: String) = "ProvingTest${fingerprint.take(16)}"
}

object TestTargets {
    /** Chooses the test layout from the repository's build files and the finding's file. */
    fun detect(repo: Path, findingFile: String, fingerprint: String): TestTarget {
        val ext = findingFile.substringAfterLast('.', "")
        val cls = ProvingIds.className(fingerprint)
        val gradle = listOf("settings.gradle.kts", "settings.gradle").any { Files.exists(repo.resolve(it)) }
        return when {
            ext == "py" -> {
                val file = "test_${fingerprint.take(16)}.py"
                TestTarget(
                    "python", "tests/proving/$file", "tests.proving.test_${fingerprint.take(16)}",
                    listOf("python3", "-m", "pytest", "tests/proving/$file", "--junitxml", "junit/result.xml", "-p", "no:cacheprovider"),
                    "A pytest module with plain assert statements.",
                    junitDir = "junit",
                )
            }
            gradle && (ext == "kt" || ext == "java") -> {
                val module = findingFile.substringBefore("/src/", "").takeIf { findingFile.contains("/src/") && it.isNotEmpty() }
                val android = androidModule(repo, module)
                // With product flavours there is no testDebugUnitTest task, only one per flavour, so the proof could
                // never run. Say so before any model is called.
                if (android && hasFlavours(repo, module)) {
                    throw ProvingUnsupported("This module has product flavours; proving a fix there is not supported yet.")
                }
                val lang = if (ext == "java") "java" else "kotlin"
                val dir = (module?.let { "$it/" }.orEmpty()) + "src/test/${if (lang == "java") "java" else "kotlin"}/assayproving"
                val task = (module?.let { ":${it.replace('/', ':')}:" } ?: "") + if (android) "testDebugUnitTest" else "test"
                TestTarget(
                    lang, "$dir/$cls.$ext", "assayproving.$cls",
                    listOf("./gradlew", task, "--tests", "assayproving.$cls", "--offline", "--no-daemon"),
                    "Declare `package assayproving` and a class named exactly `$cls`, using JUnit 4 (org.junit.Test, org.junit.Assert).",
                    junitDir = (module?.let { "$it/" }.orEmpty()) + "build/test-results/" + if (android) "testDebugUnitTest" else "test",
                )
            }
            else -> throw ProvingUnsupported("No proving-test layout for a '$ext' finding in this repository.")
        }
    }

    private fun hasFlavours(repo: Path, module: String?): Boolean {
        val dir = module?.let { repo.resolve(it) } ?: repo
        return listOf("build.gradle.kts", "build.gradle").map { dir.resolve(it) }.filter { Files.isRegularFile(it) }
            .any { Regex("\\bproductFlavors\\b").containsMatchIn(Files.readString(it)) }
    }

    private fun androidModule(repo: Path, module: String?): Boolean {
        val dir = module?.let { repo.resolve(it) } ?: repo
        return listOf("build.gradle.kts", "build.gradle").map { dir.resolve(it) }.filter { Files.isRegularFile(it) }
            .any { Files.readString(it).contains("com.android") }
    }
}
