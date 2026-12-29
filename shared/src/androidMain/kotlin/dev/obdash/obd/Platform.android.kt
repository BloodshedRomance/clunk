package dev.obdash.obd

actual typealias IOException = java.io.IOException
actual class Lock { actual inline fun <T> hold(f: () -> T): T = synchronized(this, f) }
actual class PerThread<T : Any> { private val v = ThreadLocal<T?>(); actual fun get(): T? = v.get(); actual fun set(v: T?) = this.v.set(v) }
internal actual fun fixed(v: Double, decimals: Int): String = String.format(java.util.Locale.US, "%.${decimals}f", v)
