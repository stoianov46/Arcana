package com.arcana.brain.core.mcp

import com.arcana.brain.core.AppConfig
import com.arcana.brain.core.ConfigStore
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class McpFileTest {
    private val files = McpServerConfig("files", "npx", listOf("-y", "@modelcontextprotocol/server-filesystem", "/p"), env = mapOf("K" to "v"), allow = listOf("read_text_file"), off = listOf("move_file"))
    private val docs = McpServerConfig("docs", url = "https://x.example/mcp", headers = mapOf("Authorization" to "Bearer k"), enabled = false)

    @Test fun theFileUsesTheFormatOtherToolsUse_andRoundTrips() {
        val text = McpFile.toJson(listOf(files, docs))
        assertTrue(text.startsWith("{\n  \"mcpServers\": {\n    \"files\": {\n      \"command\": \"npx\""), text)
        assertFalse("\"url\": \"\"" in text || "\"headers\": {}" in text || "\"command\": \"\"" in text, "defaults are not written: $text")
        assertEquals(listOf(files, docs), McpFile.parse(text))
        assertEquals(emptyList(), McpFile.parse("")); assertEquals(emptyList(), McpFile.parse("{}"))
    }

    @Test fun aServerCarriesTheUsersNoteAndTags() {
        val s = McpSetup.withNote(docs, "  Flight prices #travel  and links #travel #cheap, ")
        assertEquals("Flight prices and links", s.about); assertEquals(listOf("travel", "cheap"), s.tags)
        assertEquals("Flight prices and links #travel #cheap", s.note); assertEquals(s, McpSetup.withNote(s, s.note), "what is shown for editing reads back the same")
        assertEquals(listOf(s), McpFile.parse(McpFile.toJson(listOf(s)))); assertTrue(s.sameLaunch(docs), "a note never restarts the server")
        assertEquals(docs, McpSetup.withNote(s, " ")); assertFalse("about" in McpFile.toJson(listOf(docs)) || "tags" in McpFile.toJson(listOf(docs)))
        assertEquals("160", Regex("\\d+").find(assertFailsWith<IllegalArgumentException> { McpSetup.withNote(docs, "x".repeat(161)) }.message!!)!!.value)
        val byHand = McpFile.parse("""{"mcpServers": {"a": {"command": "x", "about": "Line one\n two", "tags": ["#one", "one", " "]}}}""").single()
        assertEquals("Line one two", byHand.about); assertEquals(listOf("one"), byHand.tags)
        val tool = McpTool("t", "Finds.", kotlinx.serialization.json.JsonObject(emptyMap()))
        assertTrue("Your note: Flight prices and links #travel #cheap" in McpTools.preview(s, tool, kotlinx.serialization.json.JsonObject(emptyMap())))
        assertTrue(McpTools.tokens(s, tool) > McpTools.tokens(docs, tool), "the model is told what the server is for")
    }

    @Test fun anEntryCopiedFromAnotherToolWorks() {
        val other = """{"mcpServers": {"fs": {"command": "npx", "args": ["-y", "srv"], "env": {"A": "b"}},
            "remote": {"url": "https://h/mcp", "headers": {"X-Key": "1"}, "type": "http"}, "later": {"command": "x", "disabled": true}}}"""
        val s = McpFile.parse(other)
        assertEquals(listOf("fs", "remote", "later"), s.map { it.name })
        assertEquals(listOf("-y", "srv"), s[0].args); assertTrue(s[1].remote && s[1].headers == mapOf("X-Key" to "1")); assertFalse(s[2].enabled)
    }

    @Test fun aMistakeIsNamedSoTheEditCanBeCorrected() {
        fun why(text: String) = assertFailsWith<IllegalArgumentException> { McpFile.parse(text) }.message!!
        assertTrue("not valid JSON" in why("{\"mcpServers\": {"))
        assertTrue("must be an object" in why("[1]"))
        assertTrue("object of servers" in why("""{"mcpServers": []}"""))
        assertTrue("bad name!" in why("""{"mcpServers": {"bad name!": {"command": "x"}}}"""))
        assertTrue("needs a \"command\"" in why("""{"mcpServers": {"a": {"args": []}}}"""))
        assertTrue("http:// or https://" in why("""{"mcpServers": {"a": {"url": "ftp://h"}}}"""))
        assertTrue("args must be a list" in why("""{"mcpServers": {"a": {"command": "x", "args": "no"}}}"""))
        assertTrue("env must be texts" in why("""{"mcpServers": {"a": {"command": "x", "env": {"K": {"nested": 1}}}}}"""))
    }

    @Test fun aProblemIsLocatedForAnEditor() {
        val text = "{\n  \"mcpServers\": {\n    \"good\": {\"command\": \"x\"},\n    \"bad\": {\"args\": []}\n  }\n}"
        val p = McpFile.check(text)!!
        assertTrue("bad needs a" in p.message, p.message); assertEquals(3, p.line, "the line of the server that is wrong")
        val broken = McpFile.check("{\n  \"mcpServers\": {\n    \"a\": {\"command\": \"x\",,}\n  }\n}")!!
        assertTrue("not valid JSON" in broken.message && broken.line != null, "${broken.message} ${broken.line}")
        assertEquals(null, McpFile.check(text.replace("\"args\": []", "\"command\": \"y\"")))
        assertEquals("{\n  \"mcpServers\": {}\n}\n", run { val f = Files.createTempDirectory("m").resolve("mcp.json"); McpFile.writeText(f, "{\n  \"mcpServers\": {}\n}\n"); Files.readString(f) }, "the text is written as typed")
    }

    @Test fun theFileIsWrittenAtomicallyAndPrivately() {
        val dir = Files.createTempDirectory("mcpfile"); val file = dir.resolve("mcp.json")
        McpFile.write(file, listOf(files))
        assertEquals(listOf(files), McpFile.parse(Files.readString(file)))
        assertFalse(Files.exists(dir.resolve("mcp.json.tmp")))
        assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
    }

    @Test fun theOauthBlockRoundTrips_andAFileWithoutItStaysWithoutIt() {
        val gmail = McpServerConfig("gmail", url = "https://gmailmcp.googleapis.com/mcp/v1self", oauth = McpOAuthConfig(clientId = "c1", scopes = "https://www.googleapis.com/auth/gmail.readonly", resource = "https://gmailmcp.googleapis.com/mcp/v1self"))
        val text = McpFile.toJson(listOf(gmail))
        assertTrue("\"oauth\":" in text && "\"clientId\": \"c1\"" in text, text)
        assertEquals(listOf(gmail), McpFile.parse(text))
        // a server without an oauth block writes none, byte for byte as before
        val plain = McpFile.toJson(listOf(files, docs))
        assertFalse("oauth" in plain, plain)
        assertEquals(listOf(files, docs), McpFile.parse(plain))
        // snake_case names a copied entry may use are read too
        val other = McpFile.parse("""{"mcpServers": {"g": {"url": "https://h/mcp", "oauth": {"client_id": "c", "client_secret": "s", "token_url": "https://h/token", "authorization_url": "https://h/auth", "scopes": "a b", "resource": "https://h/mcp"}}}}""")
        assertEquals(McpOAuthConfig("c", "s", "https://h/auth", "https://h/token", "a b", "https://h/mcp"), other.single().oauth)
    }

    @Test fun aBadOauthBlockIsNamed_andTheEditorCanLocateIt() {
        fun why(text: String) = assertFailsWith<IllegalArgumentException> { McpFile.parse(text) }.message!!
        assertTrue("gmail" in why("""{"mcpServers": {"gmail": {"url": "https://h/mcp", "oauth": {"clientId": ""}}}}"""), why("""{"mcpServers": {"gmail": {"url": "https://h/mcp", "oauth": {"clientId": ""}}}}"""))
        assertTrue("must be an object" in why("""{"mcpServers": {"g": {"url": "https://h/mcp", "oauth": 3}}}"""))
        assertTrue("needs a \"url\"" in why("""{"mcpServers": {"g": {"command": "x", "oauth": {"clientId": "c"}}}}"""))
        assertTrue("streamable HTTP" in why("""{"mcpServers": {"g": {"url": "https://h/mcp", "type": "sse", "oauth": {"clientId": "c"}}}}"""))
        // check() marks the line of the server whose oauth block is wrong
        val text = "{\n  \"mcpServers\": {\n    \"good\": {\"url\": \"https://h/mcp\", \"oauth\": {\"clientId\": \"c\"}},\n    \"bad\": {\"url\": \"https://h/mcp\", \"oauth\": {}}\n  }\n}"
        val p = McpFile.check(text)!!
        assertTrue("bad" in p.message && "clientId" in p.message, p.message)
        assertEquals(3, p.line, "the line of the server whose oauth block is wrong")
    }
}

class McpStoreTest {
    private val s = McpServerConfig("files", "npx", listOf("-y", "srv"))

    @Test fun anOlderSettingsFileMigratesItsServersIntoMcpJson() {
        val dir = Files.createTempDirectory("cfg"); val store = ConfigStore(dir.resolve("config.json"))
        // what the version before mcp.json wrote: the servers inside config.json
        Files.writeString(store.path, """{"model": "m1", "mcpServers": [{"name": "files", "command": "npx", "args": ["-y", "srv"]}]}""")
        val loaded = store.load()
        assertEquals(listOf(s), loaded.mcpServers); assertEquals("m1", loaded.model)
        assertTrue(Files.exists(store.mcpPath) && "\"files\"" in Files.readString(store.mcpPath))
        // from now on config.json no longer holds them
        store.save(loaded)
        assertFalse("\"files\"" in Files.readString(store.path) && "npx" in Files.readString(store.path), Files.readString(store.path))
        assertEquals(listOf(s), ConfigStore(store.path).load().mcpServers)
    }

    @Test fun aHandEditOfMcpJsonIsNotOverwrittenBySettingsSaves_andIsReadOnReload() {
        val dir = Files.createTempDirectory("cfg"); val store = ConfigStore(dir.resolve("config.json"))
        val inMemory = AppConfig(mcpServers = listOf(s))
        store.save(inMemory)
        // the user edits the file by hand while Arcana runs (it still holds its own copy of the servers)
        Files.writeString(store.mcpPath, McpFile.toJson(listOf(s, McpServerConfig("docs", url = "https://h/mcp"))))
        // an unrelated settings change saves the config again: the edit must survive
        store.save(inMemory.copy(model = "other"))
        assertEquals(listOf("files", "docs"), McpFile.parse(Files.readString(store.mcpPath)).map { it.name })
        // and a reload (the Settings page's `r`) brings it in
        assertEquals(listOf("files", "docs"), store.loadMcp().map { it.name })
        assertEquals(null, store.mcpProblem)
    }

    @Test fun aBrokenFileKeepsTheServersExplainsItselfAndIsKeptWhenReplaced() {
        val dir = Files.createTempDirectory("cfg"); val store = ConfigStore(dir.resolve("config.json"))
        store.save(AppConfig(mcpServers = listOf(s)))
        Files.writeString(store.mcpPath, "{\"mcpServers\": {\"a\": {\"args\": []}}}")
        val fresh = ConfigStore(store.path)
        val loaded = fresh.load()
        assertTrue(fresh.mcpProblem!!.contains("needs a \"command\""), fresh.mcpProblem)
        assertEquals(emptyList(), loaded.mcpServers, "nothing in config.json to fall back on")
        // saving unrelated settings leaves the broken file as it is
        fresh.save(loaded.copy(model = "x"))
        assertTrue("\"a\"" in Files.readString(fresh.mcpPath))
        // a change of the servers replaces it, and the broken text is kept beside it
        fresh.save(loaded.copy(mcpServers = listOf(s)))
        assertTrue(Files.exists(fresh.mcpPath.resolveSibling("mcp.json.broken")) && "\"a\"" in Files.readString(fresh.mcpPath.resolveSibling("mcp.json.broken")))
        assertEquals(listOf(s), McpFile.parse(Files.readString(fresh.mcpPath)))
    }

    @Test fun removingEveryServerWritesAnEmptyFile() {
        val dir = Files.createTempDirectory("cfg"); val store = ConfigStore(dir.resolve("config.json"))
        store.save(AppConfig(mcpServers = listOf(s)))
        store.save(AppConfig(mcpServers = emptyList()))
        assertEquals(emptyList(), McpFile.parse(Files.readString(store.mcpPath)))
        assertEquals(emptyList(), ConfigStore(store.path).load().mcpServers)
    }
}
