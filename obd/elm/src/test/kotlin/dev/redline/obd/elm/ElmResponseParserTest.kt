package dev.redline.obd.elm

import dev.redline.obd.decode.Hex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ElmResponseParserTest {

    private fun data(cmd: String, raw: String, bits: Int? = null): ElmResponse.Data {
        val r = ElmResponseParser.parse(cmd, raw, bits)
        assertIs<ElmResponse.Data>(r, "réponse : $r")
        return r
    }

    @Test fun `reponse simple sans espaces`() {
        val r = data("010C", "410C1AF8\r\r")
        assertContentEquals(Hex.decode("410C1AF8"), r.first)
        assertNull(r.messages.single().header)
    }

    @Test fun `reponse avec espaces, echo et prompt`() {
        val r = data("010C", "010C\r41 0C 1A F8 \r\r>")
        assertContentEquals(Hex.decode("410C1AF8"), r.first)
    }

    @Test fun `SEARCHING et BUS INIT ignores`() {
        assertEquals(1, data("0100", "SEARCHING...\r4100BE3EB811\r\r").messages.size)
        assertEquals(1, data("0100", "BUS INIT: ...OK\r4100BE3EB811\r").messages.size)
    }

    @Test fun `plusieurs calculateurs sans en-tetes`() {
        val r = data("0100", "4100BE3EB811\r4100983B0011\r")
        assertEquals(2, r.messages.size)
    }

    @Test fun `multi-trame sans en-tetes (VIN)`() {
        val raw = "014\r0: 49 02 01 56 46 31\r1: 52 46 41 30 30 30 30\r2: 31 32 33 34 35 36 37\r\r"
        val r = data("0902", raw)
        val p = r.first
        assertEquals(20, p.size)
        assertEquals("VF1RFA00001234567", String(p.copyOfRange(3, p.size), Charsets.US_ASCII))
    }

    @Test fun `trame simple avec en-tetes 11 bits`() {
        val r = data("010C", "7E8 04 41 0C 1A F8\r", 11)
        val m = r.messages.single()
        assertEquals("7E8", m.header)
        assertContentEquals(Hex.decode("410C1AF8"), m.payload)
    }

    @Test fun `trame avec bourrage ignore la fin`() {
        val r = data("0100", "7E80641 00BE3EB811AA\r", 11)
        assertContentEquals(Hex.decode("4100BE3EB811"), r.first)
    }

    @Test fun `en-tetes 29 bits`() {
        val r = data("010C", "18DAF110 04 41 0C 1A F8\r", 29)
        assertEquals("18DAF110", r.messages.single().header)
    }

    @Test fun `multi-trame avec en-tetes et deux calculateurs entrelaces`() {
        val raw = listOf(
            "7E8 10 0B 62 F1 90 41 42 43",
            "7E9 03 41 0C 00",
            "7E8 21 44 45 46 47 48 00 00",
        ).joinToString("\r")
        val r = data("22F190", raw, 11)
        assertEquals(2, r.messages.size)
        val vin = r.messages.first { it.header == "7E8" }
        assertContentEquals(Hex.decode("62F190414243444546474800").copyOf(11), vin.payload)
    }

    @Test fun `response pending 78 filtree`() {
        val r = data("22F190", "7E8 03 7F 22 78\r7E8 05 62 F1 90 12 34\r", 11)
        assertContentEquals(Hex.decode("62F1901234"), r.messages.single().payload)
    }

    @Test fun `erreurs ELM`() {
        mapOf(
            "NO DATA\r" to ElmError.NO_DATA,
            "SEARCHING...\rUNABLE TO CONNECT\r" to ElmError.UNABLE_TO_CONNECT,
            "CAN ERROR\r" to ElmError.CAN_ERROR,
            "STOPPED\r" to ElmError.STOPPED,
            "BUS INIT: ...ERROR\r" to ElmError.BUS_INIT_ERROR,
            "BUFFER FULL\r" to ElmError.BUFFER_FULL,
            "?\r" to ElmError.UNKNOWN_COMMAND,
            "ERR94\r" to ElmError.INTERNAL_ERROR,
            "<RX ERROR\r" to ElmError.RX_ERROR,
            "" to ElmError.NO_DATA,
        ).forEach { (raw, err) ->
            val r = ElmResponseParser.parse("010C", raw)
            assertIs<ElmResponse.Error>(r, raw)
            assertEquals(err, r.error, raw)
        }
    }

    @Test fun `reponse illisible`() {
        val r = ElmResponseParser.parse("010C", "41 0C 1Aÿ?? garbage\r")
        assertIs<ElmResponse.Error>(r)
        assertEquals(ElmError.GARBAGE, r.error)
        assertIs<ElmResponse.Error>(ElmResponseParser.parse("010C", "7E8 10 0B 62 F1 90 41 42 43\r", 11))
    }

    @Test fun `commandes AT`() {
        val ok = ElmResponseParser.parse("ATE0", "ATE0\rOK\r\r")
        assertIs<ElmResponse.Text>(ok)
        assertTrue(ok.isOk)
        val z = ElmResponseParser.parse("ATZ", "ATZ\r\r\rELM327 v1.5\r\r")
        assertIs<ElmResponse.Text>(z)
        assertEquals(listOf("ELM327 V1.5"), z.lines)
        val rv = ElmResponseParser.parse("ATRV", "12.6V\r")
        assertEquals(listOf("12.6V"), (rv as ElmResponse.Text).lines)
        assertIs<ElmResponse.Error>(ElmResponseParser.parse("ATXX", "?\r"))
    }
}
