package dev.obdash.obd

import platform.Foundation.NSRecursiveLock
import platform.Foundation.NSString
import platform.Foundation.stringWithFormat

actual open class IOException actual constructor(message: String?, cause: Throwable?) : Exception(message, cause) { actual constructor(message: String?) : this(message, null) }
actual class Lock { @PublishedApi internal val l = NSRecursiveLock()
    actual inline fun <T> hold(f: () -> T): T { l.lock(); try { return f() } finally { l.unlock() } } }
/** Everything is drawn on the main thread here, so one value is enough. */
actual class PerThread<T : Any> { private var v: T? = null; actual fun get(): T? = v; actual fun set(v: T?) { this.v = v } }
internal actual fun fixed(v: Double, decimals: Int): String = NSString.stringWithFormat("%.${decimals}f", v)
