package dev.obdash.gfx

/** The few drawing calls the gauges need, the same on every system. */
class RectF(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun width() = right - left
    fun height() = bottom - top
    fun centerX() = (left + right) / 2
    fun centerY() = (top + bottom) / 2
}

enum class Typeface { PLAIN, /** For the big numbers: narrow, so they can be larger. */ NARROW_BOLD }

expect class Paint() {
    var style: Style
    var color: Int
    var strokeWidth: Float
    var strokeCap: Cap
    var strokeJoin: Join
    var typeface: Typeface
    var textSize: Float
    var textSkewX: Float
    var textAlign: Align
    fun measureText(s: String): Float

    enum class Style { FILL, STROKE }
    enum class Cap { BUTT, ROUND }
    enum class Join { ROUND }
    enum class Align { LEFT, CENTER, RIGHT }
}

expect class Path() {
    fun reset()
    fun rewind()
    fun moveTo(x: Float, y: Float)
    fun lineTo(x: Float, y: Float)
    fun rLineTo(x: Float, y: Float)
    fun rQuadTo(x1: Float, y1: Float, x2: Float, y2: Float)
    fun close()
}

expect class Canvas {
    fun drawRoundRect(r: RectF, rx: Float, ry: Float, p: Paint)
    fun drawRoundRect(l: Float, t: Float, r: Float, b: Float, rx: Float, ry: Float, p: Paint)
    fun drawRect(l: Float, t: Float, r: Float, b: Float, p: Paint)
    fun drawLine(x0: Float, y0: Float, x1: Float, y1: Float, p: Paint)
    fun drawArc(l: Float, t: Float, r: Float, b: Float, start: Float, sweep: Float, center: Boolean, p: Paint)
    fun drawCircle(x: Float, y: Float, radius: Float, p: Paint)
    fun drawPath(path: Path, p: Paint)
    fun drawText(s: String, x: Float, y: Float, p: Paint)
    fun save(): Int
    fun clipRect(l: Float, t: Float, r: Float, b: Float): Boolean
    fun restore()
}
