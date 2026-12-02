package dev.assay

import java.io.File

/**
 * BUILD-SPEC rule 1 and rule 2, enforced on the source: only the scanner normalisers construct a
 * Finding; AI result types cannot carry one; and nothing except `candidate-proof` records proof.
 */
fun main() {
    var passed = 0
    fun test(name: String, body: () -> Unit) {
        body()
        passed++
        println("PASS $name")
    }

    val main = File("src/main/kotlin")
    val sources = main.walkTopDown().filter { it.extension == "kt" }.associate { it.relativeTo(main).path to it.readText() }
    check(sources.size > 30) { "sources not found (run from the repository root)" }

    // The normalisers: Scanner.kt (Gitleaks/Semgrep/OSV adapters), MobSf.kt (the MobSF report normaliser,
    // which the spec calls "MobSfExecution"), Sarif.kt (SARIF decoding of scanner output).
    val allowed = setOf("dev/assay/Scanner.kt", "dev/assay/MobSf.kt", "dev/assay/Sarif.kt")
    // A construction, not the class declaration `class Finding(` itself.
    val constructor = Regex("(?<!class )(?<![A-Za-z0-9_.])Finding\\(")

    test("no code outside the scanner normalisers constructs a Finding") {
        sources.forEach { (file, text) ->
            if (file !in allowed) {
                val code = text.lines().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") }.joinToString("\n")
                check(!constructor.containsMatchIn(code)) { "$file constructs a Finding" }
            }
        }
        check(allowed.all { f -> constructor.containsMatchIn(sources.getValue(f)) }) { "the allow-list is stale: a listed file no longer constructs a Finding" }
    }

    test("the AI and proving packages never construct a Finding and never write proof, approval or application") {
        sources.filterKeys { it.startsWith("dev/assay/ai/") || it.startsWith("dev/assay/prove/") }.forEach { (file, text) ->
            check(!constructor.containsMatchIn(text)) { "$file constructs a Finding" }
            listOf("recordProof(", ".approve(", ".reject(", ".apply(", "markStale(").forEach {
                check(it !in text) { "$file calls $it" }
            }
        }
    }

    test("only candidate-proof calls recordProof, and only the CLI calls approve/reject/apply") {
        listOf("recordProof(").forEach { call ->
            val callers = sources.filter { (file, text) -> call in text && file != "dev/assay/Candidate.kt" }.keys
            check(callers == setOf("dev/assay/CandidateCli.kt")) { "$call is called from $callers" }
        }
        listOf(".approve(", ".reject(", ".apply(").forEach { call ->
            val callers = sources.filter { (file, text) -> call in text && file != "dev/assay/Candidate.kt" && !text.contains("class CandidateLedger") }.keys
            check(callers.all { it == "dev/assay/CandidateCli.kt" }) { "$call is called from $callers" }
        }
    }

    test("no AI result type has a field of type Finding or a collection of them") {
        val types = listOf(
            "dev.assay.ai.Triage", "dev.assay.ai.Explanation", "dev.assay.ai.PatchProposal", "dev.assay.ai.ProvingTestSource",
            "dev.assay.ai.AiMeta", "dev.assay.ai.FindingView", "dev.assay.ai.Completion", "dev.assay.ai.AiProvenance",
        )
        val finding = Regex("dev\\.assay\\.Finding(?![A-Za-z0-9_])")
        types.forEach { name ->
            val type = Class.forName(name)
            type.declaredFields.forEach { field ->
                check(!finding.containsMatchIn(field.genericType.typeName)) { "$name.${field.name} carries a Finding" }
            }
            type.declaredMethods.forEach { method ->
                check(!finding.containsMatchIn(method.genericReturnType.typeName) || method.name == "of") { "$name.${method.name} returns a Finding" }
            }
        }
        // The advisor's tasks return only the advisory types above.
        Class.forName("dev.assay.ai.AiAdvisor").declaredMethods.filter { java.lang.reflect.Modifier.isPublic(it.modifiers) }.forEach { method ->
            check(!finding.containsMatchIn(method.genericReturnType.typeName)) { "AiAdvisor.${method.name} returns a Finding" }
        }
    }

    println("$passed finding-origin assertions passed")
}
