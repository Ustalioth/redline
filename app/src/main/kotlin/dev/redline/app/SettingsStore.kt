package dev.redline.app

import android.content.Context
import dev.redline.telemetry.BatteryThresholds
import dev.redline.telemetry.DashboardSettings
import dev.redline.telemetry.TemperatureThresholds

/** Persistance des réglages d'affichage. */
class SettingsStore(context: Context) {

    enum class PhoneTheme(val label: String) { AUTO("Selon le téléphone"), DAY("Jour"), NIGHT("Nuit") }

    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun load(): DashboardSettings {
        val d = DashboardSettings()
        fun g(key: String, def: Double) = if (prefs.contains(key)) prefs.getFloat(key, 0f).toDouble() else def
        return d.copy(
            maxPowerHp = g("maxPowerHp", d.maxPowerHp),
            maxTorqueNm = g("maxTorqueNm", d.maxTorqueNm),
            peakHoldMs = (g("peakHoldS", d.peakHoldMs / 1000.0) * 1000).toLong(),
            coolant = TemperatureThresholds(g("coolantCold", d.coolant.coldBelow), g("coolantWarn", d.coolant.warningAbove), g("coolantCrit", d.coolant.criticalAbove)),
            oil = TemperatureThresholds(g("oilCold", d.oil.coldBelow), g("oilWarn", d.oil.warningAbove), g("oilCrit", d.oil.criticalAbove)),
            battery = BatteryThresholds(
                criticalBelow = g("batCrit", d.battery.criticalBelow),
                lowBelow = g("batLow", d.battery.lowBelow),
                chargingFrom = g("batChargeFrom", d.battery.chargingFrom),
                chargingTo = g("batChargeTo", d.battery.chargingTo),
                criticalAbove = g("batOver", d.battery.criticalAbove),
            ),
        )
    }

    fun save(s: DashboardSettings) {
        prefs.edit()
            .putFloat("maxPowerHp", s.maxPowerHp.toFloat())
            .putFloat("maxTorqueNm", s.maxTorqueNm.toFloat())
            .putFloat("peakHoldS", (s.peakHoldMs / 1000.0).toFloat())
            .putFloat("coolantCold", s.coolant.coldBelow.toFloat())
            .putFloat("coolantWarn", s.coolant.warningAbove.toFloat())
            .putFloat("coolantCrit", s.coolant.criticalAbove.toFloat())
            .putFloat("oilCold", s.oil.coldBelow.toFloat())
            .putFloat("oilWarn", s.oil.warningAbove.toFloat())
            .putFloat("oilCrit", s.oil.criticalAbove.toFloat())
            .putFloat("batCrit", s.battery.criticalBelow.toFloat())
            .putFloat("batLow", s.battery.lowBelow.toFloat())
            .putFloat("batChargeFrom", s.battery.chargingFrom.toFloat())
            .putFloat("batChargeTo", s.battery.chargingTo.toFloat())
            .putFloat("batOver", s.battery.criticalAbove.toFloat())
            .apply()
    }

    fun reset() = prefs.edit().clear().apply()

    var dashStyle: dev.redline.render.DashStyle
        get() = runCatching { dev.redline.render.DashStyle.valueOf(prefs.getString("dashStyle", null)!!) }.getOrDefault(dev.redline.render.DashStyle.SPORT)
        set(v) = prefs.edit().putString("dashStyle", v.name).apply()

    var phoneTheme: PhoneTheme
        get() = runCatching { PhoneTheme.valueOf(prefs.getString("phoneTheme", null)!!) }.getOrDefault(PhoneTheme.AUTO)
        set(v) = prefs.edit().putString("phoneTheme", v.name).apply()
}
