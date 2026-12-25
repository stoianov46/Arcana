package com.arcana.brain.app.design

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.idea.ink.ui.Palette
import com.idea.ink.ui.Label
import com.jakewharton.mosaic.ui.Color
import com.jakewharton.mosaic.ui.Row
import com.jakewharton.mosaic.ui.TextStyle
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** Emerald gold, out and back, so the sweep has no hard jump: dark emerald, emerald, lime, gold, lime, emerald. */
private val LOGO_STOPS = intArrayOf(0x047857, 0x10B981, 0xA7D948, 0xFFD84A, 0xA7D948, 0x10B981)

/** The logo colour at [t] (one loop per 1.0) as `0xRRGGBB`; darker on a light theme, where gold and lime would fade into the background. */
internal fun logoRgb(t: Double, light: Boolean): Int {
    val x = ((t % 1.0 + 1.0) % 1.0) * LOGO_STOPS.size
    val i = x.toInt() % LOGO_STOPS.size
    val f = x - x.toInt()
    val a = LOGO_STOPS[i]
    val b = LOGO_STOPS[(i + 1) % LOGO_STOPS.size]
    fun channel(shift: Int): Int {
        val from = (a shr shift) and 0xFF
        val to = (b shr shift) and 0xFF
        val v = from + (to - from) * f
        return (if (light) v * 0.7 else v).roundToInt() shl shift
    }
    return channel(16) or channel(8) or channel(0)
}

internal fun logoColor(t: Double): Color = logoRgb(t, Palette.light).let { Color((it shr 16) and 0xFF, (it shr 8) and 0xFF, it and 0xFF) }

/** The app name: in [color] while still, with the logo colours flowing along it while [animate]. */
@Composable
internal fun LogoText(text: String, animate: Boolean, color: Color) {
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(animate) {
        while (animate) {
            delay(150)
            tick = (tick + 1) % 40
        }
    }
    if (!animate) {
        Label(text, color = color, textStyle = TextStyle.Bold)
        return
    }
    Row {
        text.forEachIndexed { i, ch -> Label(ch.toString(), color = logoColor(i.toDouble() / text.length.coerceAtLeast(2) - tick / 40.0), textStyle = TextStyle.Bold) }
    }
}
