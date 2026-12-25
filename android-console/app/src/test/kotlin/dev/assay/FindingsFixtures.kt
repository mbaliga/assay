package dev.assay

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Builds engine-shaped `.assay/` documents for tests. The 70-finding SARIF is real published output. */
object FindingsFixtures {
    const val SOURCE = "cccbd69e61512f09ce96de52978b8d214219e2b3"

    fun sample70(): String = resource("findings/sample-70.sarif")

    private fun resource(name: String): String =
        checkNotNull(FindingsFixtures::class.java.classLoader!!.getResourceAsStream(name)).use { it.readBytes().toString(Charsets.UTF_8) }

    fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun results(sarif: String): List<JSONObject> {
        val array = JSONObject(sarif).getJSONArray("runs").getJSONObject(0).getJSONArray("results")
        return List(array.length()) { array.getJSONObject(it) }
    }

    /** The sample with every result whose position fails [keep] removed, plus [extra] synthetic ones. */
    fun sarif(keep: (Int) -> Boolean = { true }, extra: Int = 0): String {
        val root = JSONObject(sample70())
        val all = results(sample70())
        val out = JSONArray()
        all.forEachIndexed { i, r -> if (keep(i)) out.put(r) }
        repeat(extra) { n ->
            val copy = JSONObject(all[0].toString())
            copy.getJSONObject("partialFingerprints").put("assayFingerprint/v1", "%064x".format(n + 1))
            copy.put("ruleId", "synthetic-$n")
            copy.getJSONObject("properties").put("ruleId", "synthetic-$n")
            out.put(copy)
        }
        root.getJSONArray("runs").getJSONObject(0).put("results", out)
        return root.toString()
    }

    fun index(
        sarif: String?,
        runId: String,
        completeness: String = "COMPLETE",
        explanation: String? = null,
        count: Int? = null,
        digest: String? = null,
        toolVersion: String? = ReleaseVerdicts.MIN_ENGINE_VERSION,
    ): String {
        val files = JSONArray()
        if (sarif != null) {
            files.put(
                JSONObject().put("count", count ?: results(sarif).size).put("path", "findings.sarif").put("sha256", digest ?: sha256(sarif)),
            )
        }
        return JSONObject()
            .put("completeness", completeness).put("explanation", explanation ?: JSONObject.NULL)
            .put("findingFiles", files).put("finishedAt", "2026-11-04T03:56:05Z").put("runId", runId)
            .put("schemaVersion", "1.0.0").put("sourceCommit", SOURCE)
            .also { o -> if (toolVersion != null) o.put("tool", JSONObject().put("name", "assay").put("version", toolVersion)) }
            .toString()
    }

    /** One published run: a corrected commit and its provisional parent, as the engine publishes. */
    data class Run(val runId: String, val head: String, val indexJson: String?, val sarif: String?, val risk: String? = null)

    /** Serves `branch` with [runs] newest first: commits, the index and the SARIF at each commit's SHA. */
    fun dispatcher(runs: List<Run>, branch: String = "assay/output", repo: String = "octo/widget") = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.path.orEmpty()
            if (path.startsWith("/repos/$repo/commits?sha=")) {
                if (runs.isEmpty()) return MockResponse().setResponseCode(404).setBody("""{"message":"No commit found"}""")
                val commits = JSONArray()
                runs.forEach { run ->
                    commits.put(commit(run.head, "Assay output ${run.runId} $SOURCE"))
                    commits.put(commit("p" + run.head.drop(1), "Assay output ${run.runId} $SOURCE (provisional: assayCommit self-reference)"))
                }
                return MockResponse().setBody(commits.toString())
            }
            val ref = path.substringAfter("?ref=", "")
            val run = runs.firstOrNull { it.head == ref } ?: return MockResponse().setResponseCode(404).setBody("{}")
            return when {
                path.contains("/contents/.assay/assay-index.v1.json") -> run.indexJson?.let { MockResponse().setBody(it) } ?: MockResponse().setResponseCode(404).setBody("{}")
                path.contains("/contents/.assay/runs/${run.runId}/accepted-risk.v1.json") ->
                    run.risk?.let { MockResponse().setBody(it) } ?: MockResponse().setResponseCode(404).setBody("{}")
                path.contains("/contents/.assay/runs/${run.runId}/findings.sarif") -> run.sarif?.let { MockResponse().setBody(it) } ?: MockResponse().setResponseCode(404).setBody("{}")
                else -> MockResponse().setResponseCode(404).setBody("{}")
            }
        }

        private fun commit(sha: String, message: String) = JSONObject().put("sha", sha).put("commit", JSONObject().put("message", message))
    }

    fun sha(letter: Char) = letter.toString().repeat(40)
}
