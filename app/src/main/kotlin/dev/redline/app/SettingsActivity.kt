package dev.redline.app

import android.net.Uri
import android.os.Bundle
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import dev.redline.app.Ui.button
import dev.redline.app.Ui.numberRow
import dev.redline.app.Ui.page
import dev.redline.app.Ui.section
import dev.redline.app.Ui.text
import dev.redline.telemetry.BatteryThresholds
import dev.redline.telemetry.DashboardSettings
import dev.redline.telemetry.TemperatureThresholds
import dev.redline.telemetry.problems

/** Réglages d'affichage et gestion du fichier de sources de données. */
class SettingsActivity : AppCompatActivity() {

    internal val fields = mutableMapOf<String, EditText>()
    internal lateinit var errors: TextView
        private set
    private lateinit var configInfo: TextView
    private lateinit var form: LinearLayout

    private val importConfig = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(::import) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = page()
        root.addView(text("Réglages", 26f, bold = true))
        form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(form)
        buildForm(hub.settings)

        errors = text("", 14f).apply { setTextColor(Ui.ERROR) }
        root.addView(errors)
        root.addView(button("Enregistrer") { save() })
        root.addView(button("Valeurs par défaut") {
            hub.updateSettings(DashboardSettings())
            form.removeAllViews(); fields.clear(); buildForm(hub.settings)
            Toast.makeText(this, "Valeurs par défaut rétablies", Toast.LENGTH_SHORT).show()
        })

        root.addView(section("Style du tableau de bord"))
        val styles = RadioGroup(this)
        dev.redline.render.DashStyle.entries.forEach { st ->
            styles.addView(RadioButton(this).apply {
                id = android.view.View.generateViewId()
                text = when (st) {
                    dev.redline.render.DashStyle.SPORT -> "Sport : cadrans à aiguille, zone rouge"
                    dev.redline.render.DashStyle.NEON -> "Néon : arcs lumineux cyan"
                }
                setTextColor(android.graphics.Color.WHITE)
                isChecked = hub.dashStyle == st
                setOnClickListener { hub.updateDashStyle(st) }
            })
        }
        root.addView(styles)

        root.addView(section("Thème du téléphone"))
        root.addView(text("Dans Android Auto, le thème suit toujours la voiture (jour/nuit).", 13f, dim = true))
        val themes = RadioGroup(this)
        SettingsStore.PhoneTheme.entries.forEach { t ->
            themes.addView(RadioButton(this).apply {
                id = android.view.View.generateViewId(); text = t.label; setTextColor(android.graphics.Color.WHITE)
                isChecked = hub.settingsStore.phoneTheme == t
                setOnClickListener { hub.settingsStore.phoneTheme = t }
            })
        }
        root.addView(themes)

        root.addView(section("Sources de données (datasources.json)"))
        configInfo = text("", 14f)
        root.addView(configInfo)
        root.addView(button("Créer le fichier modifiable (copie de la config intégrée)") { createEditable() })
        root.addView(button("Importer un fichier…") { importConfig.launch(arrayOf("application/json", "text/plain", "*/*")) })
        root.addView(button("Recharger la config") { hub.reloadConfig(); refreshConfigInfo(); toast("Config rechargée") })
        root.addView(button("Revenir à la config intégrée") {
            hub.overrideFile.delete(); hub.reloadConfig(); refreshConfigInfo(); toast("Config intégrée rétablie")
        })
        refreshConfigInfo()
    }

    private fun buildForm(s: DashboardSettings) {
        fun add(key: String, label: String, value: Double) {
            val (row, f) = numberRow(label, value)
            fields[key] = f
            form.addView(row)
        }
        form.addView(section("Échelles"))
        add("maxPowerHp", "Puissance max (ch)", s.maxPowerHp)
        add("maxTorqueNm", "Couple max (Nm)", s.maxTorqueNm)
        add("peakHoldS", "Maintien du pic (s)", s.peakHoldMs / 1000.0)
        form.addView(section("Température d'eau (°C)"))
        add("coolantCold", "Froid en dessous de", s.coolant.coldBelow)
        add("coolantWarn", "Chaud au-dessus de", s.coolant.warningAbove)
        add("coolantCrit", "Alerte au-dessus de", s.coolant.criticalAbove)
        form.addView(section("Température d'huile (°C)"))
        add("oilCold", "Froid en dessous de", s.oil.coldBelow)
        add("oilWarn", "Chaud au-dessus de", s.oil.warningAbove)
        add("oilCrit", "Alerte au-dessus de", s.oil.criticalAbove)
        form.addView(section("Batterie (V)"))
        add("batCrit", "Faible en dessous de", s.battery.criticalBelow)
        add("batLow", "Basse en dessous de", s.battery.lowBelow)
        add("batChargeFrom", "Charge à partir de", s.battery.chargingFrom)
        add("batChargeTo", "Charge jusqu'à", s.battery.chargingTo)
        add("batOver", "Surtension au-dessus de", s.battery.criticalAbove)
    }

    internal fun save() {
        val v = fields.mapValues { (_, f) -> f.text.toString().replace(',', '.').toDoubleOrNull() }
        val missing = v.filterValues { it == null }.keys
        if (missing.isNotEmpty()) { errors.text = "Valeur numérique attendue." ; return }
        fun g(k: String) = v.getValue(k)!!
        val s = hub.settings.copy(
            maxPowerHp = g("maxPowerHp"),
            maxTorqueNm = g("maxTorqueNm"),
            peakHoldMs = (g("peakHoldS") * 1000).toLong(),
            coolant = TemperatureThresholds(g("coolantCold"), g("coolantWarn"), g("coolantCrit")),
            oil = TemperatureThresholds(g("oilCold"), g("oilWarn"), g("oilCrit")),
            battery = BatteryThresholds(g("batCrit"), g("batLow"), g("batChargeFrom"), g("batChargeTo"), g("batOver")),
        )
        val problems = s.problems()
        if (problems.isNotEmpty()) { errors.text = problems.joinToString("\n"); return }
        errors.text = ""
        hub.updateSettings(s)
        toast("Réglages enregistrés")
    }

    private fun refreshConfigInfo() {
        hub.config // force le chargement
        configInfo.text = buildString {
            append(if (hub.configFromOverride) "Utilisée : fichier personnalisé" else "Utilisée : config intégrée à l'APK")
            append("\nFichier modifiable : ").append(hub.overrideFile.path)
            append(if (hub.overrideFile.exists()) " (présent)" else " (absent)")
            hub.configError?.let { append("\n\n⚠ Fichier personnalisé invalide, ignoré :\n").append(it) }
            append("\n\nPour l'éditer depuis l'ordinateur :\nadb pull ").append(hub.overrideFile.path)
            append("\nadb push datasources.json ").append(hub.overrideFile.path)
            append("\npuis « Recharger la config ».")
        }
    }

    private fun createEditable() {
        if (hub.overrideFile.exists()) { toast("Le fichier existe déjà"); return }
        hub.overrideFile.parentFile?.mkdirs()
        hub.overrideFile.writeText(hub.builtInConfigText())
        hub.reloadConfig()
        refreshConfigInfo()
        toast("Fichier créé")
    }

    private fun import(uri: Uri) {
        val text = runCatching { contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() } }.getOrElse {
            toast("Lecture impossible : ${it.message}"); return
        }
        hub.checkConfig(text)?.let { problem ->
            configInfo.text = "⚠ Fichier refusé, rien n'a changé :\n$problem"
            return
        }
        hub.overrideFile.parentFile?.mkdirs()
        hub.overrideFile.writeText(text)
        hub.reloadConfig()
        refreshConfigInfo()
        toast("Config importée")
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
