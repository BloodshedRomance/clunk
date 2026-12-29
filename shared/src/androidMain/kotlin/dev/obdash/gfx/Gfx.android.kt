package dev.obdash.gfx

import android.graphics.Paint as APaint
import android.graphics.Typeface as AType

private val plain: AType = AType.create("sans-serif", AType.NORMAL)
private val narrow: AType = AType.create("sans-serif-condensed", AType.BOLD)

actual class Paint {
    internal val a = APaint(APaint.ANTI_ALIAS_FLAG).apply { typeface = plain; fontFeatureSettings = "tnum" }
    actual var style = Style.FILL; set(v) { field = v; a.style = if (v == Style.FILL) APaint.Style.FILL else APaint.Style.STROKE }
    actual var color: Int get() = a.color; set(v) { a.color = v }
    actual var strokeWidth: Float get() = a.strokeWidth; set(v) { a.strokeWidth = v }
    actual var strokeCap = Cap.BUTT; set(v) { field = v; a.strokeCap = if (v == Cap.BUTT) APaint.Cap.BUTT else APaint.Cap.ROUND }
    actual var strokeJoin = Join.ROUND; set(v) { field = v; a.strokeJoin = APaint.Join.ROUND }
    actual var typeface = Typeface.PLAIN; set(v) { field = v; a.typeface = if (v == Typeface.PLAIN) plain else narrow }
    actual var textSize: Float get() = a.textSize; set(v) { a.textSize = v }
    actual var textSkewX: Float get() = a.textSkewX; set(v) { a.textSkewX = v }
    actual var textAlign = Align.LEFT; set(v) { field = v; a.textAlign = when (v) { Align.LEFT -> APaint.Align.LEFT; Align.CENTER -> APaint.Align.CENTER; Align.RIGHT -> APaint.Align.RIGHT } }
    actual fun measureText(s: String) = a.measureText(s)

    actual enum class Style { FILL, STROKE }
    actual enum class Cap { BUTT, ROUND }
    actual enum class Join { ROUND }
    actual enum class Align { LEFT, CENTER, RIGHT }
}

actual class Path {
    internal val a = android.graphics.Path()
    actual fun reset() = a.reset()
    actual fun rewind() = a.rewind()
    actual fun moveTo(x: Float, y: Float) = a.moveTo(x, y)
    actual fun lineTo(x: Float, y: Float) = a.lineTo(x, y)
    actual fun rLineTo(x: Float, y: Float) = a.rLineTo(x, y)
    actual fun rQuadTo(x1: Float, y1: Float, x2: Float, y2: Float) = a.rQuadTo(x1, y1, x2, y2)
    actual fun close() = a.close()
}

actual class Canvas(private val c: android.graphics.Canvas) {
    actual fun drawRoundRect(r: RectF, rx: Float, ry: Float, p: Paint) = c.drawRoundRect(r.left, r.top, r.right, r.bottom, rx, ry, p.a)
    actual fun drawRoundRect(l: Float, t: Float, r: Float, b: Float, rx: Float, ry: Float, p: Paint) = c.drawRoundRect(l, t, r, b, rx, ry, p.a)
    actual fun drawRect(l: Float, t: Float, r: Float, b: Float, p: Paint) = c.drawRect(l, t, r, b, p.a)
    actual fun drawLine(x0: Float, y0: Float, x1: Float, y1: Float, p: Paint) = c.drawLine(x0, y0, x1, y1, p.a)
    actual fun drawArc(l: Float, t: Float, r: Float, b: Float, start: Float, sweep: Float, center: Boolean, p: Paint) = c.drawArc(l, t, r, b, start, sweep, center, p.a)
    actual fun drawCircle(x: Float, y: Float, radius: Float, p: Paint) = c.drawCircle(x, y, radius, p.a)
    actual fun drawPath(path: Path, p: Paint) = c.drawPath(path.a, p.a)
    actual fun drawText(s: String, x: Float, y: Float, p: Paint) = c.drawText(s, x, y, p.a)
    actual fun save() = c.save()
    actual fun clipRect(l: Float, t: Float, r: Float, b: Float) = c.clipRect(l, t, r, b)
    actual fun restore() = c.restore()
}
