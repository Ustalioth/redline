package dev.redline.telemetry

import dev.redline.obd.decode.Hex
import dev.redline.obd.decode.StandardPids
import dev.redline.obd.transport.FakeElm
import dev.redline.obd.transport.FakeElm.Reply
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Véhicule simulé, branché derrière [FakeElm] : toute la chaîne (liste blanche, parsing,
 * polling, décodage) tourne comme avec la vraie voiture.
 *
 * Modèle : 2.0 dCi 200 ch / 400 Nm, cycle de conduite répété (ralenti, accélération pied
 * au plancher sur 3 rapports, croisière, reprise, frein moteur), montée en température
 * accélérée d'un facteur [warmupSpeed].
 */
class SimulatedVehicle(
    private val clock: Clock,
    seed: Long = 42,
    private val warmupSpeed: Double = 6.0,
    ambientC: Double = 12.0,
) : FakeElm.Vehicle {

    /** Contact : à `false`, le véhicule ne répond plus (test du mode veille). */
    @Volatile var ignitionOn = true

    var rpm = 800.0; private set
    var torqueNm = 0.0; private set
    var coolantC = ambientC; private set
    var oilC = ambientC; private set
    var batteryV = 14.4; private set
    var speedKmh = 0.0; private set

    private val random = Random(seed)
    private var lastMs: Long? = null
    private var phase: Phase = Phase.Idle(4.0)
    private var load = 0.0 // -1 (frein moteur) … 1 (pied au plancher)

    private sealed interface Phase {
        var remaining: Double
        class Idle(override var remaining: Double) : Phase
        class Pull(var gear: Int, var shiftCut: Double = 0.0, override var remaining: Double = 60.0) : Phase
        class Cruise(override var remaining: Double, val rpm: Double) : Phase
        class Overtake(override var remaining: Double) : Phase
        class Coast(override var remaining: Double) : Phase
    }

    private val supported = setOf(
        0x01, 0x04, 0x05, 0x0B, 0x0C, 0x0D, 0x0F, 0x10, 0x11, 0x1C, 0x1F, 0x20,
        0x21, 0x2F, 0x31, 0x33, 0x40,
        0x42, 0x46, 0x49, 0x4D, 0x5C, 0x60,
        0x62, 0x63,
    )

    override fun voltage(): Double? {
        advance()
        return if (ignitionOn) batteryV else 12.5
    }

    override fun answer(request: String, header: String): Reply {
        advance()
        if (!ignitionOn) return Reply.NO_DATA
        val bytes = Hex.decode(request)
        return when (bytes[0].toInt() and 0xFF) {
            0x01 -> mode01(bytes.drop(1).map { it.toInt() and 0xFF })
            0x09 -> if (bytes.getOrNull(1)?.toInt() == 0x02) Reply.ecu("490201" + Hex.encode(VIN.toByteArray())) else Reply.NO_DATA
            0x22 -> Reply.ecu("7F2231", header = "7E8") // DID Renault inconnus du simulateur
            else -> Reply.Raw("?")
        }
    }

    private fun mode01(pids: List<Int>): Reply {
        val sb = StringBuilder("41")
        var any = false
        for (pid in pids) {
            val data = pidData(pid) ?: continue
            sb.append("%02X".format(pid)).append(Hex.encode(data))
            any = true
        }
        return if (any) Reply.ecu(sb.toString()) else Reply.NO_DATA
    }

    private fun pidData(pid: Int): ByteArray? {
        if (pid in StandardPids.SUPPORT_PIDS) return bitmap(pid)
        if (pid !in supported) return null
        fun u8(v: Double) = byteArrayOf(v.roundToInt().coerceIn(0, 255).toByte())
        fun u16(v: Double) = v.roundToInt().coerceIn(0, 65535).let { byteArrayOf((it shr 8).toByte(), it.toByte()) }
        return when (pid) {
            // Diesel (SAE J1979) : charge = couple / couple maxi au régime courant.
            0x04 -> u8(torqueNm.coerceAtLeast(0.0) / fullLoadTorque(rpm) * 255)
            0x05 -> u8(coolantC + 40)
            0x0C -> u16(rpm * 4)
            0x0D -> u8(speedKmh)
            0x0F -> u8(25.0 + 40)
            0x42 -> u16(batteryV * 1000)
            0x5C -> u8(oilC + 40)
            0x62 -> u8(torqueNm / REFERENCE_TORQUE * 100 + 125)
            0x63 -> u16(REFERENCE_TORQUE)
            else -> ByteArray(StandardPids.dataLength(pid) ?: 1)
        }
    }

    private fun bitmap(base: Int): ByteArray {
        var mask = 0L
        for (p in supported) if (p in base + 1..base + 32) mask = mask or (1L shl (32 - (p - base)))
        return byteArrayOf((mask shr 24).toByte(), (mask shr 16).toByte(), (mask shr 8).toByte(), mask.toByte())
    }

    // ---- Physique -------------------------------------------------------------------

    @Synchronized
    private fun advance() {
        val now = clock.nowMs()
        val last = lastMs ?: now
        lastMs = now
        var dt = (now - last) / 1000.0
        while (dt > 0) {
            val step = minOf(dt, 0.02)
            step(step)
            dt -= step
        }
    }

    private fun step(dt: Double) {
        if (!ignitionOn) {
            rpm = 0.0; torqueNm = 0.0; speedKmh = 0.0
            batteryV += (12.5 - batteryV) * (1 - exp(-dt / 5))
            return
        }
        driver(dt)

        // Couple : suit la consigne avec le temps de réponse du turbo.
        val target = when {
            load >= 0 -> IDLE_TORQUE + (fullLoadTorque(rpm) - IDLE_TORQUE) * load
            else -> ENGINE_BRAKE_TORQUE * -load
        }
        val tau = if (target > torqueNm) 0.35 else 0.12
        torqueNm += (target - torqueNm) * (1 - exp(-dt / tau)) + random.nextDouble(-1.5, 1.5)

        // Températures : montée accélérée, thermostat vers 90 °C, huile en retard sur l'eau.
        val l = load.coerceAtLeast(0.0)
        if (coolantC < 88) coolantC += dt * warmupSpeed * (0.08 + 0.12 * l)
        else coolantC += (90 + 5 * l - coolantC) * (1 - exp(-dt / 20))
        oilC += (coolantC + 6 + 10 * l - oilC) * (1 - exp(-dt * warmupSpeed / 180))

        // Batterie : alternateur, charge plus forte à froid.
        val warm = ((coolantC - 20) / 70).coerceIn(0.0, 1.0)
        val targetV = 14.45 - 0.55 * warm - 0.1 * l
        batteryV += (targetV - batteryV) * (1 - exp(-dt / 3)) + random.nextDouble(-0.004, 0.004)
    }

    private fun driver(dt: Double) {
        val p = phase
        p.remaining -= dt
        when (p) {
            is Phase.Idle -> {
                load = 0.0
                rpm = approach(rpm, 800.0 + 15 * sin(clockSeconds() * 2 * PI * 0.7), 900.0, dt)
                speedKmh = approach(speedKmh, 0.0, 8.0, dt)
                if (p.remaining <= 0) phase = Phase.Pull(gear = 1).also { rpm = 1200.0 }
            }
            is Phase.Pull -> {
                if (p.shiftCut > 0) {
                    p.shiftCut -= dt
                    load = -0.2
                    if (p.shiftCut <= 0) rpm *= 0.62
                } else {
                    load = 1.0
                    rpm += GEAR_RPM_RATE[p.gear - 1] * (torqueNm / 400.0).coerceAtLeast(0.2) * dt
                    if (rpm >= 4200) {
                        if (p.gear < 3) { p.gear++; p.shiftCut = 0.35 }
                        else phase = Phase.Cruise(random.nextDouble(8.0, 14.0), random.nextDouble(1700.0, 2200.0))
                    }
                }
                speedKmh += dt * 3.6 * (torqueNm.coerceAtLeast(0.0) / 400.0) * 4
            }
            is Phase.Cruise -> {
                load = 0.22 + 0.05 * sin(clockSeconds() * 0.9)
                rpm = approach(rpm, p.rpm, 1500.0, dt)
                if (p.remaining <= 0) phase = if (random.nextBoolean()) Phase.Overtake(random.nextDouble(4.0, 7.0)) else Phase.Coast(random.nextDouble(4.0, 6.0))
            }
            is Phase.Overtake -> {
                load = 0.75
                rpm = (rpm + 450 * dt).coerceAtMost(3900.0)
                if (p.remaining <= 0) phase = Phase.Coast(random.nextDouble(4.0, 6.0))
            }
            is Phase.Coast -> {
                load = -1.0
                rpm = (rpm - 380 * dt).coerceAtLeast(1100.0)
                speedKmh = (speedKmh - 6 * dt).coerceAtLeast(0.0)
                if (p.remaining <= 0) phase = if (random.nextInt(3) == 0) Phase.Idle(random.nextDouble(3.0, 6.0))
                else Phase.Cruise(random.nextDouble(6.0, 10.0), random.nextDouble(1600.0, 2100.0))
            }
        }
    }

    private fun clockSeconds() = (lastMs ?: 0L) / 1000.0

    private fun approach(v: Double, target: Double, ratePerSec: Double, dt: Double): Double {
        val d = target - v
        val max = ratePerSec * dt
        return if (kotlin.math.abs(d) <= max) target else v + max * kotlin.math.sign(d)
    }

    companion object {
        const val REFERENCE_TORQUE = 400.0
        const val IDLE_TORQUE = 20.0
        const val ENGINE_BRAKE_TORQUE = -35.0
        const val VIN = "VF1RFD00SIMUL0001"
        private val GEAR_RPM_RATE = doubleArrayOf(2600.0, 1500.0, 950.0)

        /** Courbe pleine charge (tr/min → Nm), environ 200 ch à 3750 tr/min. */
        private val CURVE = listOf(
            800.0 to 180.0, 1250.0 to 300.0, 1750.0 to 400.0, 2500.0 to 400.0,
            3000.0 to 395.0, 3750.0 to 374.0, 4250.0 to 320.0, 4600.0 to 270.0,
        )

        fun fullLoadTorque(rpm: Double): Double {
            if (rpm <= CURVE.first().first) return CURVE.first().second
            if (rpm >= CURVE.last().first) return CURVE.last().second
            val i = CURVE.indexOfFirst { it.first >= rpm }
            val (r0, t0) = CURVE[i - 1]
            val (r1, t1) = CURVE[i]
            return t0 + (t1 - t0) * (rpm - r0) / (r1 - r0)
        }
    }
}
