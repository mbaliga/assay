package dev.assay.prove

import dev.assay.Fingerprints
import org.w3c.dom.Element
import java.nio.file.Files
import java.nio.file.Path
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/** What one test run reported about the named test, read from the runner's structured XML, not its log. */
data class TestOutcome(
    val namedTestRan: Boolean,
    /** A real assertion failed. A crash, a compile error or a skipped test is NOT an assertion failure. */
    val assertionFailure: Boolean,
    /** Digest of the normalised outcomes (names and statuses, no timings or messages). */
    val resultDigest: String,
)

object JUnitResults {
    private const val MAX_FILES = 200
    private const val MAX_BYTES = 8L * 1024 * 1024

    /** Analyses every `*.xml` under [dir] for test cases whose class (or suite name) equals [testName]. */
    fun analyze(dir: Path, testName: String): TestOutcome {
        val files = if (Files.isDirectory(dir)) Files.list(dir).use { s -> s.filter { it.toString().endsWith(".xml") }.sorted().toList() } else emptyList()
        require(files.size <= MAX_FILES) { "too many result files" }
        val lines = mutableListOf<String>()
        var ran = false
        var assertion = false
        for (file in files) {
            require(Files.size(file) <= MAX_BYTES) { "result file is too large" }
            val doc = factory().newDocumentBuilder().parse(file.toFile())
            val cases = doc.getElementsByTagName("testcase")
            for (i in 0 until cases.length) {
                val case = cases.item(i) as Element
                val cls = case.getAttribute("classname")
                if (cls != testName) continue
                val name = case.getAttribute("name")
                val status = when {
                    case.getElementsByTagName("skipped").length > 0 -> "skipped"
                    case.getElementsByTagName("failure").length > 0 -> {
                        val type = (case.getElementsByTagName("failure").item(0) as Element).getAttribute("type")
                        if (isAssertionType(type)) { assertion = true; "assertion-failure" } else "failure:$type"
                    }
                    case.getElementsByTagName("error").length > 0 -> "error:" + (case.getElementsByTagName("error").item(0) as Element).getAttribute("type")
                    else -> "pass"
                }
                if (status != "skipped") ran = true
                lines += "$cls#$name=$status"
            }
        }
        lines.sort()
        return TestOutcome(ran, assertion, Fingerprints.sha256(lines.joinToString("\n").toByteArray(Charsets.UTF_8)))
    }

    private fun isAssertionType(type: String): Boolean {
        val last = type.substringAfterLast('.')
        return last == "AssertionError" || last == "AssertionFailedError" || last == "ComparisonFailure"
    }

    /** XXE-safe: no DTDs, no external entities. */
    private fun factory(): DocumentBuilderFactory = DocumentBuilderFactory.newInstance().apply {
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        isXIncludeAware = false
        isExpandEntityReferences = false
    }
}
