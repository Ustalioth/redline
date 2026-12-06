package dev.redline.obd.elm

import dev.redline.obd.decode.ElmSettings
import dev.redline.obd.decode.Hex
import dev.redline.obd.transport.FakeElm
import dev.redline.obd.transport.FakeElm.Reply
import dev.redline.obd.transport.ForbiddenCommandException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ElmSessionTest {

    /** Véhicule minimal : Talisman fictive, réponses plausibles. */
    private val vehicle = FakeElm.Vehicle { req, _ ->
        when (req) {
            "0100" -> Reply.ecu("4100BE3EB811")
            "0120" -> Reply.ecu("41208005B001")
            "0140" -> Reply.ecu("4140FED08401")
            "0160" -> Reply.ecu("416060000000")
            "010C" -> Reply.ecu("410C1AF8")
            "0105" -> Reply.ecu("41057D")
            "010C6263" -> Reply.ecu("410C1AF8628C6301AE")
            "0902" -> Reply.ecu("490201" + Hex.encode("VF1RFD00012345678".toByteArray()))
            else -> Reply.NO_DATA
        }
    }

    private suspend fun open(elm: FakeElm) = ElmSession(elm.connect())

    @Test fun `initialisation complete`() = runTest {
        val elm = FakeElm(vehicle, voltage = 12.4)
        val session = open(elm)
        val r = ElmInitializer(ElmSettings(protocol = "6")).initialize(session)
        assertIs<InitResult.Ready>(r)
        assertEquals("ELM327 V1.5", r.info.version)
        assertEquals("6", r.info.protocol)
        assertEquals(12.4, r.info.voltage)
        assertEquals(listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATRV", "ATSP6", "0100", "ATDPN"), elm.received)
        assertTrue(!elm.echo && !elm.spaces && !elm.headers)
    }

    @Test fun `contact coupe donne NoVehicle et essaie le protocole de repli`() = runTest {
        val elm = FakeElm({ _, _ -> Reply.Raw("UNABLE TO CONNECT") })
        val r = ElmInitializer(ElmSettings(protocol = "6", fallbackProtocol = "0")).initialize(open(elm))
        assertIs<InitResult.NoVehicle>(r)
        assertTrue("ATSP0" in elm.received)
    }

    @Test fun `dongle muet donne Failed`() = runTest {
        val elm = FakeElm({ _, _ -> Reply.Silent })
        val conn = elm.connect()
        conn.close() // rien ne reviendra jamais
        assertFailsWith<ConnectionLostException> { ElmInitializer().initialize(ElmSession(conn)) }
    }

    @Test fun `reponses decoupees octet par octet`() = runTest {
        val elm = FakeElm(vehicle, chunkSize = 1)
        val s = open(elm)
        ElmInitializer().initialize(s)
        val r = s.execute("010C")
        assertIs<ElmResponse.Data>(r)
        assertContentEquals(Hex.decode("410C1AF8"), r.first)
    }

    @Test fun `multi-PID couple et regime`() = runTest {
        val s = open(FakeElm(vehicle))
        ElmInitializer().initialize(s)
        val r = s.execute("010C6263") as ElmResponse.Data
        assertContentEquals(Hex.decode("410C1AF8628C6301AE"), r.first)
    }

    @Test fun `VIN multi-trame avec et sans en-tetes`() = runTest {
        val elm = FakeElm(vehicle)
        val s = open(elm)
        ElmInitializer().initialize(s)
        val vin = (s.execute("0902") as ElmResponse.Data).first
        assertEquals("VF1RFD00012345678", String(vin.copyOfRange(3, vin.size), Charsets.US_ASCII))

        s.execute("ATH1")
        assertTrue(s.headersOn)
        val m = (s.execute("0902") as ElmResponse.Data).messages.single()
        assertEquals("7E8", m.header)
        assertEquals("VF1RFD00012345678", String(m.payload.copyOfRange(3, m.payload.size), Charsets.US_ASCII))
        s.execute("ATH0")
        assertTrue(!s.headersOn)
    }

    @Test fun `timeout puis reprise`() = runTest {
        var silent = true
        val elm = FakeElm({ req, _ -> if (silent && req == "0105") Reply.Silent else vehicle.answer(req, "7DF") })
        val s = open(elm)
        ElmInitializer().initialize(s)
        assertEquals(ElmResponse.Timeout, s.execute("0105"))
        silent = false
        val r = s.execute("010C")
        assertIs<ElmResponse.Data>(r)
        assertContentEquals(Hex.decode("410C1AF8"), r.first)
    }

    @Test fun `commande interdite jamais transmise`() = runTest {
        val elm = FakeElm(vehicle)
        val s = open(elm)
        listOf("04", "1101", "2EF19001", "ATCAF0", "", "010C\r04").forEach {
            assertFailsWith<ForbiddenCommandException>(it) { s.execute(it) }
        }
        assertTrue(elm.received.isEmpty(), "rien ne doit atteindre le dongle : ${elm.received}")
    }

    @Test fun `perte de connexion signalee proprement`() = runTest {
        val elm = FakeElm(vehicle)
        val s = open(elm)
        ElmInitializer().initialize(s)
        elm.dropConnection()
        assertFailsWith<ConnectionLostException> { s.execute("010C") }
    }

    @Test fun `journal des echanges`() = runTest {
        val s = open(FakeElm(vehicle))
        val log = mutableListOf<ElmExchange>()
        s.listener = { log += it }
        s.execute("ATZ")
        s.execute("010C")
        assertEquals(listOf("ATZ", "010C"), log.map { it.command })
        assertIs<ElmResponse.Data>(log[1].response)
    }

    @Test fun `decouverte des PID`() = runTest {
        val s = open(FakeElm(vehicle))
        ElmInitializer().initialize(s)
        val d = PidDiscovery.discover(s)
        assertTrue(d.supports(0x0C) && d.supports(0x05))
        assertTrue(d.supports(0x62) && d.supports(0x63))
        assertTrue(d.supports(0x42))
        assertEquals(4, d.log.size, d.log.joinToString("\n"))
        assertTrue(d.log[0].startsWith("0100 → 4100BE3EB811 : 01,03,04"))
    }

    @Test fun `decouverte s arrete quand la plage suivante n est pas annoncee`() = runTest {
        val elm = FakeElm({ req, _ -> if (req == "0100") Reply.ecu("4100BE3EB810") else Reply.NO_DATA })
        val s = open(elm)
        ElmInitializer().initialize(s)
        val d = PidDiscovery.discover(s)
        assertEquals(1, d.log.size)
        assertTrue("0120" !in elm.received)
    }
}
