package dev.redline.telemetry

import dev.redline.obd.decode.DataSourceConfig
import dev.redline.obd.elm.ElmResponse
import dev.redline.obd.transport.FakeElm
import dev.redline.obd.transport.FakeElm.Reply
import dev.redline.obd.transport.ForbiddenCommandException
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ConsoleAndSettingsTest {

    private val config = DataSourceConfig.load(File("../app/src/main/assets/datasources.json").readText())

    @Test fun `sequence UDS atomique puis retour des en-tetes du polling`() = runTest {
        val clock = Clock { testScheduler.currentTime }
        val sim = SimulatedVehicle(clock)
        val headersSeen = mutableListOf<Pair<String, String>>()
        val elm = FakeElm({ req, h ->
            headersSeen += req to h
            if (req == "22ABCD") (if (h == "7E0") Reply.ecu("62ABCD7D") else Reply.NO_DATA) else sim.answer(req, h)
        }, latencyMs = 40)
        val engine = TelemetryEngine(elm, config, clock)
        backgroundScope.launch { engine.run() }
        testScheduler.advanceTimeBy(5_000)

        val r = engine.sendSequence(listOf("ATSH7E0", "ATCRA7E8", "22ABCD"))
        assertIs<ElmResponse.Data>(r.last().second)
        val i = elm.received.lastIndexOf("22ABCD") - 2
        assertEquals(listOf("ATSH7E0", "ATCRA7E8", "22ABCD"), elm.received.subList(i, i + 3), "aucune requête de polling intercalée")

        testScheduler.advanceTimeBy(2_000)
        // Le polling a renvoyé ses en-têtes (calculateur moteur) avant de reprendre le mode 01.
        val after = elm.received.drop(i + 3)
        assertEquals(listOf("ATSH7E0", "ATCRA7E8"), after.take(2), after.take(5).toString())
        assertTrue(headersSeen.last { it.first.startsWith("01") }.second == "7E0")
    }

    @Test fun `sequence refusee en bloc si une commande est interdite`() = runTest {
        val clock = Clock { testScheduler.currentTime }
        val elm = FakeElm(SimulatedVehicle(clock), latencyMs = 40)
        val engine = TelemetryEngine(elm, config, clock)
        backgroundScope.launch { engine.run() }
        testScheduler.advanceTimeBy(5_000)
        val before = elm.received.size
        assertFailsWith<ForbiddenCommandException> { engine.sendSequence(listOf("ATSH7E0", "1003", "22ABCD")) }
        assertTrue(elm.received.drop(before).none { it == "ATSH7E0" || it == "1003" })
    }

    @Test fun `polling suspendu sans conclure au contact coupe`() = runTest {
        val clock = Clock { testScheduler.currentTime }
        val elm = FakeElm(SimulatedVehicle(clock), latencyMs = 40)
        val engine = TelemetryEngine(elm, config, clock)
        backgroundScope.launch { engine.run() }
        testScheduler.advanceTimeBy(5_000)
        engine.pollingPaused = true
        testScheduler.advanceTimeBy(500)
        val n = elm.received.size
        testScheduler.advanceTimeBy(10_000)
        assertEquals(n, elm.received.size, "rien n'est envoyé pendant la pause")
        assertIs<LinkStatus.Polling>(engine.status.value)
        engine.pollingPaused = false
        testScheduler.advanceTimeBy(1_000)
        assertTrue(elm.received.size > n)
    }

    @Test fun `validation des reglages`() {
        assertTrue(DashboardSettings().problems().isEmpty())
        assertTrue(DashboardSettings(maxPowerHp = 0.0).problems().isNotEmpty())
        assertTrue(DashboardSettings(coolant = TemperatureThresholds(60.0, 50.0, 115.0)).problems().any { "eau" in it })
        assertTrue(DashboardSettings(battery = BatteryThresholds(chargingFrom = 15.5)).problems().any { "batterie" in it })
    }
}
