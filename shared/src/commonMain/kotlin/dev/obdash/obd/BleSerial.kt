package dev.obdash.obd

/** BLE dongles have no standard serial service, so match the common ones, then anything shaped like a serial port. */
object BleSerial {
    /** The full form of a short id. Ids are compared in this form, in small letters. */
    fun u(s: String) = if (s.length > 4) s.lowercase() else "0000${s.lowercase()}-0000-1000-8000-00805f9b34fb"
    data class Ch(val uuid: String, val notify: Boolean, val write: Boolean)
    data class Svc(val uuid: String, val chars: List<Ch>)

    private val known: List<Triple<String, String, String>> = listOf( // service, notify, write
        Triple(u("fff0"), u("fff1"), u("fff2")), Triple(u("ffe0"), u("ffe1"), u("ffe1")), Triple(u("18f0"), u("2af0"), u("2af1")),
        Triple("49535343-fe7d-4ae5-8fa9-9fafd205e455", "49535343-1e4d-4bd9-ba61-23c647249616", "49535343-8841-43f4-a8d4-ecbe34729bb3"),
        Triple("6e400001-b5a3-f393-e0a9-e50e24dcca9e", "6e400003-b5a3-f393-e0a9-e50e24dcca9e", "6e400002-b5a3-f393-e0a9-e50e24dcca9e"),
        Triple("e7810a71-73ae-499d-8c15-faa9aef0c3f2", "bef8d6c9-9c21-4c9e-b632-bd58c1009f9f", "bef8d6c9-9c21-4c9e-b632-bd58c1009f9f"),
    )
    private val standard = setOf(u("1800"), u("1801"), u("180a"), u("180f"))

    /** Service, notify characteristic, write characteristic. */
    fun pick(s: List<Svc>): Triple<String, String, String>? {
        for (k in known) { val v = s.firstOrNull { it.uuid == k.first } ?: continue
            if (v.chars.any { it.uuid == k.second && it.notify } && v.chars.any { it.uuid == k.third && it.write }) return k }
        for (v in s) { if (v.uuid in standard) continue
            val n = v.chars.firstOrNull { it.notify } ?: continue; val w = v.chars.firstOrNull { it.write } ?: continue
            return Triple(v.uuid, n.uuid, w.uuid) }
        return null
    }
}
