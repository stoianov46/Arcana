package com.arcana.brain.core

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SymbolToolsTest {
    private fun call(name: String, vararg args: Pair<String, String>) = ToolCall(ToolFunction(name, buildJsonObject { args.forEach { (k, v) -> put(k, JsonPrimitive(v)) } }))
    private fun defs(ext: String, name: String, vararg lines: String) = SymbolIndex.definitions(Path.of("f.$ext"), ext, lines.toList(), name).map { it.line to it.kind }

    @Test
    fun definitionsAreFoundInKotlinJavaTypeScriptAndPython() {
        assertEquals(listOf(1 to "type", 3 to "function", 4 to "property"), defs("kt", "Cart",
            "data class Cart(val items: List<Int>)", "    // Cart is a cart", "fun Cart.total(): Int = 0".replace("Cart.total", "Cart"), "val Cart = 1"))
        assertEquals(listOf(2 to "method"), defs("java", "total", "class A {", "    public static int total(List<Integer> xs) {", "        return total(xs);", "    }"))
        assertEquals(listOf(1 to "type", 2 to "function", 3 to "variable", 4 to "property"), defs("ts", "x",
            "export interface x { a: number }", "export async function x(a: number) {}", "const x = 5", "  x: async (a) => a,"))
        assertEquals(listOf(1 to "type", 2 to "function", 3 to "function", 4 to "variable"), defs("py", "run", "class run:", "def run(a):", "    async def run(self):", "run = 5"))
        assertTrue(defs("py", "run", "x = run(1)", "print(run)").isEmpty(), "a use is not a definition")
        assertTrue(defs("md", "run", "def run()").isEmpty())
    }

    @Test
    fun theToolSearchesTheProjectAndIgnoresWhatGitignoreIgnores() {
        val root = Files.createTempDirectory("arcana-sym")
        val vault = Files.createDirectories(root.resolve("v"))
        val project = Files.createDirectories(root.resolve("p"))
        Files.createDirectories(project.resolve(".git")); Files.writeString(project.resolve(".gitignore"), "build/\n")
        Files.createDirectories(project.resolve("src")); Files.createDirectories(project.resolve("build"))
        Files.writeString(project.resolve("src/Cart.kt"), "package x\n\nclass Cart {\n    fun total(): Int = 1\n}\n")
        Files.writeString(project.resolve("build/Gen.kt"), "class Cart\n")
        Files.writeString(project.resolve("util.py"), "def total(xs):\n    return sum(xs)\n")
        val box = ToolBox(Vault(vault), emptyList(), root.resolve("b"), project = project)
        val cart = box.execute(call("find_symbol", "name" to "Cart"))
        assertTrue("Cart.kt:3: type: class Cart {" in cart && "build" !in cart, cart)
        val total = box.execute(call("find_symbol", "name" to "Cart.total"))
        assertTrue("Cart.kt:4: function: fun total(): Int = 1" in total && "util.py:1: function: def total(xs):" in total, total)
        assertTrue(box.execute(call("find_symbol", "name" to "nothingHere")).startsWith("No definition"))
        assertTrue(box.execute(call("find_symbol", "name" to "a b")).startsWith("Error:"))
    }
}
