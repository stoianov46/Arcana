package com.arcana.brain.app.screens

import com.arcana.brain.app.design.logoColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.arcana.brain.app.AppContext
import com.arcana.brain.app.Connection
import com.arcana.brain.app.navigation.Hints
import com.arcana.brain.core.CheckState
import com.arcana.brain.core.ModelStatus
import com.arcana.brain.core.Startup
import com.arcana.brain.core.StartupCheck
import com.arcana.brain.core.Vault
import com.idea.ink.theme.*
import com.idea.ink.ui.*
import com.jakewharton.mosaic.layout.MeasurePolicy
import com.jakewharton.mosaic.layout.Measurable
import com.jakewharton.mosaic.layout.MeasureResult
import com.jakewharton.mosaic.layout.MeasureScope
import com.jakewharton.mosaic.layout.drawBehind
import com.jakewharton.mosaic.layout.fillMaxSize
import com.jakewharton.mosaic.layout.padding
import com.jakewharton.mosaic.modifier.Modifier
import com.jakewharton.mosaic.ui.Box
import com.jakewharton.mosaic.ui.Layout
import com.jakewharton.mosaic.ui.Row
import com.jakewharton.mosaic.ui.unit.Constraints
import com.jakewharton.mosaic.ui.TextStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** How long the start screen stays once everything is checked, and the longest it waits for Ollama before it closes anyway. */
private const val SPLASH_HOLD_MILLIS = 1_500L
private const val SPLASH_MAX_MILLIS = 6_000L

/**
 * The start screen, a screen of its own before the main window (no sidebar, tabs or footer; the Shell draws it alone, as CosmoCLI does its splash): the
 * ARCANA wordmark in the theme's logo colours, sweeping while things load, then what Arcana loaded, one line each (Ollama and the model, the vault, the memory
 * file, the skills, the tools, semantic search), filled in as each is checked. It closes by itself a moment after the last check, or at once on any key (the
 * key is not passed on). Settings → Appearance → Start screen turns it off.
 */
@Composable
fun SplashScreen(app: AppContext) {
    var checks by remember { mutableStateOf<List<StartupCheck>?>(null) }
    fun close() { app.splashOpen = false }
    LaunchedEffect(Unit) {
        val config = app.config
        checks = withContext(Dispatchers.IO) {
            val vault = app.openVault().getOrNull()
            val box = runCatching { app.chat.toolboxFor(config, startMcp = false) }.getOrNull()
            val skills = if (config.skillsEnabled) (box?.skills ?: vault?.let { com.arcana.brain.core.Skills.discoverAll(it, app.skillsFolder(config)) }).orEmpty().map { it.name } else emptyList()
            listOf(
                Startup.vault(config.vaultPath, vault?.let { runCatching { it.notes().size }.getOrNull() }),
                Startup.memory(config.memoryEnabled, vault?.memoryName() ?: "ARCANA.md", vault?.memoryLength() ?: 0, Vault.MEMORY_LIMIT),
                Startup.skills(config.skillsEnabled, skills),
                Startup.tools(box?.specs, box?.switchedOff.orEmpty(), config.toolMode),
                Startup.mcp(config.mcpServers, config.mcpEnabled, app.mcpProblem),
            )
        }
    }
    val connection = app.connection
    // close a moment after the last check; never wait longer than the cap for a slow Ollama
    LaunchedEffect(checks != null && connection !is Connection.Checking && app.profileCheck?.state != CheckState.Pending) {
        if (checks != null && connection !is Connection.Checking && app.profileCheck?.state != CheckState.Pending) { delay(SPLASH_HOLD_MILLIS); close() }
    }
    LaunchedEffect(Unit) { delay(SPLASH_MAX_MILLIS); close() }
    KeyHandler { close(); true }
    Hints("any key  continue")

    val config = app.config
    val plain = config.plainGlyphs
    val model = when (connection) {
        Connection.Checking -> StartupCheck("Model", "${config.model} · asking Ollama at ${config.ollamaUrl}…", CheckState.Pending)
        is Connection.Online -> StartupCheck("Model", "${config.model} · Ollama at ${config.ollamaUrl}" + listOfNotNull("tools".takeIf { app.tools == true }, "thinking".takeIf { app.thinking == true }, "vision".takeIf { app.vision == true }).joinToString("") { " · $it" }, CheckState.Ok)
        is Connection.ModelMissing -> StartupCheck("Model", "${config.model} is not installed: ollama pull ${config.model}", CheckState.Warn)
        is Connection.Offline -> StartupCheck("Model", "Ollama does not answer at ${config.ollamaUrl}: start it with ollama serve", CheckState.Warn)
    }
    // the models Ollama lists: with the chat model missing the list is still there (ModelMissing), so the search model is judged from it; null when Ollama cannot be asked
    val listed = when (connection) { is Connection.Online -> connection.models; is Connection.ModelMissing -> connection.models; else -> null }
    val installed = listed?.let { models -> config.embedModel.isNotBlank() && models.any { ModelStatus.sameModel(it, config.embedModel) } }
    val lines = listOf(model) + (checks ?: listOf(StartupCheck("Vault", "reading…", CheckState.Pending))) + Startup.search(config.embedModel, if (connection is Connection.Checking) null else installed) + listOfNotNull(app.profileCheck)

    val loading = checks == null || connection is Connection.Checking
    Box(Modifier.fillMaxSize().padding(horizontal = 4, vertical = 1)) {
        val density = rememberDensity()
        // the checks as a tree under the logo: a branch each, filled in as each is checked, and the state of the whole as the last one
        val branch = if (plain) "|- " else "├─ "
        val last = if (plain) "`- " else "╰─ "
        Stack {
            if (density.height >= WORDMARK.size + lines.size + SPLASH_EXTRA_ROWS && density.width >= WORDMARK_WIDTH + 8) {
                Wordmark(animate = loading && config.animateLogo)
            } else {
                Label(if (plain) "Arcana" else "◆ Arcana", color = Palette.Accent, textStyle = TextStyle.Bold)
            }
            Label((if (plain) " |  " else " │  ") + "the research system of your second brain · local models through Ollama", color = Palette.Muted)
            lines.forEach { c ->
                val (mark, color) = when (c.state) {
                    CheckState.Ok -> (if (plain) "ok" else "✓") to Palette.Green
                    CheckState.Warn -> (if (plain) "!" else "⚠") to Palette.Orange
                    CheckState.Off -> (if (plain) "-" else "○") to Palette.Dim
                    CheckState.Pending -> (if (plain) ".." else "◌") to Palette.Muted
                }
                Row {
                    Label(" $branch", color = Palette.Dim)
                    Label("${mark.padEnd(2)} ", color = color)
                    Label(c.label.padEnd(8), color = Palette.Muted)
                    Label(c.value, color = if (c.state == CheckState.Off) Palette.Dim else Palette.Text)
                }
            }
            Row {
                Label(" $last", color = Palette.Dim)
                if (loading) Spinner("Loading…") else Label((if (plain) "" else "● ") + "Ready · any key to continue", color = if (lines.any { it.state == CheckState.Warn }) Palette.Orange else Palette.Green, textStyle = TextStyle.Bold)
            }
            VGap()
            Hint("Settings → Appearance → Start screen turns this screen off")
        }
    }
}

/** Rows the start screen needs besides the wordmark and the check lines: the padding, the tagline, the gaps, the status line and the hint. */
private const val SPLASH_EXTRA_ROWS = 6

/** The app name in a filled block font with a line-drawn shadow, the same style as CosmoCLI's wordmark; the checks hang under it as a tree. */
private val WORDMARK = listOf(
    " █████╗ ██████╗  ██████╗ █████╗ ███╗   ██╗ █████╗ ",
    "██╔══██╗██╔══██╗██╔════╝██╔══██╗████╗  ██║██╔══██╗",
    "███████║██████╔╝██║     ███████║██╔██╗ ██║███████║",
    "██╔══██║██╔══██╗██║     ██╔══██║██║╚██╗██║██╔══██║",
    "██║  ██║██║  ██║╚██████╗██║  ██║██║ ╚████║██║  ██║",
    "╚═╝  ╚═╝╚═╝  ╚═╝ ╚═════╝╚═╝  ╚═╝╚═╝  ╚═══╝╚═╝  ╚═╝",
)

// Earlier wordmarks, kept to switch back to (utils/logo_preview.py shows more):
//
// Prompt line:
// private val WORDMARK = listOf("❯ a r c a n a ▌")
//
// Thin box lines (the Calvin S style) among stars:
// private val WORDMARK = listOf(
//     "    ·          ✦              ·           ⋆          ·",
//     "  ⋆           ╔═╗  ╦═╗  ╔═╗  ╔═╗  ╔╗╔  ╔═╗           ⋆",
//     "·             ╠═╣  ╠╦╝  ║    ╠═╣  ║║║  ╠═╣             ·",
//     "              ╩ ╩  ╩╚═  ╚═╝  ╩ ╩  ╝╚╝  ╩ ╩",
//     "  ✦           ·             ⋆              ·          ✦",
//     "━┯━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━",
// )
//
// Square pegs (shaded diagonally: 0.6 * col / width + 0.25 * row / height):
// private val WORDMARK = listOf(
//     "    ·          ✦              ·           ⋆          ·",
//     "  ⋆▣▣▣▣   ▣▣▣▣▣▣     ▣▣▣▣▣▣   ▣▣▣▣   ▣▣    ▣▣   ▣▣▣▣ ⋆",
//     "·▣▣    ▣▣ ▣▣    ▣▣ ▣▣       ▣▣    ▣▣ ▣▣▣▣  ▣▣ ▣▣    ▣▣ ·",
//     " ▣▣▣▣▣▣▣▣ ▣▣▣▣▣▣   ▣▣       ▣▣▣▣▣▣▣▣ ▣▣  ▣▣▣▣ ▣▣▣▣▣▣▣▣",
//     " ▣▣    ▣▣ ▣▣    ▣▣   ▣▣▣▣▣▣ ▣▣    ▣▣ ▣▣    ▣▣ ▣▣    ▣▣",
//     "  ✦           ·             ⋆              ·          ✦",
//     "━┯━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━",
// )
//
// Half blocks:
// private val WORDMARK = listOf(
//     "    ·          ✦              ·           ⋆          ·",
//     "  ⋆     ▄▀▀▄   █▀▀▄   ▄▀▀▀   ▄▀▀▄   █▄ █   ▄▀▀▄      ✦",
//     "·       █▀▀█   █▀▀▄   ▀▄▄▄   █▀▀█   █ ▀█   █▀▀█        ·",
//     "  ✦           ·             ⋆              ·          ✦",
//     "━┯━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━",
// )

/** The stars are quiet: only the letters and the line carry the logo colours. */
private const val STARS = "·✦⋆"
private val WORDMARK_WIDTH = WORDMARK.maxOf { it.length }

/**
 * The ARCANA wordmark, shaded left to right with the logo colours ([logoColor], as the sidebar logo); with [animate] the colours sweep along it
 * while the checks run. Drawn only when it fits; otherwise it takes no room.
 */
@Composable
private fun Wordmark(animate: Boolean) {
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(animate) { while (animate) { delay(120); tick = (tick + 1) % 40 } }
    Layout(
        content = {},
        modifier = Modifier.drawBehind {
            WORDMARK.forEachIndexed { row, line ->
                line.forEachIndexed { col, ch ->
                    if (ch != ' ') drawText(row, col, ch.toString(), if (ch in STARS) Palette.Dim else logoColor(col.toDouble() / (WORDMARK_WIDTH - 1) - tick / 40.0))
                }
            }
        },
        debugInfo = { "Wordmark" },
        measurePolicy = object : MeasurePolicy {
            override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult =
                if (constraints.maxWidth < WORDMARK_WIDTH || constraints.maxHeight < WORDMARK.size) layout(0, 0) {} else layout(WORDMARK_WIDTH, WORDMARK.size) {}
        },
    )
}
