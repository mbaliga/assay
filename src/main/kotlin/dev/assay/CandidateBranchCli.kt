package dev.assay

import java.nio.file.Files
import java.nio.file.Path

/**
 * `bus-restore`, `candidate-persist`, `candidate-restore`: move the candidate store through the
 * internal bus branch. See [CandidateBranchStore] for the layout and what is (not) verified.
 */
object CandidateBranchCli {
    private val allowed = mapOf(
        "bus-restore" to setOf("--repo", "--branch", "--remote", "--into"),
        "candidate-persist" to setOf("--store", "--bus"),
        "candidate-restore" to setOf("--store", "--bus", "--from-branch", "--repo", "--remote"),
    )

    fun handles(command: String?): Boolean = command != null && command in allowed

    fun run(args: Array<String>) {
        require(args.isNotEmpty() && handles(args[0])) { "unsupported candidate branch command" }
        val options = Options(args.drop(1), allowed.getValue(args[0]))
        when (args[0]) {
            "bus-restore" -> {
                val into = Path.of(options.required("--into"))
                val tip = GitBusPublisher(Path.of(options.required("--repo")), options.required("--branch"))
                    .restoreTree(options.required("--remote"), into)
                if (tip == null) Files.createDirectories(into)
                println(tip ?: "absent")
            }
            "candidate-persist" -> {
                CandidateBranchStore.persist(Path.of(options.required("--store")), Path.of(options.required("--bus")))
                println("persisted")
            }
            "candidate-restore" -> {
                val store = Path.of(options.required("--store"))
                val bus = options.optional("--bus")
                val branch = options.optional("--from-branch")
                require((bus == null) != (branch == null)) { "exactly one of --bus or --from-branch is required" }
                if (bus != null) {
                    require(options.optional("--repo") == null && options.optional("--remote") == null) {
                        "--repo and --remote only apply with --from-branch"
                    }
                    CandidateBranchStore.restore(Path.of(bus), store)
                } else {
                    val temp = Files.createTempDirectory("assay-bus-restore-")
                    try {
                        val into = temp.resolve("bus")
                        val tip = GitBusPublisher(Path.of(options.required("--repo")), branch!!)
                            .restoreTree(options.required("--remote"), into)
                        if (tip == null) Files.createDirectories(into)
                        CandidateBranchStore.restore(into, store)
                    } finally {
                        Files.walk(temp).use { it.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
                    }
                }
                println("restored")
            }
        }
    }

    private class Options(args: List<String>, allowed: Set<String>) {
        private val values: Map<String, String>

        init {
            val parsed = linkedMapOf<String, String>()
            var index = 0
            while (index < args.size) {
                val name = args[index]
                require(name.startsWith("--")) { "unexpected argument '$name'" }
                require(name in allowed) { "unknown option $name" }
                require(index + 1 < args.size && !args[index + 1].startsWith("--")) { "missing value for $name" }
                require(name !in parsed) { "duplicate option $name" }
                parsed[name] = args[index + 1]
                index += 2
            }
            values = parsed
        }

        fun required(name: String): String = values[name] ?: error("missing $name")
        fun optional(name: String): String? = values[name]
    }
}
