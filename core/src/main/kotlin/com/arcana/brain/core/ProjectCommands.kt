package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The commands that build, test and check a project, found from the files it already has (proposal 0016, phase 2): `package.json` scripts, `gradlew`, `pom.xml`, `Makefile`, `Cargo.toml`, `go.mod`,
 * `pyproject.toml` or `pytest.ini`. The model is told them when a Working folder is set (so it does not guess `npm test` in a Gradle project), and they are the commands a project allow rule would name.
 */
object ProjectCommands {
    /** The kinds, in the order they are told. */
    val KINDS = listOf("test", "build", "lint", "format", "typecheck")

    /** Kind to command line, the first recognised project type wins; empty when nothing is recognised. */
    fun detect(dir: Path): Map<String, String> {
        fun has(name: String) = Files.exists(dir.resolve(name))
        val out = LinkedHashMap<String, String>()
        if (has("package.json")) {
            val scripts = runCatching { (Json.parseToJsonElement(Files.readString(dir.resolve("package.json"))) as? JsonObject)?.get("scripts") as? JsonObject }.getOrNull()
            val runner = when { has("pnpm-lock.yaml") -> "pnpm"; has("yarn.lock") -> "yarn"; else -> "npm" }
            fun script(kind: String, vararg names: String) {
                val name = names.firstOrNull { scripts?.get(it) is JsonPrimitive } ?: return
                out[kind] = if (name == "test" && runner == "npm") "npm test" else "$runner run $name"
            }
            script("test", "test"); script("build", "build"); script("lint", "lint"); script("format", "format", "prettier"); script("typecheck", "typecheck", "tsc", "check-types")
            if (out.isNotEmpty()) return out
        }
        if (has("gradlew") || has("build.gradle") || has("build.gradle.kts")) {
            val g = if (has("gradlew")) "./gradlew" else "gradle"
            return linkedMapOf("test" to "$g test", "build" to "$g build")
        }
        if (has("pom.xml")) return linkedMapOf("test" to "mvn test", "build" to "mvn package")
        if (has("Cargo.toml")) return linkedMapOf("test" to "cargo test", "build" to "cargo build", "lint" to "cargo clippy", "format" to "cargo fmt")
        if (has("go.mod")) return linkedMapOf("test" to "go test ./...", "build" to "go build ./...", "lint" to "go vet ./...", "format" to "gofmt -l .")
        if (has("pyproject.toml") || has("pytest.ini") || has("setup.cfg") || has("tox.ini")) return linkedMapOf("test" to "python -m pytest")
        if (has("Makefile")) {
            val text = runCatching { Files.readString(dir.resolve("Makefile")) }.getOrDefault("")
            for (kind in listOf("test", "build", "lint", "format")) if (Regex("(?m)^$kind\\s*:").containsMatchIn(text)) out[kind] = "make $kind"
        }
        return out
    }

    /** `test: `npm test`; build: `npm run build``: the commands as one line for the prompt. */
    fun describe(commands: Map<String, String>): String = KINDS.filter { it in commands }.joinToString("; ") { "$it: `${commands[it]}`" }
}
