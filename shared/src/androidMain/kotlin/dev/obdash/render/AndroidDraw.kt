package dev.obdash.render

import android.graphics.RectF
import dev.obdash.data.Cell
import dev.obdash.data.Widget
import dev.obdash.gfx.Canvas

/** The renderer with Android's own canvas and rectangles. */
private fun RectF.own() = dev.obdash.gfx.RectF(left, top, right, bottom)
fun Renderer.draw(c: android.graphics.Canvas, r: RectF, w: Widget, f: Frame) = draw(Canvas(c), r.own(), w, f)
fun Renderer.wordmark(c: android.graphics.Canvas, x: Float, y: Float, size: Float): Float = wordmark(Canvas(c), x, y, size)
fun drawPage(c: android.graphics.Canvas, area: RectF, ws: List<Widget>, land: Boolean, r: Renderer, f: Frame, gap: Float) = drawPage(Canvas(c), area.own(), ws, land, r, f, gap)
fun cellRect(a: RectF, k: Cell, land: Boolean, gap: Float): RectF? = cellRect(a.own(), k, land, gap)?.let { RectF(it.left, it.top, it.right, it.bottom) }
