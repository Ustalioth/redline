package dev.redline.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.redline.app.TelemetryHub.Dongle
import dev.redline.app.TelemetryHub.Link
import dev.redline.app.TelemetryHub.Mode
import dev.redline.obd.transport.android.BleScanner
import dev.redline.obd.transport.android.BluetoothAccess
import dev.redline.telemetry.LinkStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Choix de la source de données : simulation, ou dongle en Bluetooth Classic (appareils
 * appairés) ou en BLE (recherche). Affiche l'état et le journal de connexion en direct.
 */
class ConnectionActivity : AppCompatActivity() {

    internal lateinit var modeGroup: RadioGroup
        private set
    internal val simId = View.generateViewId()
    internal val obdId = View.generateViewId()
    private lateinit var selected: TextView
    private lateinit var status: TextView
    private lateinit var permissionButton: Button
    private lateinit var pairedList: LinearLayout
    private lateinit var bleList: LinearLayout
    private lateinit var scanButton: Button
    private lateinit var logView: TextView
    private var scanJob: Job? = null
    private val logLines = ArrayDeque<String>()

    private val permissionRequest = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(16), dp(20), dp(24)) }
        val scroll = ScrollView(this).apply { addView(root); setBackgroundColor(0xFF0B0F15.toInt()) }
        setContentView(scroll)
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, wi ->
            val i = wi.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(i.left, i.top, i.right, i.bottom); wi
        }

        root.addView(text("Connexion", 26f, bold = true))
        root.addView(text("Source des données du tableau de bord.", 14f, dim = true))

        modeGroup = RadioGroup(this).apply { setPadding(0, dp(12), 0, dp(4)) }
        val sim = radio("Simulation (sans voiture)", simId)
        val obd = radio("Dongle OBD-II", obdId)
        modeGroup.addView(sim); modeGroup.addView(obd)
        modeGroup.check(if (hub.mode == Mode.OBD) obdId else simId)
        modeGroup.setOnCheckedChangeListener { _, id ->
            val mode = if (id == obdId) Mode.OBD else Mode.SIMULATION
            if (mode != hub.mode) applyMode(mode, hub.dongle)
        }
        root.addView(modeGroup)

        selected = text("", 15f)
        status = text("", 15f, bold = true)
        root.addView(selected); root.addView(status)

        permissionButton = button("Autoriser le Bluetooth") { requestPermissions(scan = true) }
        root.addView(permissionButton)

        root.addView(section("Appareils appairés (Bluetooth Classic)"))
        root.addView(text("Appairez d'abord l'iCar Pro 2S dans les réglages Bluetooth du téléphone (code 1234 ou 0000).", 13f, dim = true))
        pairedList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(pairedList)

        root.addView(section("Bluetooth Low Energy"))
        root.addView(text("Les dongles BLE ne s'appairent pas : lancez une recherche, contact mis.", 13f, dim = true))
        scanButton = button("Rechercher (10 s)") { scanBle() }
        root.addView(scanButton)
        bleList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(bleList)

        root.addView(section("Journal"))
        logView = text("", 12f, dim = true).apply { typeface = Typeface.MONOSPACE }
        root.addView(logView)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { hub.status.collect { status.text = describe(it) } }
                launch {
                    hub.events.collect {
                        logLines.addLast(it)
                        while (logLines.size > 30) logLines.removeFirst()
                        logView.text = logLines.joinToString("\n")
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        hub.acquire()
        TelemetryService.startIfNeeded(this)
        refresh()
    }

    override fun onStop() {
        scanJob?.cancel()
        hub.release()
        super.onStop()
    }

    private fun applyMode(mode: Mode, dongle: Dongle?) {
        if (mode == Mode.OBD && !BluetoothAccess.hasPermissions(this)) requestPermissions(scan = false)
        hub.configure(mode, dongle)
        if (mode == Mode.OBD) TelemetryService.startIfNeeded(this) else TelemetryService.stop(this)
        refresh()
    }

    private fun choose(dongle: Dongle) {
        modeGroup.check(obdId)
        applyMode(Mode.OBD, dongle)
    }

    private fun requestPermissions(scan: Boolean) {
        val perms = BluetoothAccess.runtimePermissions(scan).toMutableList()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) perms += android.Manifest.permission.POST_NOTIFICATIONS
        permissionRequest.launch(perms.toTypedArray())
    }

    private fun refresh() {
        selected.text = "Dongle : " + (hub.dongle?.label ?: "aucun")
        val granted = BluetoothAccess.hasPermissions(this)
        permissionButton.visibility = if (granted && BluetoothAccess.hasPermissions(this, scan = true)) View.GONE else View.VISIBLE
        listPaired(granted)
    }

    @SuppressLint("MissingPermission") // vérifiée avant l'appel
    private fun listPaired(granted: Boolean) {
        pairedList.removeAllViews()
        val adapter = BluetoothAccess.adapter(this)
        when {
            adapter == null -> pairedList.addView(text("Pas de Bluetooth sur cet appareil.", 14f, dim = true))
            !granted -> pairedList.addView(text("Permission Bluetooth requise.", 14f, dim = true))
            !adapter.isEnabled -> pairedList.addView(text("Bluetooth désactivé.", 14f, dim = true))
            else -> {
                val devices = adapter.bondedDevices.orEmpty().sortedBy { it.name ?: it.address }
                if (devices.isEmpty()) pairedList.addView(text("Aucun appareil appairé.", 14f, dim = true))
                for (d in devices) {
                    val name = d.name ?: d.address
                    if (d.type != BluetoothDevice.DEVICE_TYPE_LE) pairedList.addView(deviceRow(Dongle(d.address, name, Link.CLASSIC)))
                    if (d.type == BluetoothDevice.DEVICE_TYPE_LE || d.type == BluetoothDevice.DEVICE_TYPE_DUAL) pairedList.addView(deviceRow(Dongle(d.address, name, Link.BLE)))
                }
            }
        }
    }

    private fun scanBle() {
        if (!BluetoothAccess.hasPermissions(this, scan = true)) { requestPermissions(scan = true); return }
        scanJob?.cancel()
        bleList.removeAllViews()
        val seen = mutableSetOf<String>()
        scanButton.isEnabled = false
        scanButton.text = "Recherche…"
        scanJob = lifecycleScope.launch {
            withTimeoutOrNull(SCAN_MS) {
                BleScanner.scan(this@ConnectionActivity)
                    .catch { bleList.addView(text("Erreur : ${it.message}", 14f, dim = true)) }
                    .collect { d ->
                        if (seen.add(d.address)) bleList.addView(deviceRow(Dongle(d.address, d.name ?: "(sans nom)", Link.BLE), "${d.rssi} dBm"))
                    }
            }
        }.also {
            it.invokeOnCompletion {
                runOnUiThread {
                    scanButton.isEnabled = true
                    scanButton.text = "Rechercher (10 s)"
                    if (seen.isEmpty() && bleList.childCount == 0) bleList.addView(text("Aucun appareil BLE trouvé.", 14f, dim = true))
                }
            }
        }
    }

    private fun deviceRow(d: Dongle, extra: String? = null): View {
        val current = hub.dongle?.let { it.address == d.address && it.link == d.link } == true
        return TextView(this).apply {
            text = buildString {
                append(if (current) "● " else "○ ")
                append(d.name).append("  ·  ").append(d.link.label)
                append("\n   ").append(d.address)
                extra?.let { append("  ·  ").append(it) }
            }
            setTextColor(if (current) 0xFF00E5FF.toInt() else Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(0, dp(10), 0, dp(10))
            setOnClickListener { choose(d) }
        }
    }

    private fun describe(s: LinkStatus): String = when (s) {
        is LinkStatus.Polling -> "● Connecté (${s.elmVersion}, protocole ${s.protocol}) · ${s.fastRateHz.toInt()} Hz"
        is LinkStatus.VehicleAsleep -> "● Dongle connecté, véhicule en veille" + (s.voltage?.let { " · %.1f V".format(it) } ?: "")
        is LinkStatus.Reconnecting -> "● Reconnexion dans ${s.delayMs / 1000} s : ${s.reason}"
        is LinkStatus.Connecting -> "● Connexion à ${s.transport}…"
        LinkStatus.Initializing -> "● Initialisation de l'ELM327…"
        LinkStatus.Discovering -> "● Découverte des PID…"
        LinkStatus.Idle -> "● Arrêté"
    }

    // ---- Petites aides de mise en page ----------------------------------------------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(s: String, sp: Float, bold: Boolean = false, dim: Boolean = false) = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(if (dim) 0xFF8A96A6.toInt() else Color.WHITE)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun section(s: String) = text(s.uppercase(), 13f, bold = true).apply {
        setTextColor(0xFF00E5FF.toInt()); letterSpacing = 0.1f; setPadding(0, dp(22), 0, dp(4))
    }

    private fun radio(s: String, id: Int) = RadioButton(this).apply {
        text = s; this.id = id; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
    }

    private fun button(s: String, onClick: () -> Unit) = Button(this).apply {
        text = s; setOnClickListener { onClick() }; gravity = Gravity.CENTER
    }

    private companion object {
        const val SCAN_MS = 10_000L
    }
}
