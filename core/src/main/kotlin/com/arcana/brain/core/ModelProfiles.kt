package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Everything Arcana needs to know about one installed model to use it right, as Ollama states it (`/api/show` and `/api/tags`): what it can do, which reasoning values it takes and its
 * default, the sampling its own Modelfile sets, its context, size and quantization, and the [digest] of its weights. Kept on disk and refreshed at every start, so the screens always work
 * from what the model really is, not from a guess.
 */
@Serializable
data class ModelProfile(
    val model: String,
    val digest: String = "",
    val capabilities: List<String> = emptyList(),
    val contextLength: Int = 0,
    val experts: Int = 0,
    val thinkingValues: List<String> = emptyList(),
    val thinkingDefault: String = "",
    val onLevel: String = "",
    /** The Modelfile's own `PARAMETER` lines (temperature, top_p, top_k, min_p, presence_penalty…): what applies when nothing is sent. */
    val parameters: Map<String, String> = emptyMap(),
    val size: String = "",
    val quantization: String = "",
    val syncedAt: String = "",
) {
    /** The reasoning levels this model takes, as the settings name them (`default`, `off`, `on`, `low`…). */
    val levels: List<String> get() = thinkOptions(thinkingValues)

    /** The first 12 characters of the weights' digest: enough to tell two builds of one tag apart. */
    val shortDigest: String get() = digest.removePrefix("sha256:").take(12)

    /** The sampling that applies when Arcana sends none, in words: the Modelfile's values, or Ollama's general ones. */
    fun samplingText(): String {
        val keys = listOf("temperature", "top_p", "top_k", "min_p", "presence_penalty", "frequency_penalty", "repeat_penalty", "seed")
        val own = keys.filter { it in parameters }.joinToString(" · ") { "$it ${parameters.getValue(it)}" }
        return if (own.isEmpty()) "Ollama's defaults (the model sets none): " + Sampling.OLLAMA_DEFAULTS.entries.joinToString(" · ") { "${it.key} ${it.value}" } else "the model's own: $own"
    }
}

/** What a synchronisation did: the profiles now, which models were read again, which went, which could not be read. */
data class ProfileSync(val profiles: Map<String, ModelProfile>, val refreshed: List<String>, val removed: List<String>, val failed: List<String>)

object ModelProfiles {
    /** Raised when what a profile holds (or how it is read) changes, so an older cache is read again instead of trusted. */
    const val SCHEMA = 1

    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }

    @Serializable
    private class File(val schema: Int = 0, val profiles: List<ModelProfile> = emptyList())

    fun load(file: Path): Map<String, ModelProfile> = runCatching {
        json.decodeFromString<File>(Files.readString(file)).takeIf { it.schema == SCHEMA }?.profiles?.associateBy { it.model }.orEmpty()
    }.getOrDefault(emptyMap())

    fun save(file: Path, profiles: Map<String, ModelProfile>) {
        runCatching {
            Files.createDirectories(file.parent)
            val tmp = file.resolveSibling(file.fileName.toString() + ".tmp")
            Files.writeString(tmp, json.encodeToString(File.serializer(), File(SCHEMA, profiles.values.sortedBy { it.model })))
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /** The profile of a model from its two answers. */
    fun profile(installed: InstalledModel, show: ModelShow, now: String = java.time.LocalDateTime.now().withNano(0).toString()) = ModelProfile(
        installed.name, installed.digest, show.capabilities, show.contextLength, show.experts, show.thinkingValues, show.thinkingDefault, show.onLevel, show.parameters,
        installed.traits.parameters, installed.traits.quantization, now,
    )

    /**
     * Brings [cached] up to date with what Ollama has installed: a model whose digest is the one cached is kept as it is (nothing asked), a new or changed one is read with `/api/show`, one that
     * is no longer installed is dropped. A model that cannot be read keeps its old profile if it had one. Throws [OllamaException] when Ollama cannot be reached (the cache then stays in use).
     */
    suspend fun sync(client: OllamaClient, cached: Map<String, ModelProfile>): ProfileSync {
        val installed = client.installed()
        val refreshed = ArrayList<String>(); val failed = ArrayList<String>()
        val out = LinkedHashMap<String, ModelProfile>()
        for (m in installed) {
            val old = cached[m.name]
            if (old != null && old.digest.isNotEmpty() && old.digest == m.digest) { out[m.name] = old.copy(size = m.traits.parameters, quantization = m.traits.quantization); continue }
            val shown = runCatching { client.show(m.name) }.getOrNull()
            // an empty answer (Ollama failed on it) is not a profile: the old one stays
            if (shown == null || (shown.capabilities.isEmpty() && shown.contextLength == 0 && shown.thinkingValues.isEmpty())) { failed += m.name; old?.let { out[m.name] = it }; continue }
            out[m.name] = profile(m, shown); refreshed += m.name
        }
        return ProfileSync(out, refreshed, cached.keys.filter { it !in out }, failed)
    }
}
