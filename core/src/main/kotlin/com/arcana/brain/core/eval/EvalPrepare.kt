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
    /** [cpuPercent]: the share of the model on the CPU (-1 = Ollama did not say); [context]: the context it was loaded with (0 = unknown). */
    class Ready(val cpuPercent: Int, val context: Int)

    /** [block], with a failure ignored, but never a cancel: an interrupted wait must end the run, not be swallowed. */
    private inline fun <T> quiet(block: () -> T): Result<T> = try { Result.success(block()) } catch (e: InterruptedException) { throw e } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }

    fun warm(client: OllamaClient, model: String, keep: Set<String>, note: (String) -> Unit = {}): Ready = runBlocking {
        val loaded = quiet { client.loadedModels() }.getOrNull().orEmpty()
        loaded.filter { l -> keep.none { ModelStatus.sameModel(l.name, it) } }.forEach { l -> note("unloading ${l.name} (it would share the memory)"); quiet { client.unloadModel(l.name) } }
        note("loading $model…")
        val started = System.currentTimeMillis()
        quiet { OllamaEvalModel(client).chat(listOf(ChatMessage.user("Reply with the word OK.")), JsonArray(emptyList())) }
        val now = quiet { client.loadedModels() }.getOrNull().orEmpty().firstOrNull { ModelStatus.sameModel(it.name, model) }
        val ready = Ready(now?.cpuPercent ?: -1, now?.context ?: 0)
        note("$model is ready (${(System.currentTimeMillis() - started) / 1000}s)" + (if (ready.cpuPercent > 0) ": ${ready.cpuPercent}% of it runs on the CPU, so its times are slower than they could be" else ""))
        ready
    }
}
