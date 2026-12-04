package com.arcana.brain.core.eval

import com.arcana.brain.core.ChatMessage
import com.arcana.brain.core.ModelStatus
import com.arcana.brain.core.OllamaClient
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray

/**
 * What happens before the first case of a model is timed: other models are unloaded (they would share the graphics memory and push part of this one onto the CPU), the model is
 * loaded with one tiny request (so the first case is not charged for loading it), and what Ollama then says about it is read: how much of it runs on the CPU and the context it has.
 */
object EvalPrepare {
    /** [cpuPercent]: the share of the model on the CPU (-1 = Ollama did not say); [context]: the context it was loaded with (0 = unknown); [error]: why it could not be loaded, if it could not. */
    class Ready(val cpuPercent: Int, val context: Int, val error: String? = null)

    /** [block], with a failure ignored, but never a cancel: an interrupted wait must end the run, not be swallowed. */
    private inline fun <T> quiet(block: () -> T): Result<T> = try { Result.success(block()) } catch (e: InterruptedException) { throw e } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }

    /**
     * Unloads every loaded model that is not in [keep] and waits until Ollama really lists them gone (it frees their memory a moment after the request, and
     * loading a big model into memory that is still taken fails with "model requires … but only … are available").
     */
    private suspend fun unloadOthers(client: OllamaClient, keep: Set<String>, note: (String) -> Unit): Boolean {
        val others = quiet { client.loadedModels() }.getOrNull().orEmpty().filter { l -> keep.none { ModelStatus.sameModel(l.name, it) } }
        if (others.isEmpty()) return false
        others.forEach { l -> note("unloading ${l.name} (it would share the memory)"); quiet { client.unloadModel(l.name) } }
        val until = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < until) {
            val still = quiet { client.loadedModels() }.getOrNull().orEmpty().any { l -> others.any { ModelStatus.sameModel(l.name, it.name) } }
            if (!still) return true
            kotlinx.coroutines.delay(500)
        }
        return true
    }

    /**
     * Gets [model] loaded with nothing else beside it but [keep] (a small embedding model, say; never the judge, which only grades at the end of a run and is loaded
     * then). A load that fails is tried once more after everything else is unloaded; if it still fails, [Ready.error] says why.
     */
    fun warm(client: OllamaClient, model: String, keep: Set<String>, note: (String) -> Unit = {}): Ready = runBlocking {
        val allowed = keep + model
        unloadOthers(client, allowed, note)
        note("loading $model…")
        val started = System.currentTimeMillis()
        fun load() = quiet { OllamaEvalModel(client).chat(listOf(ChatMessage.user("Reply with the word OK.")), JsonArray(emptyList())) }.exceptionOrNull()
        var failure = load()
        // a second try only makes sense when something else was holding memory
        if (failure != null && unloadOthers(client, setOf(model), note)) {
            note("could not load $model (${failure.message?.take(120)}): everything else is unloaded, trying once more")
            failure = load()
        }
        val now = quiet { client.loadedModels() }.getOrNull().orEmpty().firstOrNull { ModelStatus.sameModel(it.name, model) }
        val ready = Ready(now?.cpuPercent ?: -1, now?.context ?: 0, failure?.let { it.message ?: it.toString() })
        if (failure != null) note("⚠ $model could not be loaded: ${failure.message?.take(200)}")
        else note("$model is ready (${(System.currentTimeMillis() - started) / 1000}s)" + (if (ready.cpuPercent > 0) ": ${ready.cpuPercent}% of it runs on the CPU, so its times are slower than they could be" else ""))
        ready
    }

    /** Before the judge grades: the tested model is unloaded (and its memory really freed), so the judge, often as big, can load beside nothing. */
    fun makeRoom(client: OllamaClient, forModel: String, keep: Set<String> = emptySet(), note: (String) -> Unit = {}) { runBlocking { unloadOthers(client, keep + forModel, note) } }
}
