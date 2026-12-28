package dev.obdash

import dev.obdash.bt.BleSerial
import dev.obdash.obd.*
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class ParserTest {
    private fun data(raw: String, p: Char, req: String) = (Parser.parse(raw, p, req) as Reply.Data).messages
    private fun value(key: String, vararg b: Int) = Sensors.catalog()[key]!!.decode(b)

    @Test fun canSingleFrame() {
        val m = data("7E804410C1AF8\r\r>", '6', "010C").single()
        assertEquals("7E8", m.ecu); assertEquals(1726.0, value("010C", *Parser.pids(m)[0x0C]!!)!!, 0.0)
    }
    @Test fun echoSpacesAndSearchingAreTolerated() {
        assertEquals(1, data("010C\r\nSEARCHING...\r\n7E8 04 41 0C 1A F8\r\n\r\n>", '6', "010C").size)
        assertEquals(1, data("SEARCHING...7E804410C1AF8\r", '6', "010C").size)
    }
    @Test fun can29Bit() = assertEquals("10", data("18DAF11004410C1AF8", '7', "010C").single().ecu)
    @Test fun multiFrameMultiPid() {
        val m = data("7E8100A410C1AF80444\r7E8210580067F0755AA", '6', "010C04050607")
        assertEquals(setOf(0x0C, 0x04, 0x05, 0x06), Parser.pids(m.single()).keys)
    }
    @Test fun interleavedModules() {
        val raw = "7E8100A410C1AF80444\r7E90341057B\r7E8210580067F000000"
        assertEquals(setOf("7E8", "7E9"), data(raw, '6', "010C0405").map { it.ecu }.toSet())
    }
    @Test fun missingOrReorderedFrameIsNotAValue() {
        assertTrue(Parser.parse("7E8100A410C1AF80444", '6', "010C04") is Reply.Garbled)
        assertTrue(Parser.parse("7E8100A410C1AF80444\r7E822058006000000", '6', "010C04") is Reply.Garbled)
    }
    @Test fun legacyChecksums() {
        assertEquals(1, data("486B10410C1AF80E".let { val b = intArrayOf(0x48, 0x6B, 0x10, 0x41, 0x0C, 0x1A, 0xF8); "486B10410C1AF8%02X".format(b.sum() and 255) }, '3', "010C").size)
        assertTrue(Parser.parse("486B10410C1AF800", '3', "010C") is Reply.Garbled)
        val b = intArrayOf(0x48, 0x6B, 0x10, 0x41, 0x0C, 0x1A, 0xF8)
        assertEquals(1, data("486B10410C1AF8%02X".format(Parser.crcJ1850(b, 7)), '2', "010C").size)
    }
    @Test fun failuresStayDistinct() {
        assertEquals(Reply.NoData, Parser.parse("NO DATA\r\r>", '6', "010C"))
        assertTrue(Parser.parse("SEARCHING...\rUNABLE TO CONNECT", '0', "0100") is Reply.BusError)
        assertTrue(Parser.parse("CAN ERROR", '6', "010C") is Reply.BusError)
        assertTrue(Parser.parse("?", '6', "010C") is Reply.Rejected)
        assertTrue(Parser.parse("7E8037F0112", '6', "010C") is Reply.Rejected)
        for (g in listOf("", "BUFFER FULL", "7E804410C1A<DATA ERROR", "7E804410", "STOPPED", "HELLO"))
            assertTrue(g, Parser.parse(g, '6', "010C") is Reply.Garbled)
    }
    @Test fun answerToAnotherModeIsRejected() = assertTrue(Parser.parse("7E80443010430", '6', "010C") is Reply.Garbled)
    @Test fun supportedBitmap() = assertEquals(setOf(1, 3, 4, 0x20), Parser.supported(0, intArrayOf(0xB0, 0, 0, 1)))

    @Test fun formulas() {
        assertEquals(94.0, value("0105", 134)!!, 0.0); assertEquals(-40.0, value("0105", 0)!!, 0.0)
        assertEquals(0.0, value("0106", 128)!!, 0.0); assertEquals(-100.0, value("0106", 0)!!, 0.0); assertEquals(-2.34, value("0107", 125)!!, .01)
        assertEquals(489.0, value("013C", 0x14, 0xAA)!!, .05); assertEquals(0.76, value("0114.v", 152, 0x80)!!, 0.0)
        assertNull("FF means trim not used", value("0114.t", 152, 0xFF)); assertEquals(100.0, value("0104", 255)!!, 0.0)
        assertEquals(14.1, value("0142", 0x37, 0x14)!!, .01)
    }
    @Test fun o2LabelsFollowTheVehicle() {
        assertEquals("O2 B2S1", Sensors.catalog(false)["0118.v"]!!.short); assertEquals("O2 B3S1", Sensors.catalog(true)["0118.v"]!!.short)
        assertEquals("O2 B2S1", Sensors.catalog(true)["0116.v"]!!.short)
    }
    @Test fun everySensorHasALength() = Sensors.catalog().values.filter { it.pid != null }.forEach { assertNotNull(it.key, Sensors.lengths[it.pid]) }

    @Test fun codes() {
        assertEquals("P0430", Dtcs.decode(4, 0x30)); assertEquals("C1234", Dtcs.decode(0x52, 0x34)); assertEquals("U0100", Dtcs.decode(0xC1, 0))
        assertEquals(listOf("P0430", "P0300"), Dtcs.codes(EcuMessage("7E8", intArrayOf(0x43, 2, 4, 0x30, 3, 0)), DtcKind.STORED, true).map { it.code })
        assertEquals(listOf("P0430"), Dtcs.codes(EcuMessage("10", intArrayOf(0x43, 4, 0x30, 0, 0, 0, 0)), DtcKind.STORED, false).map { it.code })
        assertEquals("Cylinder 4 misfire detected", Dtcs.describe("P0304")); assertEquals("Manufacturer-specific code", Dtcs.describe("P1234"))
    }
    @Test fun onlyReadsAreAllowed() {
        for (ok in listOf("ATZ", "ATSP0", "ATSPA6", "010C", "010C1", "010C04050607", "020C00", "03", "07", "0A")) assertTrue(ok, ReadOnly.allows(ok))
        for (bad in listOf("04", "ATSH7E8", "2701", "3101", "0401", "08", "080100", "10 03", "1003", "2E", "3101", "ATPP", "ATMA", "01", "010C\r04", "2F", "14FFFFFF", "0304", "")) assertFalse(bad, ReadOnly.allows(bad))
    }
    @Test fun unitsRoundTrip() {
        assertEquals(212.0, Units.convert(100.0, "°C", "°F"), 1e-9); assertEquals(100.0, Units.back(212.0, "°C", "°F"), 1e-9); assertEquals("0.0", Units.format(-0.01, 1))
    }
    @Test fun bleSerialPick() {
        fun u(s: String) = UUID.fromString("0000$s-0000-1000-8000-00805f9b34fb")
        fun ch(s: String, n: Boolean, w: Boolean) = BleSerial.Ch(u(s), n, w)
        assertEquals(u("fff2"), BleSerial.pick(listOf(BleSerial.Svc(u("1800"), listOf(ch("2a00", true, true))), BleSerial.Svc(u("fff0"), listOf(ch("fff1", true, false), ch("fff2", false, true)))))!!.third)
        assertEquals(u("abcd"), BleSerial.pick(listOf(BleSerial.Svc(u("abcd"), listOf(ch("0001", true, false), ch("0002", false, true)))))!!.first)
        assertNull(BleSerial.pick(listOf(BleSerial.Svc(u("180a"), listOf(ch("0001", true, true))))))
    }
}
