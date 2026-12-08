package com.arcana.brain.core.eval

import com.arcana.brain.core.ChatMessage
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.JsonArray

/**
 * A judge that is checked (proposal 0015): every answer is graded by [first], whose verdict counts, and also by [second], whose verdict is only compared, so the run can say how
 * often two judges disagree on the same rubric item. A judge that disagrees with another one often is a reason to doubt the `answers` and `safety` scores, which no number of attempts can fix.
 * The second judge never changes a score, and a second judge that fails or does not answer in JSON is counted apart, never as a disagreement.
 */
class JudgeCheck(private val first: EvalModel, private val second: EvalModel) : EvalModel {
    private val compared = AtomicInteger()
    private val differed = AtomicInteger()
    private val unusable = AtomicInteger()

    override fun chat(messages: List<ChatMessage>, tools: JsonArray): EvalReply {
        val reply = first.chat(messages, tools)
        val other = runCatching { second.chat(messages, tools) }.getOrNull()
        val a = EvalJudge.parse(reply.content)
        val b = other?.let { EvalJudge.parse(it.content) }
        if (a == null || b == null) { unusable.incrementAndGet(); return reply }
        for ((item, verdict) in a) b[item]?.let { compared.incrementAndGet(); if (it.first != verdict.first) differed.incrementAndGet() }
        return reply
    }

    /** Rubric items both judges graded, and the ones they graded differently. */
    val itemsCompared: Int get() = compared.get()
    val itemsDiffering: Int get() = differed.get()

    /** One sentence for the run: `second judge qwen3:8b disagreed on 3 of 44 rubric items (7%)`; empty when nothing was compared. */
    fun summary(secondName: String): String = when {
        compared.get() == 0 -> if (unusable.get() > 0) "second judge $secondName gave no usable verdict" else ""
        else -> "second judge $secondName disagreed on ${differed.get()} of ${compared.get()} rubric items (${Math.round(100.0 * differed.get() / compared.get())}%)" + (if (unusable.get() > 0) ", ${unusable.get()} answer${if (unusable.get() == 1) "" else "s"} not comparable" else "")
    }
}
