package dev.obdash.car

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import androidx.car.app.AppManager
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.validation.HostValidator
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import dev.obdash.R
import dev.obdash.core
import dev.obdash.data.Dashboard
import dev.obdash.data.Presets
import dev.obdash.data.Widget
import dev.obdash.obd.Link
import dev.obdash.render.Colors
import dev.obdash.render.Frame
import dev.obdash.render.LiveSource
import dev.obdash.render.Renderer
import dev.obdash.ui.linkText
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Android Auto entry point. Shows the same saved dashboards as the phone, drawn by the same code. */
class DashCarService : ClunkCarService({ DashScreen(it) })

abstract class ClunkCarService(private val first: (CarContext) -> Screen) : CarAppService() {
    override fun createHostValidator(): HostValidator =
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        else HostValidator.Builder(applicationContext).addAllowedHosts(R.array.car_hosts).build()
    override fun onCreateSession() = object : Session() { override fun onCreateScreen(i: Intent): Screen = first(carContext) }
}

class DashScreen(c: CarContext) : Screen(c), SurfaceCallback, DefaultLifecycleObserver {
    private val core = c.core
    private var pages: List<Pair<Dashboard, List<Widget>>> = emptyList()
    private var index = 0
    private var surface: SurfaceContainer? = null
    private var area: Rect? = null
    private var top = ""
    /** Beside another app the car can give a space that is taller than wide; the upright layout fits that one. */
    private var wide = true

    init { lifecycle.addObserver(this) }

    override fun onCreate(owner: LifecycleOwner) {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(this)
        lifecycleScope.launch {
            core.pages.collect { l ->
                pages = l.map { it to it.parsed() }
                if (top.isEmpty()) index = pages.indexOfFirst { it.first.id == core.settings.now.lastDashboard }.coerceAtLeast(0)
                index = index.coerceIn(0, maxOf(0, pages.size - 1)); refresh()
            }
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        core.attach("car"); refresh()
        lifecycleScope.launch { while (isActive && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) { draw(); buttons(); delay(100) } }
    }
    override fun onStop(owner: LifecycleOwner) = core.detach("car")

    /** Rebuilding the template is rate limited by the car, so only do it when a button would actually change. */
    private fun buttons() { val t = "${pages.getOrNull(index)?.first?.id}${core.recorder.current.value != null}"; if (t != top) { top = t; invalidate() } }

    private fun refresh() { core.engine.show("car", pages.getOrNull(index)?.second.orEmpty().filter { it.cell(wide) != Presets.HIDDEN }.flatMap { it.sensors }.toSet()) }

    private fun turn(by: Int) { if (pages.isNotEmpty()) { index = Math.floorMod(index + by, pages.size); refresh(); draw(); buttons() } }

    override fun onGetTemplate(): Template {
        val rec = core.recorder.current.value != null
        return NavigationTemplate.Builder().setBackgroundColor(CarColor.SECONDARY).setActionStrip(ActionStrip.Builder()
            .addAction(button(R.drawable.ic_car_prev) { turn(-1) }).addAction(button(R.drawable.ic_car_next) { turn(1) })
            .addAction(button(if (rec) R.drawable.ic_car_stop else R.drawable.ic_car_record, CarColor.RED) { core.toggleRecording() }).build()).build()
    }

    private fun button(icon: Int, tint: CarColor = CarColor.DEFAULT, tap: () -> Unit) = Action.Builder()
        .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, icon)).setTint(tint).build()).setOnClickListener { tap() }.build()

    override fun onSurfaceAvailable(c: SurfaceContainer) { surface = c; draw(); invalidate() }
    override fun onSurfaceDestroyed(c: SurfaceContainer) { surface = null }
    override fun onVisibleAreaChanged(r: Rect) { area = r; draw() }
    override fun onStableAreaChanged(r: Rect) { if (area == null) area = r }
    override fun onScroll(dx: Float, dy: Float) {}
    override fun onFling(vx: Float, vy: Float) { if (Math.abs(vx) > Math.abs(vy)) turn(if (vx < 0) 1 else -1) }

    private fun draw() {
        val s = surface ?: return; val x = s.surface ?: return; if (!x.isValid) return
        val c = try { x.lockCanvas(null) } catch (e: Exception) { return }
        try { paint(c, RectF(room(area, c.width, c.height)), s.dpi / 160f) } finally { runCatching { x.unlockCanvasAndPost(c) } }
    }

    fun paint(c: Canvas, r: RectF, dp: Float) {
        c.drawColor(Colors.PAGE); val page = pages.getOrNull(index)
        val link = core.engine.link.value; val on = link is Link.Connected
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 15 * dp; color = if (on && !core.demo.value) Colors.INK2 else Colors.WARN }
        val status = (if (core.demo.value) "DEMO DATA · " else "") + named(if (on) core.vehicleTitle() else "", page?.first?.name ?: "No dashboards") + " · " + (if (core.settings.now.adapter == null && !core.demo.value) "Choose an adapter on the phone" else linkText(link, core.clock()))
        val pen = Renderer(dp); val x = pen.wordmark(c, r.left + 8 * dp, r.top + 18 * dp, 17 * dp)
        c.drawText(android.text.TextUtils.ellipsize(status, android.text.TextPaint(p), r.right - 28 * dp - x - 10 * dp, android.text.TextUtils.TruncateAt.END).toString(), x + 10 * dp, r.top + 18 * dp, p)
        if (core.recorder.current.value != null) { p.color = Color.RED; c.drawCircle(r.right - 16 * dp, r.top + 13 * dp, 6 * dp, p) }
        page ?: return
        val g = RectF(r.left + 4 * dp, r.top + 26 * dp, r.right - 4 * dp, r.bottom - 4 * dp)
        if (wide != g.width() >= g.height()) { wide = !wide; refresh() }
        val f = Frame(LiveSource(core.engine.live), core.clock(), core.catalog(), on, core.engine.info.value?.supported)
        dev.obdash.render.drawPage(c, g, page.second, wide, pen, f, 2 * dp)
    }
}

/** The vehicle and the page, without saying the same thing twice. */
internal fun named(vehicle: String, page: String) = if (vehicle.isEmpty() || vehicle == page) page else "$vehicle · $page"

/**
 * Where to draw on a surface of [w] by [h]. The surface keeps its size in split screen; the [area] the car reports is the part
 * that shows. The car's buttons lie over the top edge and fade after a few seconds, but the car can go on reporting their
 * space as taken, so the top only gets the same margin as the bottom.
 */
internal fun room(area: Rect?, w: Int, h: Int): Rect =
    if (area == null || area.isEmpty || !Rect(0, 0, w, h).contains(area)) Rect(0, 0, w, h) else Rect(area.left, minOf(area.top, h - area.bottom), area.right, area.bottom)
