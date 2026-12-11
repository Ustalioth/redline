package dev.redline.telemetry

import dev.redline.obd.decode.CompiledConfig
import dev.redline.obd.decode.DataSourceConfig
import dev.redline.obd.transport.CommandGuard
import dev.redline.obd.transport.FakeElm
import dev.redline.obd.transport.FakeElm.Reply
import dev.redline.obd.transport.ForbiddenCommandException
import dev.redline.obd.transport.GuardResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TelemetryEngineTest {

    private val shippedText = File("../app/src/main/assets/datasources.json").readText()
    private val shipped: CompiledConfig = DataSourceConfig.load(shippedText)
    /** Config livrée avec les sources de couple standard (0162/0163) réactivées. */
    private val standardTorque: CompiledConfig = DataSourceConfig.load(
        shippedText.replace("\"enabled\": false,\n          \"formula\": \"torque_actual_pct", "\"enabled\": true,\n          \"formula\": \"torque_actual_pct")
    )

    private class Rig(val elm: FakeElm, val vehicle: SimulatedVehicle, val engine: TelemetryEngine, val events: MutableList<String>, val updates: MutableMap<String, Int>)

    private fun TestScope.rig(
        config: CompiledConfig = standardTorque,
        wrap: (FakeElm.Vehicle) -> FakeElm.Vehicle = { it },
    ): Rig {
        val clock = Clock { testScheduler.currentTime }
        val vehicle = SimulatedVehicle(clock)
        val elm = FakeElm(wrap(vehicle), latencyMs = 40)
        val engine = TelemetryEngine(elm, config, clock)
        val events = mutableListOf<String>()
        val updates = mutableMapOf<String, Int>()
        backgroundScope.launch { engine.run() }
        backgroundScope.launch { engine.events.collect { events += it } }
        backgroundScope.launch {
            var previous = VehicleData()
            engine.data.collect { d ->
                d.samples.forEach { (id, s) -> if (previous[id] != s) updates[id] = (updates[id] ?: 0) + 1 }
                previous = d
            }
        }
        return Rig(elm, vehicle, engine, events, updates)
    }

    @Test fun `simulation de bout en bout`() = runTest {
        val r = rig()
        testScheduler.advanceTimeBy(30_000)
        val status = r.engine.status.value
        assertIs<LinkStatus.Polling>(status, r.events.joinToString("\n"))

        val d = r.engine.data.value
        listOf("rpm", "torque", "coolant", "oil_temp", "battery", "torque_ref").forEach {
            assertNotNull(d[it], "$it absent. Journal :\n" + r.events.joinToString("\n"))
        }
        assertEquals(400.0, d.value("torque_ref"))
        assertTrue(d.value("rpm")!! in 500.0..4800.0)
        assertTrue(d.value("battery")!! in 13.0..15.0)
        // Le couple calculé correspond au modèle à la quantification de 1 % près (4 Nm).
        assertTrue(kotlin.math.abs(d.value("torque")!! - r.vehicle.torqueNm) < 60)

        // Multi-PID : couple et régime partagent le même horodatage.
        assertEquals(d["rpm"]!!.timeMs, d["torque_actual_pct"]!!.timeMs)
        // Fréquence des jauges principales réaliste (latence ELM 40 ms simulée).
        assertTrue(status.fastRateHz in 8.0..25.0, "fréquence ${status.fastRateHz}")
    }

    @Test fun `priorites de polling`() = runTest {
        val r = rig()
        testScheduler.advanceTimeBy(20_000)
        val rpm = r.updates["rpm"] ?: 0
        val coolant = r.updates["coolant"] ?: 0
        val battery = r.updates["battery"] ?: 0
        assertTrue(rpm > 150, "rpm : $rpm")
        assertTrue(coolant in 4..10, "eau toutes les 3 s : $coolant")
        assertTrue(battery in 7..14, "batterie toutes les 2 s : $battery")
        assertEquals(1, r.elm.received.count { it == "0163" || (it.startsWith("01") && "63" in it.chunked(2).drop(1)) })
    }

    @Test fun `seules des commandes autorisees sont envoyees`() = runTest {
        val r = rig()
        testScheduler.advanceTimeBy(15_000)
        r.elm.received.forEach { assertIs<GuardResult.Allowed>(CommandGuard.check(it), it) }
        assertTrue(r.elm.received.none { it.startsWith("22") }, "aucun DID Renault activé par défaut")
    }

    @Test fun `montee en temperature simulee`() = runTest {
        val r = rig()
        testScheduler.advanceTimeBy(5_000)
        val cold = r.engine.data.value.value("coolant")!!
        testScheduler.advanceTimeBy(120_000)
        val warm = r.engine.data.value.value("coolant")!!
        assertTrue(cold < 30 && warm > 80, "eau : $cold → $warm")
        assertTrue(r.engine.data.value.value("oil_temp")!! > 60)
    }

    @Test fun `contact coupe puis remis`() = runTest {
        val r = rig()
        testScheduler.advanceTimeBy(5_000)
        assertIs<LinkStatus.Polling>(r.engine.status.value)
        r.vehicle.ignitionOn = false
        testScheduler.advanceTimeBy(15_000)
        assertTrue(r.events.none { "abandonnée" in it }, "contact coupé ≠ source défaillante")
        val asleep = r.engine.status.value
        assertIs<LinkStatus.VehicleAsleep>(asleep, r.events.joinToString("\n"))
        assertEquals(12.5, asleep.voltage!!, 0.2)
        r.vehicle.ignitionOn = true
        testScheduler.advanceTimeBy(10_000)
        assertIs<LinkStatus.Polling>(r.engine.status.value)
    }

    @Test fun `reconnexion apres perte du Bluetooth`() = runTest {
        val r = rig()
        testScheduler.advanceTimeBy(5_000)
        r.elm.failNextConnect = true
        r.elm.dropConnection()
        testScheduler.advanceTimeBy(500)
        assertIs<LinkStatus.Reconnecting>(r.engine.status.value)
        testScheduler.advanceTimeBy(10_000)
        assertIs<LinkStatus.Polling>(r.engine.status.value, r.events.joinToString("\n"))
        assertTrue(r.events.any { "déconnecté" in it })
    }

    @Test fun `delai de reconnexion exponentiel plafonne`() {
        val b = Backoff()
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L), (0..6).map(b::delayFor))
    }

    @Test fun `repli quand le multi-PID n est pas supporte`() = runTest {
        val r = rig(wrap = { v ->
            FakeElm.Vehicle { req, h -> if (req.startsWith("01") && req.length > 4) Reply.NO_DATA else v.answer(req, h) }
        })
        testScheduler.advanceTimeBy(15_000)
        assertIs<LinkStatus.Polling>(r.engine.status.value)
        assertTrue(r.events.any { "multi-PID non supportées" in it })
        assertNotNull(r.engine.data.value["torque"])
        assertNotNull(r.engine.data.value["coolant"])
    }

    @Test fun `repli de source quand un PID n est pas supporte`() = runTest {
        // Véhicule qui n'annonce ni 5C (huile) ni 62/63 (couple) : comme une Talisman probable.
        val text = File("../app/src/main/assets/datasources.json").readText()
            .replace("\"did\": \"TODO\",\n          \"formula\": \"TODO\"", "\"did\": \"ABCD\",\n          \"formula\": \"A-40\"")
            .replace("\"enabled\": false,", "\"enabled\": true,")
            .replace("\"mustVaryWith\": \"rpm\",", "") // DID de test constant
        val config = DataSourceConfig.load(text)
        val r = rig(config) { v ->
            FakeElm.Vehicle { req, h ->
                when {
                    req == "0140" -> Reply.ecu("414040000000") // 0x42 seul : ni 0x5C ni 0x60
                    req == "0160" -> Reply.NO_DATA
                    req == "22ABCD" && h == "7E0" -> Reply.ecu("62ABCD82") // 0x82 - 40 = 90 °C
                    else -> v.answer(req, h)
                }
            }
        }
        testScheduler.advanceTimeBy(20_000)
        val d = r.engine.data.value
        assertEquals(90.0, d.value("oil_temp"), r.events.joinToString("\n"))
        assertEquals(90.0, d.value("torque")) // même DID de test pour le couple
        assertNull(d["torque_actual_pct"])
        assertTrue(r.elm.received.contains("ATSH7E0") && r.elm.received.contains("ATCRA7E8"))
        assertTrue(r.events.any { "torque : calcul dérivé impossible" in it }, r.events.joinToString("\n"))
    }

    /** Véhicule qui n'annonce aucun PID au-delà de 0x60 (ni 0162 ni 0163), config livrée telle quelle. */
    private fun noTorquePids(v: FakeElm.Vehicle) = FakeElm.Vehicle { req, h ->
        when (req) {
            "0140" -> Reply.ecu("4140" + "40000010") // 0x42 et 0x5C, pas 0x60
            "0160" -> Reply.NO_DATA
            else -> if (req.startsWith("01") && req.chunked(2).drop(1).any { it == "62" || it == "63" }) Reply.NO_DATA else v.answer(req, h)
        }
    }

    @Test fun `couple estime par la charge quand 0162 et 0163 manquent`() = runTest {
        val r = rig(wrap = ::noTorquePids)
        var checked = 0
        repeat(40) {
            testScheduler.advanceTimeBy(1_000)
            val d = r.engine.data.value
            val t = d.value("torque") ?: return@repeat
            val real = r.vehicle.torqueNm
            if (real > 50) {
                assertTrue(kotlin.math.abs(t - real) < 0.2 * real + 30, "estimé $t, réel $real. Journal :\n" + r.events.joinToString("\n"))
                checked++
            }
        }
        assertTrue(checked > 5, "pas assez de points en charge : $checked\n" + r.events.joinToString("\n"))
        assertNotNull(r.engine.data.value["engine_load"])
        assertNull(r.engine.data.value["torque_actual_pct"])
        assertTrue(r.events.any { "engine_load" in it && "0104" in it }, r.events.joinToString("\n"))
    }

    @Test fun `couple avec 0162 sans 0163`() = runTest {
        val r = rig(wrap = { v ->
            FakeElm.Vehicle { req, h ->
                if (req.startsWith("01") && req.chunked(2).drop(1).any { it == "63" }) {
                    if (req == "0163") Reply.NO_DATA
                    else v.answer(req.chunked(2).filter { it != "63" }.joinToString(""), h)
                } else v.answer(req, h)
            }
        })
        testScheduler.advanceTimeBy(20_000)
        val d = r.engine.data.value
        assertNull(d["torque_ref"])
        assertNotNull(d["torque_actual_pct"], r.events.joinToString("\n"))
        assertTrue(kotlin.math.abs(d.value("torque")!! - r.vehicle.torqueNm) < 60, r.events.joinToString("\n"))
        assertNull(d["engine_load"], "0104 inutile ici")
    }

    /** Remplace les données d'un PID dans les réponses mode 01 du simulateur. */
    private fun patchPid(v: FakeElm.Vehicle, pid: String, data: String) = FakeElm.Vehicle { req, h ->
        val pids = if (req.startsWith("01")) req.chunked(2).drop(1) else emptyList()
        if (pid !in pids || pids.any { it in setOf("00", "20", "40", "60") }) return@Vehicle v.answer(req, h)
        val others = pids.filter { it != pid }
        val base = if (others.isEmpty()) "41" else {
            val r = v.answer("01" + others.joinToString(""), h) as? Reply.Ecus ?: return@Vehicle Reply.NO_DATA
            r.responses.first().second
        }
        Reply.ecu(base + pid + data)
    }

    private fun Rig.assertTorqueFollows(context: String) {
        val d = engine.data.value
        val t = d.value("torque")
        assertNotNull(t, context)
        assertTrue(kotlin.math.abs(t - vehicle.torqueNm) < 0.2 * kotlin.math.abs(vehicle.torqueNm) + 40, "estimé $t, réel ${vehicle.torqueNm}\n$context")
    }

    @Test fun `couple de reference 0163 a zero`() = runTest {
        val r = rig(wrap = { patchPid(it, "63", "0000") })
        testScheduler.advanceTimeBy(60_000)
        assertEquals(0.0, r.engine.data.value.value("torque_ref"))
        assertTrue(r.events.any { "figée" in it }, r.events.joinToString("\n"))
        r.assertTorqueFollows(r.events.joinToString("\n"))
    }

    @Test fun `couple 0162 bloque a 0 pourcent`() = runTest {
        val r = rig(wrap = { patchPid(it, "62", "7D") })
        testScheduler.advanceTimeBy(90_000)
        assertTrue(r.events.count { "figée" in it } >= 2, r.events.joinToString("\n"))
        assertNotNull(r.engine.data.value["engine_load"], r.events.joinToString("\n"))
        r.assertTorqueFollows(r.events.joinToString("\n"))
    }

    @Test fun `config livree Talisman`() = runTest {
        // Comme la vraie voiture : 0162 toujours à 0 %, et trois calculateurs qui répondent à 7DF,
        // dont un avec une charge fausse. Seul le moteur (7E8) répond quand on l'adresse en 7E0.
        val r = rig(shipped) { v ->
            FakeElm.Vehicle { req, h ->
                val engine = v.answer(req, h)
                if (h != "7DF" || !req.startsWith("01") || engine !is Reply.Ecus) return@Vehicle engine
                val p = engine.responses.first().second
                val bogus = p.replace(Regex("^(41(?:0C....)?)04.."), "$1" + "0402").let { q -> if ("04" in req.chunked(2).drop(1)) q else q }
                Reply.Ecus(listOf("7E9" to bogus, "7E8" to p, "7EA" to p))
            }
        }
        testScheduler.advanceTimeBy(40_000)
        assertTrue(r.events.any { "adressé au calculateur 7E0" in it }, r.events.joinToString("\n"))
        assertTrue(r.elm.received.none { it == "0162" || it == "0163" })
        assertNotNull(r.engine.data.value["engine_load"])
        r.assertTorqueFollows(r.events.joinToString("\n"))
    }

    @Test fun `repli sur 7DF si le calculateur moteur ne repond pas`() = runTest {
        val r = rig(shipped) { v -> FakeElm.Vehicle { req, h -> if (h == "7E0" && req.startsWith("01")) Reply.NO_DATA else v.answer(req, h) } }
        testScheduler.advanceTimeBy(20_000)
        assertTrue(r.events.any { "retour à la requête générale 7DF" in it }, r.events.joinToString("\n"))
        assertNotNull(r.engine.data.value["rpm"])
        assertNotNull(r.engine.data.value["torque"])
    }

    @Test fun `reponse multi-PID incomplete`() = runTest {
        // Calculateur qui ne répond qu'au premier PID d'une requête groupée.
        val r = rig(wrap = { v ->
            FakeElm.Vehicle { req, h ->
                if (req.startsWith("01") && req.length > 4 && req.substring(2, 4) !in setOf("00", "20", "40", "60")) v.answer(req.substring(0, 4), h)
                else v.answer(req, h)
            }
        })
        testScheduler.advanceTimeBy(20_000)
        val d = r.engine.data.value
        listOf("rpm", "torque", "coolant", "oil_temp").forEach { assertNotNull(d[it], "$it absent\n" + r.events.joinToString("\n")) }
        assertTrue(r.events.none { "abandonnée" in it }, r.events.joinToString("\n"))
        assertTrue(r.events.any { "multi-PID incomplètes" in it })
    }

    @Test fun `console debug passe par la liste blanche`() = runTest {
        val r = rig()
        testScheduler.advanceTimeBy(5_000)
        val before = r.elm.received.size
        assertFailsWith<ForbiddenCommandException> { r.engine.sendRaw("04") }
        assertFailsWith<ForbiddenCommandException> { r.engine.sendRaw("2EF19001") }
        assertTrue(r.elm.received.drop(before).none { it == "04" || it.startsWith("2E") })
        val vin = r.engine.sendRaw("0902")
        assertIs<dev.redline.obd.elm.ElmResponse.Data>(vin)
    }
}
