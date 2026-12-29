package dev.obdash.gfx

import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontSlant
import org.jetbrains.skia.FontStyle
import org.jetbrains.skia.FontWidth
import org.jetbrains.skia.PaintMode
import org.jetbrains.skia.PaintStrokeCap
import org.jetbrains.skia.PaintStrokeJoin
import org.jetbrains.skia.PathBuilder
import org.jetbrains.skia.Rect

private typealias Face = org.jetbrains.skia.Typeface

/** Helvetica Neue comes with every iPhone, has digits of equal width and a real narrow bold. */
private const val FAMILY = "Helvetica Neue"
private val plain: Face? by lazy { FontMgr.default.matchFamilyStyle(FAMILY, FontStyle.NORMAL) }
private val narrowStyle = FontStyle(org.jetbrains.skia.FontWeight.BOLD, FontWidth.CONDENSED, FontSlant.UPRIGHT)
private val narrow: Face? by lazy { FontMgr.default.matchFamilyStyle(FAMILY, narrowStyle) }
private val spare = HashMap<Char, Face?>()

/** Font.measureTextWidth gives wrong widths on iOS (skiko 0.156.1), so the letters are added up. */
private fun Font.wide(s: String): Float = getWidths(getStringGlyphs(s)).sum()

actual class Paint {
    internal val a = org.jetbrains.skia.Paint().apply { isAntiAlias = true }
    actual var style = Style.FILL; set(v) { field = v; a.mode = if (v == Style.FILL) PaintMode.FILL else PaintMode.STROKE }
    actual var color: Int get() = a.color; set(v) { a.color = v }
    actual var strokeWidth: Float get() = a.strokeWidth; set(v) { a.strokeWidth = v }
    actual var strokeCap = Cap.BUTT; set(v) { field = v; a.strokeCap = if (v == Cap.BUTT) PaintStrokeCap.BUTT else PaintStrokeCap.ROUND }
    actual var strokeJoin = Join.ROUND; set(v) { field = v; a.strokeJoin = PaintStrokeJoin.ROUND }
    actual var typeface = Typeface.PLAIN
    actual var textSize = 12f
    actual var textSkewX = 0f
    actual var textAlign = Align.LEFT
    actual fun measureText(s: String): Float = runs(s).sumOf { (t, f) -> f.wide(t).toDouble() }.toFloat()

    private val fonts = HashMap<Face?, Font>()
    private fun font(f: Face?) = fonts.getOrPut(f) { Font(f, textSize).apply { isSubpixel = true } }.also { it.size = textSize; it.skewX = textSkewX }
    /** Skia does not look for a missing sign in other fonts by itself, so the text is cut where the font has to change. */
    internal fun runs(s: String): List<Pair<String, Font>> {
        val main = if (typeface == Typeface.PLAIN) plain else narrow
        fun face(c: Char): Face? = if (main == null || c.code < 0x250 || main.getUTF32Glyph(c.code).toInt() != 0) main else spare.getOrPut(c) { FontMgr.default.matchFamilyStyleCharacter(null, FontStyle.NORMAL, null, c.code) } ?: main
        val out = ArrayList<Pair<String, Font>>(1); var from = 0
        for (i in 1..s.length) if (i == s.length || face(s[i]) != face(s[from])) { out += s.substring(from, i) to font(face(s[from])); from = i }
        return out
    }

    actual enum class Style { FILL, STROKE }
    actual enum class Cap { BUTT, ROUND }
    actual enum class Join { ROUND }
    actual enum class Align { LEFT, CENTER, RIGHT }
}

actual class Path {
    private var b = PathBuilder()
    internal fun shape() = b.snapshot()
    actual fun reset() { b.reset() }
    actual fun rewind() { b.reset() }
    actual fun moveTo(x: Float, y: Float) { b.moveTo(x, y) }
    actual fun lineTo(x: Float, y: Float) { b.lineTo(x, y) }
    actual fun rLineTo(x: Float, y: Float) { b.rLineTo(x, y) }
    actual fun rQuadTo(x1: Float, y1: Float, x2: Float, y2: Float) { b.rQuadTo(x1, y1, x2, y2) }
    actual fun close() { b.closePath() }
}

actual class Canvas(private val c: org.jetbrains.skia.Canvas) {
    actual fun drawRoundRect(r: RectF, rx: Float, ry: Float, p: Paint) = drawRoundRect(r.left, r.top, r.right, r.bottom, rx, ry, p)
    actual fun drawRoundRect(l: Float, t: Float, r: Float, b: Float, rx: Float, ry: Float, p: Paint) { if (r > l && b > t) c.drawRRect(org.jetbrains.skia.RRect.makeLTRB(l, t, r, b, rx, ry), p.a) }
    actual fun drawRect(l: Float, t: Float, r: Float, b: Float, p: Paint) { if (r > l && b > t) c.drawRect(Rect(l, t, r, b), p.a) }
    actual fun drawLine(x0: Float, y0: Float, x1: Float, y1: Float, p: Paint) { c.drawLine(x0, y0, x1, y1, p.a) }
    actual fun drawArc(l: Float, t: Float, r: Float, b: Float, start: Float, sweep: Float, center: Boolean, p: Paint) { if (r > l && b > t) c.drawArc(l, t, r, b, start, sweep, center, p.a) }
    actual fun drawCircle(x: Float, y: Float, radius: Float, p: Paint) { if (radius > 0) c.drawCircle(x, y, radius, p.a) }
    actual fun drawPath(path: Path, p: Paint) { path.shape().let { c.drawPath(it, p.a); it.close() } }
    actual fun drawText(s: String, x: Float, y: Float, p: Paint) {
        val runs = p.runs(s); var at = x - when (p.textAlign) { Paint.Align.LEFT -> 0f; Paint.Align.CENTER -> p.measureText(s) / 2; Paint.Align.RIGHT -> p.measureText(s) }
        for ((t, f) in runs) { c.drawString(t, at, y, f, p.a); at += f.wide(t) }
    }
    actual fun save() = c.save()
    actual fun clipRect(l: Float, t: Float, r: Float, b: Float): Boolean { c.clipRect(Rect(l, t, r, b)); return true }
    actual fun restore() { c.restore() }
}
