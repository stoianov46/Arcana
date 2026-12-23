package com.arcana.brain.core.mcp

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertFalse
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** OAuth offline: the challenge, the token store, the token endpoint (a local fake) and the browser sign-in (the redirect is sent by the test). */
class McpOAuthTest {
    private val file = Files.createTempDirectory("mcpoauth").resolve("mcp-oauth.json")
    private val asked = CopyOnWriteArrayList<String>()
    private var reply = 200 to """{"access_token":"a1","refresh_token":"r1","expires_in":3600}"""
    private val tokens = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/token") { ex ->
            asked += ex.requestBody.readBytes().toString(Charsets.UTF_8)
            val b = reply.second.toByteArray()
            ex.sendResponseHeaders(reply.first, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        start()
    }

    @AfterTest fun stop() = tokens.stop(0)

    private fun server(secret: String = "", scopes: String = "mail.read") = McpServerConfig("gmail", url = "https://mail.example/mcp", oauth = McpOAuthConfig("c1", secret, tokenUrl = "http://127.0.0.1:${tokens.address.port}/token", scopes = scopes))

    private fun query(url: String) = URI(url).rawQuery.split("&").map { it.split("=", limit = 2) }.associate { it[0] to URLDecoder.decode(it[1], "UTF-8") }

    @Test fun theChallengeIsParsed() {
        val c = McpOAuth.challenge("""Bearer realm="gmail", scope="a b", error=invalid_token""")
        assertEquals("gmail", c["realm"]); assertEquals("a b", c["scope"]); assertEquals("invalid_token", c["error"])
    }

    @Test fun tokensAreOwnerOnly_keptPerServer_andNeverUsedForAnotherAddressOrClient() {
        McpOAuth.save(file, server(), McpOAuth.Tokens("a1", "r1", 9_999_999_999))
        McpOAuth.save(file, server().copy(name = "other"), McpOAuth.Tokens("a2"))
        assertEquals(McpOAuth.Tokens("a1", "r1", 9_999_999_999), McpOAuth.load(file, server()))
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
        assertNull(McpOAuth.load(file, server().copy(url = "https://elsewhere.example/mcp")))
        assertNull(McpOAuth.load(file, server().copy(oauth = McpOAuthConfig("c2"))))
    }

    @Test fun signingOutForgetsOnlyThatServer() {
        McpOAuth.save(file, server(), McpOAuth.Tokens("a1"))
        McpOAuth.save(file, server().copy(name = "other"), McpOAuth.Tokens("a2"))
        val registry = McpRegistry(tokenFile = file)
        assertTrue(registry.signedIn(server()))
        assertTrue(registry.signOut("gmail"))
        assertFalse(registry.signedIn(server()))
        assertFalse(registry.signOut("gmail"))
        assertEquals("a2", McpOAuth.load(file, server().copy(name = "other"))!!.access)
    }

    @Test fun aRefreshThatNamesNoNewRefreshTokenKeepsTheOldOne() {
        reply = 200 to """{"access_token":"a2","expires_in":3600}"""
        McpOAuth.refresh(file, server("s1"), McpOAuth.Tokens("a1", "r1"))
        val stored = McpOAuth.load(file, server("s1"))!!
        assertEquals("a2", stored.access); assertEquals("r1", stored.refresh)
        assertTrue("client_secret=s1" in asked.single(), asked.single())
    }

    @Test fun signingIn_usesPkceWithAndWithoutASecret_andSavesTheTokens() {
        for (secret in listOf("", "s1")) {
            asked.clear()
            val signIn = McpSignIn()
            signIn.request(server(secret), file, "")
            assertEquals(McpSignIn.State.Asking, signIn.current()!!.state)
            val q = query(signIn.start("gmail")!!)
            assertEquals("S256", q["code_challenge_method"]); assertEquals("offline", q["access_type"]); assertEquals("select_account consent", q["prompt"]); assertEquals("mail.read", q["scope"])
            // a request with another state does not end the wait
            URI("${q["redirect_uri"]}?code=bad&state=nope").toURL().readText()
            assertEquals(McpSignIn.State.Waiting, signIn.current()!!.state)
            URI("${q["redirect_uri"]}?state=${q["state"]}&code=c0de").toURL().readText()
            assertNull(signIn.current())
            assertEquals(listOf("gmail"), signIn.takeCompleted())
            assertEquals("a1", McpOAuth.load(file, server(secret))!!.access)
            val form = asked.single()
            val verifier = form.substringAfter("code_verifier=").substringBefore("&")
            assertEquals(q["code_challenge"], Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())))
            assertEquals(secret.isNotEmpty(), "client_secret=s1" in form, form)
        }
    }

    @Test fun aRefusalIsShown_andNotNowIsRememberedUntilReset() {
        reply = 400 to """{"error":"invalid_client","error_description":"secret missing"}"""
        val signIn = McpSignIn()
        signIn.request(server(), file, "")
        val q = query(signIn.start("gmail")!!)
        URI("${q["redirect_uri"]}?code=c&state=${q["state"]}").toURL().readText()
        assertEquals(McpSignIn.State.Failed, signIn.current()!!.state)
        assertTrue("secret missing" in signIn.current()!!.error)
        signIn.cancel("gmail")
        signIn.request(server(), file, "")
        assertNull(signIn.current())
        signIn.reset()
        signIn.request(server(), file, "")
        assertEquals("gmail", signIn.current()!!.server)
    }

    @Test fun anEditedClientReplacesTheSignInThatWaits() {
        val signIn = McpSignIn()
        signIn.request(server(), file, "")
        signIn.start("gmail")
        signIn.request(server().copy(oauth = server().oauth.copy(clientId = "c2")), file, "")
        assertEquals("c2", query(signIn.start("gmail")!!)["client_id"])
        signIn.cancel("gmail")
    }

    @Test fun aServerWithoutATokenAsksBeforeItSendsAnything() {
        val signIn = McpSignIn()
        val client = McpClient(server(), tokenFile = file, signIn = signIn)
        val why = kotlin.test.assertFailsWith<McpException> { client.start() }.message!!
        assertTrue("sign-in needed" in why, why)
        assertEquals("gmail", signIn.current()!!.server)
    }
}
