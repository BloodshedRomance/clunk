package dev.obdash.obd

/** What the shared code needs from each system. */
expect open class IOException(message: String?, cause: Throwable?) : Exception { constructor(message: String?) }

/** A lock that one thread may take again while holding it. */
expect class Lock() { inline fun <T> hold(f: () -> T): T }

/** A value of its own for each thread. */
expect class PerThread<T : Any>() { fun get(): T?; fun set(v: T?) }

/** Always with a point, never a comma. */
internal expect fun fixed(v: Double, decimals: Int): String

internal fun hex(v: Int, digits: Int = 2) = v.toString(16).uppercase().padStart(digits, '0')
