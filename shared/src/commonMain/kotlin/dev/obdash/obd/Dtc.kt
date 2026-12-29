package dev.obdash.obd

enum class DtcKind(val mode: String, val label: String) {
    STORED("03", "Stored"), PENDING("07", "Pending"), PERMANENT("0A", "Permanent")
}

data class Dtc(val code: String, val kind: DtcKind, val ecu: String) { val text get() = Dtcs.describe(code) }

/** A snapshot the vehicle saved when [code] was set. */
data class FreezeFrame(val code: String, val ecu: String, val values: List<Pair<Sensor, Double>>)

object Dtcs {
    fun decode(a: Int, b: Int): String = "PCBU"[a shr 6] + hex(a shr 4 and 3, 1) + hex(a and 15, 1) + hex(b)

    fun codes(m: EcuMessage, kind: DtcKind, can: Boolean): List<Dtc> {
        // CAN puts a count byte after the mode; older protocols go straight into the codes, padded with 0000.
        val b = m.bytes.drop(if (can) 2 else 1)
        return b.chunked(2).filter { it.size == 2 && (it[0] != 0 || it[1] != 0) }.map { Dtc(decode(it[0], it[1]), kind, m.ecu) }
    }

    fun describe(c: String): String {
        known[c]?.let { return it }
        if (c.startsWith("P030") && c.length == 5 && c[4] in '1'..'9') return "Cylinder ${c[4]} misfire detected"
        return if (c.length > 1 && c[1] in "13") "Manufacturer-specific code" else "No description stored"
    }

    private val known = mapOf(
        "P0300" to "Random or multiple cylinder misfire detected",
        "P0420" to "Catalyst efficiency below threshold, bank 1", "P0430" to "Catalyst efficiency below threshold, bank 2",
        "P0171" to "System too lean, bank 1", "P0172" to "System too rich, bank 1",
        "P0174" to "System too lean, bank 2", "P0175" to "System too rich, bank 2",
        "P0101" to "Mass air flow range or performance", "P0106" to "Manifold pressure range or performance",
        "P0107" to "Manifold pressure sensor low", "P0108" to "Manifold pressure sensor high",
        "P0112" to "Intake air temperature sensor low", "P0113" to "Intake air temperature sensor high",
        "P0117" to "Coolant temperature sensor low", "P0118" to "Coolant temperature sensor high",
        "P0121" to "Throttle position range or performance", "P0122" to "Throttle position sensor low",
        "P0123" to "Throttle position sensor high", "P0125" to "Too cold for closed-loop fuel control",
        "P0128" to "Coolant below thermostat temperature",
        "P0131" to "O2 sensor low voltage, bank 1 sensor 1", "P0132" to "O2 sensor high voltage, bank 1 sensor 1",
        "P0133" to "O2 sensor slow response, bank 1 sensor 1", "P0135" to "O2 sensor heater, bank 1 sensor 1",
        "P0137" to "O2 sensor low voltage, bank 1 sensor 2", "P0138" to "O2 sensor high voltage, bank 1 sensor 2",
        "P0139" to "O2 sensor slow response, bank 1 sensor 2", "P0141" to "O2 sensor heater, bank 1 sensor 2",
        "P0151" to "O2 sensor low voltage, bank 2 sensor 1", "P0152" to "O2 sensor high voltage, bank 2 sensor 1",
        "P0153" to "O2 sensor slow response, bank 2 sensor 1", "P0155" to "O2 sensor heater, bank 2 sensor 1",
        "P0157" to "O2 sensor low voltage, bank 2 sensor 2", "P0158" to "O2 sensor high voltage, bank 2 sensor 2",
        "P0159" to "O2 sensor slow response, bank 2 sensor 2", "P0161" to "O2 sensor heater, bank 2 sensor 2",
        "P0325" to "Knock sensor 1 circuit", "P0335" to "Crankshaft position sensor circuit",
        "P0340" to "Camshaft position sensor circuit", "P0401" to "Exhaust gas recirculation flow too low",
        "P0440" to "Evaporative emission system", "P0441" to "Evaporative system wrong purge flow",
        "P0442" to "Evaporative system small leak", "P0455" to "Evaporative system large leak",
        "P0456" to "Evaporative system very small leak", "P0500" to "Vehicle speed sensor",
        "P0505" to "Idle control system", "P0562" to "System voltage low", "P0563" to "System voltage high",
        "P0700" to "Transmission control system reports a fault",
    )
}
