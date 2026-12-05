package com.arcana.brain.core

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ModelProfilesTest {
    private val servers = ArrayList<HttpServer>()
    @AfterTest fun stop() = servers.forEach { it.stop(0) }

    private fun HttpExchange.json(body: String, status: Int = 200) { val b = body.toByteArray(); sendResponseHeaders(status, b.size.toLong()); responseBody.use { it.write(b) } }

    /** A fake Ollama: [digests] is what `/api/tags` says now; `/api/show` counts its calls per model; a model in [broken] answers 500. */
    private class Fake(val digests: MutableMap<String, String>, val broken: MutableSet<String> = mutableSetOf(), val shows: ConcurrentHashMap<String, AtomicInteger> = ConcurrentHashMap())

    private fun start(f: Fake): OllamaClient {
        val s = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        s.createContext("/api/tags") { ex -> ex.json("""{"models":[${f.digests.entries.joinToString(",") { """{"name":"${it.key}","size":1,"digest":"${it.value}","details":{"parameter_size":"8B","quantization_level":"Q4_K_M"}}""" }}]}""") }
        s.createContext("/api/show") { ex ->
            val name = Regex(""""model"\s*:\s*"([^"]+)"""").find(ex.requestBody.readBytes().toString(Charsets.UTF_8))!!.groupValues[1]
            f.shows.computeIfAbsent(name) { AtomicInteger() }.incrementAndGet()
            if (name in f.broken) ex.json("{}", 500)
            else ex.json("""{"capabilities":["completion","thinking"],"thinking":{"values":[false,"low","high"],"default":"high"},"parameters":"temperature 1\ntop_p 0.95\ntop_k 20","model_info":{"general.architecture":"x","x.context_length":32768}}""")
        }
        s.start(); servers += s
        return OllamaClient { AppConfig(ollamaUrl = "http://127.0.0.1:${s.address.port}", timeoutSeconds = 2) }
    }

    @Test fun aModelIsReadOnceAndAgainOnlyWhenItsWeightsChange() = kotlinx.coroutines.runBlocking {
        val fake = Fake(mutableMapOf("a" to "sha256:111", "b" to "sha256:222"))
        val client = start(fake)
        val first = ModelProfiles.sync(client, emptyMap())
        assertEquals(setOf("a", "b"), first.profiles.keys)
        assertEquals(listOf("a", "b"), first.refreshed)
        val a = first.profiles.getValue("a")
        assertEquals(listOf("default", "off", "low", "high"), a.levels)
        assertEquals("the model's own: temperature 1 · top_p 0.95 · top_k 20", a.samplingText())
        assertEquals("8B" to "Q4_K_M", a.size to a.quantization)
        assertEquals("111", a.shortDigest)

        // nothing changed: nothing is asked again
        val askedBefore = fake.shows.values.sumOf { it.get() }
        val second = ModelProfiles.sync(client, first.profiles)
        assertEquals(emptyList(), second.refreshed)
        assertEquals(askedBefore, fake.shows.values.sumOf { it.get() }, "a model whose digest is the cached one is not asked about again")

        // `a` is pulled again (new weights), `b` is removed, `c` is new
        fake.digests["a"] = "sha256:999"; fake.digests.remove("b"); fake.digests["c"] = "sha256:333"
        val third = ModelProfiles.sync(client, second.profiles)
        assertEquals(listOf("a", "c"), third.refreshed)
        assertEquals(listOf("b"), third.removed)
        assertEquals("999", third.profiles.getValue("a").shortDigest)
    }

    @Test fun aModelThatCannotBeReadKeepsItsOldProfile() = kotlinx.coroutines.runBlocking {
        val fake = Fake(mutableMapOf("a" to "sha256:111"))
        val client = start(fake)
        val first = ModelProfiles.sync(client, emptyMap())
        fake.digests["a"] = "sha256:222"; fake.broken += "a"
        val again = ModelProfiles.sync(client, first.profiles)
        assertEquals(listOf("a"), again.failed)
        assertEquals("111", again.profiles.getValue("a").shortDigest, "the old profile stays rather than none")
    }

    @Test fun theCacheRoundTripsAndAnOlderSchemaIsNotTrusted() {
        val file = Files.createTempDirectory("cfg").resolve("model-profiles.json")
        val p = ModelProfile("a", "sha256:1", listOf("thinking"), 4096, 0, listOf("false", "true"), "true", "", mapOf("temperature" to "1"), "8B", "Q4_K_M", "2026-12-05T10:00")
        ModelProfiles.save(file, mapOf("a" to p))
        assertEquals(p, ModelProfiles.load(file)["a"])
        Files.writeString(file, Files.readString(file).replace("\"schema\": ${ModelProfiles.SCHEMA}", "\"schema\": 0"))
        assertTrue(ModelProfiles.load(file).isEmpty(), "a cache written by another reading of the data is read again")
        assertTrue(ModelProfiles.load(file.resolveSibling("missing.json")).isEmpty())
    }
}
