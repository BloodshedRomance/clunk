package dev.obdash.car

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.obdash.R
import dev.obdash.core
import dev.obdash.data.Dashboard
import dev.obdash.data.Kind
import dev.obdash.data.Widget
import dev.obdash.obd.Link
import dev.obdash.render.Frame
import dev.obdash.render.LiveSource
import dev.obdash.render.Renderer
import dev.obdash.ui.linkText
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** The car screen for the public version: the saved dashboards in Google's own grid, each reading a tile with its dial. */
class TileCarService : ClunkCarService({ c -> c.getCarService(ScreenManager::class.java).push(PagesScreen(c)); TileScreen(c) })

/** A page's readings as tiles, one sensor each: the dials and numbers first, then what its charts and tables add. Nothing is shown twice. */
internal fun tiles(ws: List<Widget>): List<Widget> {
    val seen = mutableSetOf<String>(); val (dials, lists) = ws.partition { it.kind == Kind.GAUGE || it.kind == Kind.DIGITAL }
    // A dial's range, limits, unit and name belong to its first sensor.
    return (dials + lists).flatMap { w -> w.sensors.filter(seen::add).map { s ->
        if (w in dials && s == w.sensors[0]) w.copy(sensors = listOf(s)) else Widget(w.id, Kind.GAUGE, listOf(s), w.portrait, w.landscape) } }
}

/** Every dashboard, one step back from the tiles. */
class PagesScreen(c: CarContext) : Screen(c) {
    private var pages: List<Dashboard> = emptyList()
    init { lifecycleScope.launch { c.core.pages.collect { pages = it; invalidate() } } }

    override fun onGetTemplate(): Template {
        val most = carContext.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        val l = ItemList.Builder().setNoItemsMessage("No dashboards yet. Make one on the phone.")
        pages.take(most).forEach { p -> l.addItem(Row.Builder().setTitle(p.name).setBrowsable(true).setOnClickListener { screenManager.push(TileScreen(carContext, p.id)) }.build()) }
        return ListTemplate.Builder().setTitle("CLUNK").setHeaderAction(Action.APP_ICON).setSingleList(l.build()).build()
    }
}

class TileScreen(c: CarContext, private var id: Long? = null) : Screen(c), DefaultLifecycleObserver {
    private val core = c.core
    private var pages: List<Pair<Dashboard, List<Widget>>> = emptyList()
    private var loaded = false
    private var index = 0
    /** Which screenful of the page, when it has more readings than the car shows at once. */
    private var part = 0
    private var last: List<Any?> = emptyList()
    private val most = c.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_GRID).coerceAtLeast(1)

    init { lifecycle.addObserver(this) }

    override fun onCreate(owner: LifecycleOwner) {
        lifecycleScope.launch { core.pages.collect { l ->
            pages = l.map { it to tiles(it.parsed()) }
            val want = id ?: core.settings.now.lastDashboard; index = pages.indexOfFirst { it.first.id == want }.coerceAtLeast(0); id = pages.getOrNull(index)?.first?.id
            part = part.coerceIn(0, parts() - 1); loaded = true; refresh()
        } }
        // The car limits how often a screen may change, so it is only sent when something on it reads differently.
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { while (isActive) { if (state() != last) invalidate(); delay(EVERY) } } }
    }

    override fun onStart(owner: LifecycleOwner) { core.attach("car"); refresh() }
    override fun onStop(owner: LifecycleOwner) = core.detach("car")

    private fun parts() = maxOf(1, ((pages.getOrNull(index)?.second?.size ?: 0) + most - 1) / most)
    private fun shown() = pages.getOrNull(index)?.second.orEmpty().drop(part * most).take(most)
    private fun refresh() { core.engine.show("car", shown().flatMap { it.sensors }.toSet()); invalidate() }
    private fun frame() = Frame(LiveSource(core.engine.live), core.clock(), core.catalog(), core.engine.link.value is Link.Connected, core.engine.info.value?.supported)

    private fun next() {
        if (pages.isEmpty()) return
        if (part + 1 < parts()) part++ else { index = (index + 1) % pages.size; part = 0; id = pages[index].first.id }
        refresh()
    }

    private fun title(): String {
        val p = pages.getOrNull(index) ?: return "CLUNK"; val link = core.engine.link.value
        return (if (core.demo.value) "DEMO DATA · " else "") + p.first.name + (if (parts() > 1) " ${part + 1}/${parts()}" else "") +
            if (core.settings.now.adapter == null && !core.demo.value) " · Choose an adapter on the phone" else if (link is Link.Connected) "" else " · " + linkText(link, core.clock())
    }

    private fun state(): List<Any?> { val f = frame(); val r = Renderer(1f)
        return listOf(title(), core.recorder.current.value != null, loaded) + shown().flatMap { w -> w.sensors.mapNotNull(f.catalog::get).map { r.reading(w, it, f) ?: r.note(it, f) } } }

    override fun onGetTemplate(): Template {
        last = state()
        if (!loaded) return GridTemplate.Builder().setTitle("CLUNK").setHeaderAction(Action.BACK).setLoading(true).build()
        if (shown().isEmpty()) return MessageTemplate.Builder("This dashboard has nothing on it yet. Add readings on the phone.").setTitle(title()).setHeaderAction(Action.BACK)
            .addAction(Action.Builder().setTitle("Next").setOnClickListener { next() }.build()).build()
        val f = frame(); val l = ItemList.Builder(); shown().forEach { l.addItem(tile(it, f)) }; val rec = core.recorder.current.value != null
        return GridTemplate.Builder().setTitle(title()).setHeaderAction(Action.BACK).setSingleList(l.build())
            .apply { if (carContext.carAppApiLevel >= 8) setItemSize(GridTemplate.ITEM_SIZE_LARGE) }
            .setActionStrip(ActionStrip.Builder().addAction(button(if (rec) R.drawable.ic_car_stop else R.drawable.ic_car_record, CarColor.RED) { core.toggleRecording() })
                .addAction(button(R.drawable.ic_car_next) { next() }).build()).build()
    }

    private fun tile(w: Widget, f: Frame): GridItem {
        val i = GridItem.Builder().setImage(CarIcon.Builder(IconCompat.createWithBitmap(picture(w, f))).build(), GridItem.IMAGE_TYPE_LARGE)
        // The dial says its own name. Older car software needs one under the tile as well.
        if (carContext.carAppApiLevel < 8) i.setTitle(w.sensors.firstNotNullOfOrNull(f.catalog::get)?.let { Renderer(1f).label(w, it) } ?: "Not available")
        return i.build()
    }

    /** Numbers get a dial too: a tile is square, and a dial says more in it than a number alone. */
    internal fun picture(w: Widget, f: Frame): Bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888).also {
        Renderer(SIZE / 150f, names = false).draw(Canvas(it), RectF(0f, 0f, SIZE.toFloat(), SIZE.toFloat()), w.copy(kind = Kind.GAUGE), f) }

    private fun button(icon: Int, tint: CarColor = CarColor.DEFAULT, tap: () -> Unit) = Action.Builder()
        .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, icon)).setTint(tint).build()).setOnClickListener { tap() }.build()

    private companion object { const val SIZE = 320; const val EVERY = 250L }
}
