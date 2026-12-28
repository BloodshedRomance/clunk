package dev.obdash.ui

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.obdash.core
import dev.obdash.obd.Link
import dev.obdash.render.Colors
import dev.obdash.render.Renderer

val Ink = Color(Colors.INK); val Ink2 = Color(Colors.INK2); val Page = Color(Colors.PAGE); val Tile = Color(Colors.TILE); val Warn = Color(Colors.WARN); val Accent = Color(Colors.BANK1)

/** One line that says what the connection is doing and what to do about it. */
fun linkText(l: Link, now: Long): String = when (l) {
    is Link.Connected -> l.info.protocolName
    is Link.Connecting -> if (l.attempt > 1) "Connecting, try ${l.attempt}" else "Connecting"
    is Link.NoVehicle -> l.why + (l.volts?.let { " (battery %.1f V)".format(it) } ?: "") + ". Is the ignition on?"
    is Link.Waiting -> "${l.why}. Retrying in ${maxOf(0, (l.retryAt - now + 999) / 1000)} s"
    is Link.Blocked -> l.why
    Link.Idle -> "Not connected"
}

class MainActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Colors.PAGE), SystemBarStyle.dark(Colors.PAGE)); super.onCreate(b)
        setContent {
            MaterialTheme(darkColorScheme(primary = Accent, onPrimary = Color.White, background = Page, surface = Tile, onSurface = Ink, onBackground = Ink, onSurfaceVariant = Ink2,
                surfaceContainer = Color(0xFF222222), surfaceContainerLow = Color(0xFF1C1C1C), surfaceContainerHigh = Color(0xFF2A2A2A), surfaceContainerHighest = Color(0xFF333333), secondaryContainer = Color(0xFF24405F), onSecondaryContainer = Ink)) {
                Root()
            }
        }
    }
    override fun onStart() { super.onStart(); core.attach("phone") }
    override fun onStop() { core.detach("phone"); super.onStop() }

    @Composable private fun Root() {
        val prefs by core.settings.flow.collectAsStateWithLifecycle(); val demo by core.demo.collectAsStateWithLifecycle()
        var at by rememberSaveable { mutableStateOf("dash") }
        val screen = if (at == "dash" && prefs.adapter == null && !demo) "setup" else at
        LaunchedEffect(prefs.keepScreenOn, screen) {
            if (prefs.keepScreenOn && screen == "dash") window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        BackHandler(at != "dash") { at = if (at.startsWith("replay:")) "history" else "dash" }
        Box(Modifier.fillMaxSize().background(Page)) {
            when {
                screen == "dash" -> DashboardScreen(core) { at = it }
                screen == "setup" -> SetupScreen(core, prefs.adapter != null || at == "setup") { at = "dash" }
                screen == "sensors" -> SensorsScreen(core) { at = "dash" }
                screen == "codes" -> CodesScreen(core) { at = "dash" }
                screen == "history" -> HistoryScreen(core, { at = "dash" }) { at = "replay:$it" }
                screen == "settings" -> SettingsScreen(core, { at = "dash" }) { at = it }
                screen.startsWith("replay:") -> ReplayScreen(core, screen.substringAfter(":").toLong()) { at = "history" }
            }
        }
    }
}
