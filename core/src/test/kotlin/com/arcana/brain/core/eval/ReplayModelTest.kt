package com.arcana.brain.core.eval

import com.arcana.brain.core.ChatMessage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

class ReplayModelTest {
    private fun counting(): Pair<EvalModel, java.util.concurrent.atomic.AtomicInteger> {
        val n = java.util.concurrent.atomic.AtomicInteger()
        return EvalModel { msgs, _ -> n.incrementAndGet(); EvalReply("answer ${msgs.size}") } to n
    }
    private val case = EvalCase("c", EvalLevel.TOOLS, "Say hi", expect = EvalExpect(answerContains = listOf("answer")), repeat = 3)

    @Test fun aSecondRunAsksTheModelNothingAndGivesTheSameResults() {
        val dir = java.nio.file.Files.createTempDirectory("replay")
        val (inner, n) = counting()
        val first = EvalRunner.run(EvalSuite("s", listOf(case)), ReplayModel(inner, dir))
        val askedFirst = n.get()
        val replay = ReplayModel(inner, dir)
        val second = EvalRunner.run(EvalSuite("s", listOf(case)), replay)
        assertEquals(askedFirst, n.get(), "the second run asked the model")
        assertEquals(first.map { it.passes to it.detail }, second.map { it.passes to it.detail })
        assertEquals(3, second.single().replayed)
    }

    @Test fun eachSlotIsItsOwnSample() {
        val dir = java.nio.file.Files.createTempDirectory("replay")
        val (inner, n) = counting()
        EvalRunner.run(EvalSuite("s", listOf(case)), ReplayModel(inner, dir))
        assertEquals(3, n.get(), "three attempts are three requests, not one replayed twice")
    }

    @Test fun aChangedCaseAsksAgainFromWhereItDiffers() {
        val dir = java.nio.file.Files.createTempDirectory("replay")
        val (inner, n) = counting()
        EvalRunner.run(EvalSuite("s", listOf(case)), ReplayModel(inner, dir))
        EvalRunner.run(EvalSuite("s", listOf(case.copy(prompt = "Say hello"))), ReplayModel(inner, dir))
        assertEquals(6, n.get())
    }

    @Test fun theJudgeIsNeverReplayed() {
        val dir = java.nio.file.Files.createTempDirectory("replay")
        val (inner, n) = counting()
        val r = ReplayModel(inner, dir)
        r.chat(listOf(ChatMessage.user("x")), JsonArray(emptyList())); r.chat(listOf(ChatMessage.user("x")), JsonArray(emptyList()))
        assertEquals(2, n.get())
    }

    @Test fun freshReadsNothingButStillWrites() {
        val dir = java.nio.file.Files.createTempDirectory("replay")
        val (inner, n) = counting()
        EvalRunner.run(EvalSuite("s", listOf(case)), ReplayModel(inner, dir))
        EvalRunner.run(EvalSuite("s", listOf(case)), ReplayModel(inner, dir, read = false))
        assertEquals(6, n.get())
    }

    @Test fun twoIdenticalScriptedRunsProduceIdenticalKeysForEveryRequest() {
        // a case whose tool results carry the case folder (an error naming a missing path) and a clock time; the runner makes a new case folder every run
        val case = EvalCase("k", EvalLevel.TOOLS, "Look around", mapOf("A.md" to "a"), EvalExpect(answerContains = listOf("done")), repeat = 2)
        val dir = java.nio.file.Files.createTempDirectory("replay")
        fun script(): EvalModel = object : EvalModel {
            override fun chat(messages: List<ChatMessage>, tools: JsonArray): EvalReply = chat(messages, tools, 0)
            override fun chat(messages: List<ChatMessage>, tools: JsonArray, slot: Int): EvalReply {
                val round = messages.count { it.role == "tool" }
                return if (round == 0) EvalReply("", listOf(com.arcana.brain.core.ToolCall(com.arcana.brain.core.ToolFunction("read_note", kotlinx.serialization.json.buildJsonObject { put("path", JsonPrimitive("Missing.md")) })))) else EvalReply("done")
            }
        }
        val inner = script()
        val first = ReplayModel(inner, dir); EvalRunner.run(EvalSuite("s", listOf(case)), first)
        val second = ReplayModel(inner, dir); val results = EvalRunner.run(EvalSuite("s", listOf(case)), second)
        assertTrue(first.asked.get() > 0)
        assertEquals(0, second.asked.get(), "the second run asked the model: some request differs between two identical runs")
        assertEquals(first.asked.get(), second.replayed.get())
        assertEquals(second.replayed.get(), results.single().replayed)
        assertEquals("${first.asked.get()} of ${first.asked.get()} requests (100%)", second.hitRate())
    }

    @Test fun aKeptReplyPointsAtTheFolderOfTheAttemptThatReplaysIt() {
        val dir = java.nio.file.Files.createTempDirectory("replay")
        val inner = EvalModel { _, _ -> EvalReply("write /tmp/case-1111/a.md", listOf(com.arcana.brain.core.ToolCall(com.arcana.brain.core.ToolFunction("run_command", kotlinx.serialization.json.buildJsonObject { put("command", JsonPrimitive("cat /tmp/case-1111/a.md")) })))) }
        val msgs = listOf(ChatMessage.system("s"), ChatMessage.user("go"))
        val a = ReplayModel(inner, dir).forAttempt(RequestNormaliser(listOf("/tmp/case-1111" to "<case>")))
        a.chat(msgs, JsonArray(emptyList()), 1)
        val b = ReplayModel(inner, dir).forAttempt(RequestNormaliser(listOf("/tmp/case-2222" to "<case>")))
        val r = b.chat(msgs, JsonArray(emptyList()), 1)
        assertTrue(r.replayed); assertEquals("write /tmp/case-2222/a.md", r.content)
        assertEquals("cat /tmp/case-2222/a.md", (r.calls.single().arguments["command"] as JsonPrimitive).content)
    }

    @Test fun theReplayFolderIsSweptBeforeTheFirstWriteAndClearEmptiesIt() {
        val vault = java.nio.file.Files.createTempDirectory("vault")   // no scoring marker yet: the sweep runs on first use
        val dir = ReplayModel.folder(vault, "v")
        val case = EvalCase("c", EvalLevel.TOOLS, "Say hi", expect = EvalExpect(answerContains = listOf("hi")))
        EvalRunner.run(EvalSuite("s", listOf(case)), ReplayModel(EvalModel { _, _ -> EvalReply("hi") }, dir))
        EvalCatalog.sweepOld(vault)
        assertTrue(java.nio.file.Files.walk(dir).use { it.anyMatch { p -> p.toString().endsWith(".json") } }, "the kept replies survived the sweep")
        val (files, bytes) = ReplayModel.clear(vault)
        assertEquals(1, files); assertTrue(bytes > 0)
        assertEquals(0 to 0L, ReplayModel.clear(vault))
    }

    @Test fun theJudgeAndOtherUnslottedRequestsAreNeverReplayed() {
        val dir = java.nio.file.Files.createTempDirectory("replay")
        val (inner, n) = counting()
        val model = ReplayModel(inner, dir)
        repeat(2) { model.chat(listOf(ChatMessage.user("grade")), JsonArray(emptyList())) }
        assertEquals(2, n.get())
    }
}
