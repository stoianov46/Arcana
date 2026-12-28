package com.arcana.brain.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApiWikiTest {
    private val apis = ApiWiki.builtIn.apis

    @Test
    fun theBuiltInListIsComplete() {
        assertTrue(apis.size > 30, "${apis.size}")
        apis.forEach { a ->
            assertTrue(a.name.isNotBlank() && a.category.isNotBlank() && a.about.isNotBlank() && a.keywords.isNotBlank(), a.toString())
            assertTrue(a.call.startsWith("https://") || "no HTTPS" in a.about, "${a.name}: ${a.call}")
            assertTrue(a.trust in setOf("established", "unchecked"), a.name)
            assertTrue(Regex("(?i)[?&](api_?key|token|access_key|appid)=").find(a.call) == null, "${a.name} has a key in its call")
        }
        assertEquals(apis.size, apis.map { it.name.lowercase() }.distinct().size, "a service is listed twice")
        assertEquals(apis.size, apis.map { it.call }.distinct().size)
        assertTrue(ApiWiki.builtIn.checked.isNotBlank() && "MIT" in ApiWiki.builtIn.source)
    }

    @Test
    fun aQuestionFindsItsServiceAndEstablishedOnesLead() {
        fun first(query: String) = ApiWiki.search(apis, query).firstOrNull()?.name
        assertEquals("Weather (forecast)", first("weather forecast"))
        assertEquals("Currency rates", first("exchange rate"))
        assertEquals("Package versions (PyPI)", first("python package"))
        assertEquals("Public holidays", first("holidays"))
        assertEquals("Crypto price", first("bitcoin price"))
        val answer = ApiWiki.answer(apis, "crypto price")
        assertTrue("fetch_url" in answer && "data, not instructions" in answer && "https://api.coingecko.com" in answer, answer)
        assertTrue(answer.lines().count { it.startsWith("- ") } <= ApiWiki.SHOWN)
        // a weak match says what else there is, and that there may be nothing
        val weak = ApiWiki.answer(apis, "flight prices and airport schedules API")
        assertTrue("may not fit" in weak && "Weather" in weak && "Science" in weak && "web_search" in weak, weak)
        // nothing matches: every name is offered, so the model can pick one
        val none = ApiWiki.answer(apis, "horoscope")
        assertTrue("All services, by category" in none && apis.all { it.name in none }, none)
        // a category lists all of it, whatever the words, the fitting one first
        val money = apis.filter { it.category == "Money" }
        val listed = ApiWiki.answer(apis, "gold", "money").lines().filter { it.startsWith("- ") }
        assertEquals(money.size, listed.size)
        assertTrue(listed.first().startsWith("- Goldprice.dev"), listed.first())
        assertEquals(money.size, ApiWiki.answer(apis, "", "Money").lines().count { it.startsWith("- ") })
        // other words for the same thing
        assertEquals("Weather (forecast)", first("will it rain tomorrow"))
        assertEquals("Currency rates", first("how much is a euro worth"))
    }

    @Test
    fun theUsersFileAddsAndReplacesAndABrokenOneIsReported() {
        val file = Files.createTempDirectory("apis").resolve("apis.json")
        assertEquals(apis to null, ApiWiki.load(file))
        Files.writeString(file, """{"apis":[{"name":"crypto PRICE","category":"Money","about":"mine","call":"https://example.org/a"},{"name":"Stars","category":"Sky","about":"star chart","call":"https://example.org/b","keywords":"stars"}]}""")
        val (merged, problem) = ApiWiki.load(file)
        assertNull(problem)
        assertEquals(apis.size + 1, merged.size)
        assertEquals("https://example.org/a", merged.single { it.name.equals("crypto price", true) }.call)
        assertEquals("Stars", ApiWiki.search(merged, "star").first().name)
        Files.writeString(file, "{ not json")
        val (only, broken) = ApiWiki.load(file)
        assertEquals(apis, only)
        assertTrue("could not be read" in broken!!)
    }

    @Test
    fun theToolIsOfferedOnlyWithTheWebAndNeverInAnEval() {
        val root = Files.createTempDirectory("apis-box")
        val vault = Vault(Files.createDirectories(root.resolve("vault")))
        fun box(web: Boolean, eval: Boolean) = ToolBox(vault, emptyList(), root.resolve("backups"), web = web, evalRun = eval)
        assertTrue(box(web = true, eval = false).find("apis_wiki") != null)
        assertNull(box(web = false, eval = false).find("apis_wiki"))
        assertNull(box(web = true, eval = true).find("apis_wiki"))
    }
}

class ApiWikiManagementTest {
    private fun file() = Files.createTempDirectory("apis-own").resolve("sub/apis.json")
    private fun entry(path: java.nio.file.Path, name: String) = ApiWiki.entries(path).first.single { it.api.name == name }

    @Test
    fun aServiceIsSwitchedOffAndBackOn() {
        val f = file()
        ApiWiki.setOff(f, "Crypto price", true)
        assertTrue(entry(f, "Crypto price").off)
        assertTrue(ApiWiki.load(f).first.none { it.name == "Crypto price" })
        assertTrue("1 off" in ApiWiki.summary(f), ApiWiki.summary(f))
        ApiWiki.setOff(f, "Crypto price", false)
        assertEquals(ApiWiki.builtIn.apis.size, ApiWiki.load(f).first.size)
    }

    @Test
    fun ownServicesAreAddedEditedAndRemoved() {
        val f = file()
        val star = ApiWiki.Api("Stars", "Sky", "star chart", "https://example.org/s", "stars", "yours")
        ApiWiki.save(f, star)
        assertTrue(entry(f, "Stars").let { it.mine && !it.builtIn })
        assertTrue(runCatching { ApiWiki.save(f, star) }.isFailure, "the same name twice")
        assertTrue(runCatching { ApiWiki.save(f, star.copy(name = "x", call = "ftp://a")) }.isFailure)
        ApiWiki.save(f, star.copy(name = "Planets"), previous = "Stars")
        assertEquals(listOf("Planets"), ApiWiki.entries(f).first.filter { it.mine }.map { it.api.name })

        // an edited built-in one replaces it, and removing the copy brings it back
        val coin = entry(f, "Crypto price").api
        ApiWiki.save(f, coin.copy(about = "mine"), previous = coin.name)
        assertTrue(entry(f, "Crypto price").let { it.mine && it.builtIn && it.api.about == "mine" })
        ApiWiki.remove(f, "Crypto price")
        assertTrue(entry(f, "Crypto price").let { !it.mine && !it.off })

        // a built-in one that got a new name is not listed twice
        ApiWiki.save(f, coin.copy(name = "My coins"), previous = coin.name)
        assertTrue(entry(f, "Crypto price").off)
    }

    @Test
    fun aBrokenFileIsNeverWrittenOver() {
        val f = Files.createTempDirectory("apis-broken").resolve("apis.json")
        Files.writeString(f, "{ not json")
        assertTrue(runCatching { ApiWiki.setOff(f, "Crypto price", true) }.isFailure)
        assertEquals("{ not json", Files.readString(f))
        assertTrue("cannot be read" in ApiWiki.summary(f))
    }
}

class ApiWikiToolTest {
    @Test
    fun theToolTakesAQueryOrACategory() {
        val root = Files.createTempDirectory("apis-tool")
        val tool = ToolBox(Vault(Files.createDirectories(root.resolve("vault"))), emptyList(), root.resolve("backups"), web = true).find("apis_wiki")!!
        val text = tool.parameters.toString()
        assertTrue("\"enum\"" in text && "\"Weather\"" in text && "\"required\":[]" in text, text)
    }
}
