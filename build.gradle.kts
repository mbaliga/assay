import java.security.MessageDigest

plugins {
    kotlin("jvm") version "2.1.20"
    application
}

version = "1.1.0"

repositories { mavenCentral() }

dependencies {
    // Apache-2.0. Validates published documents against the ratified JSON Schemas at write time.
    implementation("com.networknt:json-schema-validator:1.5.6")
}

// Bundle the byte-identical schema mirror so the installed CLI can validate without a checkout.
tasks.processResources {
    from("schemas/integrations") { into("schemas/integrations") }
    from("schemas/journeys") { into("schemas/journeys") }
}

kotlin { jvmToolchain(17) }

application { mainClass.set("dev.assay.MainKt") }

// ---- Linux CLI tarball (WP7) -------------------------------------------------------------------------------
// The scanner pins are read from the reusable audit workflow, the single place they are declared, so the tarball's
// install-tools.sh can never drift from what CI verifies.
val toolPins = tasks.register("generateToolPins") {
    val workflow = file(".github/workflows/assay-audit.yml")
    val out = layout.buildDirectory.file("packaging/tool-pins.env")
    inputs.file(workflow)
    outputs.file(out)
    doLast {
        val text = workflow.readText()
        val keys = listOf("GITLEAKS_VERSION", "GITLEAKS_SHA256", "OSV_VERSION", "OSV_SHA256", "SEMGREP_VERSION")
        val lines = keys.map { key ->
            val match = Regex("(?m)^  $key: '([^']+)'").find(text) ?: error("$key is not pinned in assay-audit.yml")
            "$key=${match.groupValues[1]}"
        }
        out.get().asFile.also { it.parentFile.mkdirs() }.writeText(lines.joinToString("\n") + "\n")
    }
}

val linuxVersionFile = tasks.register("generateLinuxVersion") {
    val out = layout.buildDirectory.file("packaging/VERSION")
    val v = version.toString()
    inputs.property("version", v)
    outputs.file(out)
    doLast { out.get().asFile.also { it.parentFile.mkdirs() }.writeText("$v\n") }
}

tasks.register<Tar>("linuxTarball") {
    group = "distribution"
    description = "A self-contained Linux tarball of the CLI with the runner units and an installer."
    dependsOn("installDist", toolPins, linuxVersionFile)
    archiveBaseName.set("assay")
    archiveVersion.set(version.toString())
    archiveClassifier.set("linux")
    archiveExtension.set("tar.gz")
    compression = Compression.GZIP
    isReproducibleFileOrder = true
    isPreserveFileTimestamps = false
    val root = "assay-$version-linux"
    into(root) {
        from(layout.buildDirectory.dir("install/assay")) { exclude("bin/*.bat") }
        from("scripts/runner-preflight.sh") { into("bin") }
        from("packaging/linux/install.sh")
        from("packaging/linux/README-LINUX.md")
        from("packaging/linux/scripts") { into("scripts") }
        from(layout.buildDirectory.file("packaging/tool-pins.env")) { into("scripts") }
        from(layout.buildDirectory.file("packaging/VERSION"))
        from("ops") { into("ops") }
        from("rules") { into("rules") }
        from("docs/RUNNER-OPERATIONS.md") { into("docs") }
        from("docs/RUNNER-DECISION.md") { into("docs") }
        from("LICENSE")
    }
    eachFile {
        if (path.endsWith(".sh") || path.contains("/bin/")) permissions { unix("rwxr-xr-x") } else permissions { unix("rw-r--r--") }
    }
    doLast {
        val tar = archiveFile.get().asFile
        val digest = MessageDigest.getInstance("SHA-256").digest(tar.readBytes()).joinToString("") { "%02x".format(it) }
        File(tar.path + ".sha256").writeText("$digest  ${tar.name}\n")
    }
}

tasks.register<JavaExec>("acceptanceTest") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.assay.AcceptanceTestKt")
}

tasks.register<JavaExec>("candidateAcceptanceTest") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.assay.CandidateAcceptanceTestKt")
}

tasks.register<JavaExec>("candidatePersistenceAcceptanceTest") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.assay.CandidatePersistenceAcceptanceTestKt")
}

tasks.register<JavaExec>("candidateCliAcceptanceTest") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.assay.CandidateCliAcceptanceTestKt")
}

tasks.register<JavaExec>("gitBusPublisherAcceptanceTest") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.assay.GitBusPublisherAcceptanceTestKt")
}

tasks.register<JavaExec>("mobSfExecutionAcceptanceTest") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.assay.MobSfExecutionAcceptanceTestKt")
}

tasks.register<JavaExec>("integrationProjectionAcceptanceTest") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.assay.IntegrationProjectionAcceptanceTestKt")
}

tasks.register<JavaExec>("runnerPreflightAcceptanceTest") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.assay.RunnerPreflightAcceptanceTestKt")
}

tasks.register<JavaExec>("assayContractV1AcceptanceTest") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.assay.AssayContractV1AcceptanceTestKt")
}

tasks.register<JavaExec>("assayOutputPublisherAcceptanceTest") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.assay.AssayOutputPublisherAcceptanceTestKt")
}

tasks.register<JavaExec>("fonebrewExecutionAcceptanceTest") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.assay.FonebrewExecutionTestKt")
}

tasks.register<JavaExec>("auditAcceptanceTest") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.assay.AuditAcceptanceTestKt")
}

tasks.register<JavaExec>("aiAcceptanceTest") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.assay.AiAcceptanceTestKt")
}

tasks.register<JavaExec>("proveAcceptanceTest") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.assay.ProveAcceptanceTestKt")
}

tasks.register<JavaExec>("acceptedRiskAcceptanceTest") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.assay.AcceptedRiskAcceptanceTestKt")
}

tasks.register<JavaExec>("journeysAcceptanceTest") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.assay.JourneysAcceptanceTestKt")
}

tasks.register<JavaExec>("releaseCheckAcceptanceTest") {
    group = "verification"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.assay.ReleaseCheckAcceptanceTestKt")
}

tasks.named("check") {
    dependsOn(
        "acceptanceTest",
        "candidateAcceptanceTest",
        "candidatePersistenceAcceptanceTest",
        "candidateCliAcceptanceTest",
        "gitBusPublisherAcceptanceTest",
        "mobSfExecutionAcceptanceTest",
        "integrationProjectionAcceptanceTest",
        "runnerPreflightAcceptanceTest",
        "assayContractV1AcceptanceTest",
        "assayOutputPublisherAcceptanceTest",
        "fonebrewExecutionAcceptanceTest",
        "auditAcceptanceTest",
        "aiAcceptanceTest",
        "proveAcceptanceTest",
        "acceptedRiskAcceptanceTest",
        "journeysAcceptanceTest",
        "releaseCheckAcceptanceTest",
    )
}
