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
import androidx.car.app.model.GridSection
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SectionedItemTemplate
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
import dev.obdash.data.Presets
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
        if (w in dials && s == w.sensors[0]) w.copy(sensors = listOf(s)) else Widget(w.id, Kind.GAUGE, listOf(s), Presets.HIDDEN, Presets.HIDDEN) } }
}

/**
 * A whole page in [room] tiles, so nothing has to be scrolled. Every gauge gets a tile of its own and charts fill what is left.
 * When there are too many, those that are largest on the phone keep their own tile and the others share, four to a tile.
 */
internal fun arrange(ws: List<Widget>, room: Int): List<List<Widget>> {
    val own = ws.filter { it.kind == Kind.GAUGE || it.kind == Kind.DIGITAL }; val seen = own.flatMap { it.sensors }.toSet()
    val all = own + tiles(ws).filter { it.sensors[0] !in seen }
    if (all.size <= room) return (all + ws.filter { it.kind == Kind.CHART }.take(room - all.size)).map(::listOf)
    val shared = minOf(room, (all.size - room + 2) / 3)
    val big = all.indices.sortedByDescending { i -> all[i].landscape.let { it.w * it.h } }.take(room - shared).toSet()
    return big.sorted().map { listOf(all[it]) } + all.filterIndexed { i, _ -> i !in big }.chunked(4)
}

/** How many extra large tiles fit on a car screen of [w] by [h] dp, and how wide each one is. Measured in Android Auto 18 from 770 to 1200 dp wide; below 600 is a careful guess. */
internal fun room(w: Int, h: Int): Pair<Int, Int> {
    val cols = if (w >= 800) 4 else if (w >= 600) 3 else 2; val each = (w - EDGE + GAP) / cols - GAP
    return cols * maxOf(1, (h - HEADER + GAP) / (each + GAP)) to each
}
private const val EDGE = 48; private const val GAP = 16; private const val HEADER = 96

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
            pages = l.map { it to it.parsed() }
            val want = id ?: core.settings.now.lastDashboard; index = pages.indexOfFirst { it.first.id == want }.coerceAtLeast(0); id = pages.getOrNull(index)?.first?.id
            part = part.coerceIn(0, parts() - 1); loaded = true; refresh()
        } }
        // The car limits how often a screen may change, so it is only sent when something on it reads differently.
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { while (isActive) { if (state() != last) invalidate(); delay(EVERY) } } }
    }

    override fun onStart(owner: LifecycleOwner) { core.attach("car"); refresh() }
    override fun onStop(owner: LifecycleOwner) = core.detach("car")

    /** Newer car software has extra large tiles and room for the whole page; the oldest only small ones, a screenful at a time. */
    private val large get() = carContext.carAppApiLevel >= 8
    private fun space() = carContext.resources.configuration.let { room(it.screenWidthDp, it.screenHeightDp) }
    private fun all(): List<List<Widget>> = pages.getOrNull(index)?.second.orEmpty().let { ws -> if (large) arrange(ws, space().first) else tiles(ws).map(::listOf) }
    private fun parts() = maxOf(1, (all().size + most - 1) / most)
    private fun shown() = all().drop(part * most).take(most)
    private fun refresh() { core.engine.show("car", shown().flatten().flatMap { it.sensors }.toSet()); invalidate() }
    private fun frame() = Frame(LiveSource(core.engine.live), core.clock(), core.catalog(), core.engine.link.value is Link.Connected, core.engine.info.value?.supported)

    private fun next() {
        if (pages.isEmpty()) return
        if (part + 1 < parts()) part++ else { index = (index + 1) % pages.size; part = 0; id = pages[index].first.id }
        refresh()
    }

    private fun title(): String {
        val p = pages.getOrNull(index) ?: return "CLUNK"; val link = core.engine.link.value
        return (if (core.demo.value) "DEMO DATA · " else "") + named(if (link is Link.Connected) core.vehicleTitle() else "", p.first.name) + (if (parts() > 1) " ${part + 1}/${parts()}" else "") +
            if (core.settings.now.adapter == null && !core.demo.value) " · Choose an adapter on the phone" else if (link is Link.Connected) "" else " · " + linkText(link, core.clock())
    }

    private fun state(): List<Any?> { val f = frame(); val r = Renderer(1f)
        return listOf(title(), core.recorder.current.value != null, loaded, space()) + shown().flatten().flatMap { w -> w.sensors.mapNotNull(f.catalog::get).map { r.reading(w, it, f) ?: r.note(it, f) } } }

    override fun onGetTemplate(): Template {
        last = state()
        if (!loaded) return GridTemplate.Builder().setTitle("CLUNK").setHeaderAction(Action.BACK).setLoading(true).build()
        if (shown().isEmpty()) return MessageTemplate.Builder("This dashboard has nothing on it yet. Add readings on the phone.").setTitle(title()).setHeaderAction(Action.BACK)
            .addAction(Action.Builder().setTitle("Next").setOnClickListener { next() }.build()).build()
        val f = frame(); val px = (space().second * carContext.resources.displayMetrics.density).toInt().coerceIn(160, 480); val items = shown().map { tile(it, f, px) }
        val rec = button(if (core.recorder.current.value != null) R.drawable.ic_car_stop else R.drawable.ic_car_record, CarColor.RED) { core.toggleRecording() }; val next = button(R.drawable.ic_car_next) { next() }
        if (large) return SectionedItemTemplate.Builder().setHeader(Header.Builder().setStartHeaderAction(Action.BACK).setTitle(title()).addEndHeaderAction(rec).addEndHeaderAction(next).build())
            .addSection(GridSection.Builder().setItemSize(GridSection.ITEM_SIZE_EXTRA_LARGE).setItems(items).build()).build()
        return GridTemplate.Builder().setTitle(title()).setHeaderAction(Action.BACK).setSingleList(ItemList.Builder().apply { items.forEach(::addItem) }.build())
            .setActionStrip(ActionStrip.Builder().addAction(rec).addAction(next).build()).build()
    }

    private fun tile(ws: List<Widget>, f: Frame, px: Int): GridItem {
        val i = GridItem.Builder().setImage(CarIcon.Builder(IconCompat.createWithBitmap(picture(ws, f, px))).build(), GridItem.IMAGE_TYPE_LARGE)
        // The dial says its own name. Older car software needs one under the tile as well.
        if (!large) i.setTitle(ws[0].sensors.firstNotNullOfOrNull(f.catalog::get)?.let { Renderer(1f).label(ws[0], it) } ?: "Not available")
        return i.build()
    }

    /** One gauge, or up to four in two rows. Numbers get a dial too: a tile is square, and a dial says more in it than a number alone. */
    internal fun picture(ws: List<Widget>, f: Frame, px: Int): Bitmap = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b); val n = if (ws.size > 1) 2 else 1; val z = px / n.toFloat(); val gap = if (n > 1) px / 120f else 0f
        ws.forEachIndexed { i, own -> val w = if (own.kind == Kind.CHART) own else own.copy(kind = Kind.GAUGE); val x = i % n * z; val y = i / n * z
            Renderer(z / 150f, names = w.kind == Kind.CHART).draw(c, RectF(x + gap, y + gap, x + z - gap, y + z - gap), w, f) } }

    private fun button(icon: Int, tint: CarColor = CarColor.DEFAULT, tap: () -> Unit) = Action.Builder()
        .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, icon)).setTint(tint).build()).setOnClickListener { tap() }.build()

    private companion object { const val EVERY = 250L }
}
