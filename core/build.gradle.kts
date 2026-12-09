import java.io.File
import java.security.MessageDigest

plugins {
    // Apply the shared build logic from a convention plugin.
    // The shared code is located in `buildSrc/src/main/kotlin/kotlin-jvm.gradle.kts`.
    id("buildsrc.convention.kotlin-jvm")
    // Apply Kotlin Serialization plugin from `gradle/libs.versions.toml`.
    alias(libs.plugins.kotlinPluginSerialization)
}

dependencies {
    // Apply the kotlinx bundle of dependencies from the version catalog (`gradle/libs.versions.toml`).
    implementation(libs.bundles.kotlinxEcosystem)
    implementation(libs.pdfbox)
    testImplementation(kotlin("test"))
    testImplementation(libs.kotlinxCoroutinesTest)
}

// The opt-in check against a real Ollama and a real vault (RealOllamaRetrievalCheck, docs/retrieval.md) is driven by environment variables, which Gradle does not see as inputs:
// without this it would be skipped as "up-to-date" and print nothing. With ARCANA_REAL_OLLAMA=1 the test task always runs.
tasks.withType<Test>().configureEach {
    if (System.getenv("ARCANA_REAL_OLLAMA") == "1") {
        outputs.upToDateWhen { false }
        // the output goes to a file; show its path (and that it ran) in the Gradle log
        doLast { println("Real Ollama check done: " + (System.getenv("ARCANA_CHECK_OUT") ?: "(ARCANA_CHECK_OUT not set)")) }
    }
}

// The code that ran, for the harness print of an eval run (HarnessPrint.build): the commit, and a short print of the changes when the tree is not clean. Written as a resource of the jar.
abstract class BuildInfo : DefaultTask() {
    @get:Input abstract val commit: Property<String>
    @get:Input abstract val diff: Property<String>
    @get:OutputDirectory abstract val dir: DirectoryProperty
    @TaskAction fun write() {
        val id = commit.get().trim().takeIf { it.length in 4..40 && !it.contains(' ') } ?: "dev"
        val mark = if (diff.get().isEmpty()) "" else "+" + MessageDigest.getInstance("SHA-256").digest(diff.get().toByteArray()).take(3).joinToString("") { "%02x".format(it) }
        val out = dir.get().asFile.also { it.mkdirs() }
        val file = File(out, "arcana-build.properties")
        val text = "build=$id$mark\n"
        if (!file.exists() || file.readText() != text) file.writeText(text)
    }
}
val buildInfo = tasks.register<BuildInfo>("buildInfo") {
    commit.set(providers.exec { commandLine("git", "rev-parse", "--short", "HEAD"); isIgnoreExitValue = true }.standardOutput.asText.orElse("dev"))
    diff.set(providers.exec { commandLine("git", "diff", "HEAD"); isIgnoreExitValue = true }.standardOutput.asText.orElse(""))
    dir.set(layout.buildDirectory.dir("generated/buildinfo"))
}
sourceSets.main { resources.srcDir(buildInfo.map { it.dir }) }
