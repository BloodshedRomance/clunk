package dev.obdash.ui

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import android.content.res.Configuration
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.key
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.obdash.core
import dev.obdash.obd.Link
import dev.obdash.render.Colors
import dev.obdash.render.Renderer

val Ink get() = Color(Colors.INK); val Ink2 get() = Color(Colors.INK2); val Page get() = Color(Colors.PAGE); val Tile get() = Color(Colors.TILE); val Warn get() = Color(Colors.WARN); val Accent get() = Color(Colors.BANK1)

/** One line that says what the connection is doing and what to do about it. */
fun linkText(l: Link, now: Long): String = when (l) {
    is Link.Connected -> l.info.protocolName
    is Link.Connecting -> if (l.attempt > 1) "Connecting, try ${l.attempt}" else "Connecting"
    is Link.NoVehicle -> l.why + (l.volts?.let { " (battery %.1f V)".format(it) } ?: "") + ". Is the ignition on?"
    is Link.Waiting -> "${l.why}. Retrying in ${maxOf(0, (l.retryAt - now + 999) / 1000)} s"
    is Link.Blocked -> l.why
    Link.Idle -> "Not connected"
}

/** Text on a filled button. */
private fun on(c: Color) = if (c.luminance() > .32f) Color.Black else Color.White

class MainActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Colors.PAGE), SystemBarStyle.dark(Colors.PAGE)); super.onCreate(b)
        setContent {
            val prefs by core.settings.flow.collectAsStateWithLifecycle()
            Colors.use(prefs); val look = Colors.look; dev.obdash.render.GaugeStyle.now = dev.obdash.render.GaugeStyle.named(prefs.gauges)
            LaunchedEffect(look) { val s = if (look.dark) SystemBarStyle.dark(Colors.PAGE) else SystemBarStyle.light(Colors.PAGE, Colors.PAGE); enableEdgeToEdge(s, s) }
            MaterialTheme(if (!look.dark) lightColorScheme(primary = Accent, background = Page, surface = Tile, onSurface = Ink, onBackground = Ink, onSurfaceVariant = Ink2, onPrimary = on(Accent), secondaryContainer = lerp(Tile, Accent, .22f), onSecondaryContainer = Ink) else darkColorScheme(primary = Accent, onPrimary = on(Accent), background = Page, surface = Tile, onSurface = Ink, onBackground = Ink, onSurfaceVariant = Ink2,
                surfaceContainer = Color(0xFF222222), surfaceContainerLow = Color(0xFF1C1C1C), surfaceContainerHigh = Color(0xFF2A2A2A), surfaceContainerHighest = Color(0xFF333333), secondaryContainer = lerp(Tile, Accent, .35f), onSecondaryContainer = Ink)) {
                // Kept outside, so changing the look redraws the screen you are on instead of leaving it.
                val at = rememberSaveable { mutableStateOf("dash") }; val scroll = androidx.compose.foundation.rememberScrollState()
                key(look, Colors.theme, Colors.own) { Root(at, scroll) }
            }
        }
    }
    override fun onStart() { super.onStart(); core.attach("phone") }
    override fun onStop() { core.detach("phone"); super.onStop() }

    @Composable private fun Root(place: androidx.compose.runtime.MutableState<String>, scroll: androidx.compose.foundation.ScrollState) {
        val prefs by core.settings.flow.collectAsStateWithLifecycle(); val demo by core.demo.collectAsStateWithLifecycle()
        var at by place
        val screen = if (at == "dash" && prefs.adapter == null && !demo) "setup" else at
        LaunchedEffect(prefs.keepScreenOn, screen) {
            if (prefs.keepScreenOn && screen == "dash") window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        BackHandler(at != "dash") { at = if (at.startsWith("report:")) "graphs:" + at.substringAfter(":") else if (at == "graphs:0") "dash" else if (at.startsWith("graphs:")) "replay:" + at.substringAfter(":") else if (at.startsWith("replay:")) "history" else if (at == "custom") "sensors" else if (at == "find") "custom" else if (at == "vehicles" || at == "licenses") "settings" else "dash" }
        val land = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        LaunchedEffect(land, screen) { WindowCompat.getInsetsController(window, window.decorView).run {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (land && screen == "dash") hide(WindowInsetsCompat.Type.statusBars()) else show(WindowInsetsCompat.Type.statusBars()) } }
        Column(Modifier.fillMaxSize().background(Page).windowInsetsPadding(WindowInsets.safeDrawing)) {
            // Above every screen, so simulated numbers can never pass for the truck's.
            if (demo) Row(Modifier.fillMaxWidth().background(Color(0xFFFBB315)).clickable { core.setDemo(false) }.padding(horizontal = 12.dp, vertical = 4.dp)) {
                Text("DEMO DATA, not your vehicle", color = Color.Black, fontSize = 13.sp, modifier = Modifier.weight(1f)); Text("Exit demo", color = Color.Black, fontSize = 13.sp)
            }
            when {
                screen == "dash" -> DashboardScreen(core) { at = it }
                screen == "setup" -> SetupScreen(core, prefs.adapter != null || at == "setup") { at = "dash" }
                screen == "sensors" -> SensorsScreen(core, { at = "custom" }) { at = "dash" }
                screen == "custom" -> CustomScreen(core, { at = "find" }) { at = "sensors" }
                screen == "find" -> FindScreen(core) { at = "custom" }
                screen == "vehicles" -> VehiclesScreen(core) { at = "settings" }
                screen == "licenses" -> LicensesScreen { at = "settings" }
                screen == "timing" -> PerformanceScreen(core) { at = "dash" }
                screen == "codes" -> CodesScreen(core) { at = "dash" }
                screen == "history" -> HistoryScreen(core, { at = "dash" }) { at = "replay:$it" }
                screen == "settings" -> SettingsScreen(core, { at = "dash" }, scroll) { at = it }
                screen.startsWith("replay:") -> ReplayScreen(core, screen.substringAfter(":").toLong(), { at = "graphs:" + screen.substringAfter(":") }) { at = "history" }
                screen.startsWith("graphs:") -> screen.substringAfter(":").toLong().let { id -> LogViewerScreen(core, id, { at = "report:$it" }) { at = if (id == 0L) "dash" else "replay:$id" } }
                screen.startsWith("report:") -> ReportScreen(core, screen.substringAfter(":").toLong()) { at = "graphs:" + screen.substringAfter(":") }
            }
        }
    }
}
