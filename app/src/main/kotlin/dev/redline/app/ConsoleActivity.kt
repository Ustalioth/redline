package dev.redline.app

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.appcompat.widget.SwitchCompat
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.redline.app.Ui.button
import dev.redline.app.Ui.field
import dev.redline.app.Ui.page
import dev.redline.app.Ui.row
import dev.redline.app.Ui.section
import dev.redline.app.Ui.text
import dev.redline.obd.decode.Formula
import dev.redline.obd.decode.Hex
import dev.redline.obd.elm.ElmResponse
import dev.redline.obd.elm.ResponseExplainer
import dev.redline.obd.transport.ForbiddenCommandException
import dev.redline.telemetry.LinkStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch

/**
 * Console de diagnostic : requêtes brutes (toujours filtrées par la liste blanche), lecture
 * d'un DID UDS en une séquence atomique, et test d'une formule sur la dernière réponse.
 * Sert à valider dans la voiture les DID Renault relevés dans DDT4all.
 */
class ConsoleActivity : AppCompatActivity() {

    internal lateinit var transcript: TextView
        private set
    private lateinit var status: TextView
    private lateinit var input: android.widget.EditText
    internal lateinit var formulaResult: TextView
        private set
    private val lines = ArrayDeque<String>()
    private var lastData: ByteArray? = null
    private var showPolling = false

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = page()
        root.addView(text("Console OBD", 26f, bold = true))
        root.addView(text("Lecture seule : toute commande passe par la liste blanche (services 01, 09, 22, 10 01 et commandes AT de réglage).", 13f, dim = true))
        status = text("", 14f, bold = true)
        root.addView(status)

        val pause = SwitchCompat(this).apply {
            text = "Suspendre le polling"; setTextColor(Ui.DIM)
            setOnCheckedChangeListener { _, on -> hub.engine?.pollingPaused = on; append(if (on) "— polling suspendu —" else "— polling repris —") }
        }
        val traffic = SwitchCompat(this).apply {
            text = "Afficher le trafic du polling"; setTextColor(Ui.DIM)
            setOnCheckedChangeListener { _, on -> showPolling = on }
        }
        root.addView(pause); root.addView(traffic)

        // Requête brute
        root.addView(section("Requête brute"))
        input = field("ex. 0105, ATRV, 22F190", mono = true).apply {
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, _, _ -> sendInput(); true }
        }
        root.addView(row(input, button("Envoyer") { sendInput() }, weights = listOf(2.5f, 1f)))
        val chips = LinearLayout(this)
        listOf("ATRV", "ATDPN", "ATI", "0100", "0120", "0140", "0160", "010C", "0105", "015C", "0162", "0163", "0902", "ATH1", "ATH0")
            .forEach { c -> chips.addView(button(c) { send(listOf(c)) }) }
        root.addView(HorizontalScrollView(this).apply { addView(chips) })
        root.addView(button("PID supportés (dernière découverte)") { showSupported() })

        // UDS
        root.addView(section("Lecture d'un DID UDS (22)"))
        root.addView(text("Envoie ATSH, ATCRA puis 22 DID sans que le polling s'intercale. Le polling remet ensuite ses en-têtes.", 13f, dim = true))
        val header = field("en-tête", "7E0", mono = true)
        val rx = field("réponse", "7E8", mono = true)
        val did = field("DID (4 hex)", mono = true)
        root.addView(row(header, rx, did, weights = listOf(1f, 1f, 1.4f)))
        root.addView(button("Lire le DID") {
            val d = did.text.toString().trim().uppercase()
            val h = header.text.toString().trim().uppercase()
            val r = rx.text.toString().trim().uppercase()
            send(buildList { add("ATSH$h"); if (r.isNotEmpty()) add("ATCRA$r"); add("22$d") })
        })

        // Formule
        root.addView(section("Tester une formule"))
        root.addView(text("Appliquée aux octets A, B, C… de la dernière réponse (après le PID ou le DID). Fonctions : s8, s16, u16, bit, min, max, abs.", 13f, dim = true))
        val formula = field("ex. A-40 ou (A*256+B)/10", mono = true)
        formulaResult = text("", 15f, bold = true)
        root.addView(row(formula, button("Calculer") { evaluate(formula.text.toString()) }, weights = listOf(2.5f, 1f)))
        root.addView(formulaResult)

        // Journal
        root.addView(section("Journal"))
        root.addView(row(
            button("Copier") { copy() },
            button("Effacer") { lines.clear(); transcript.text = "" },
        ))
        transcript = text("", 12f, mono = true)
        root.addView(transcript)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { hub.status.collect { status.text = describe(it) } }
                launch {
                    hub.engineFlow.flatMapLatest { it?.exchanges ?: emptyFlow() }.collect { ex ->
                        if (showPolling) append("· ${ex.command} → ${ex.raw.replace("\r", " ").replace("\n", " ").trim()} (${ex.durationMs} ms)")
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        hub.acquire()
    }

    override fun onStop() {
        hub.engine?.pollingPaused = false
        hub.release()
        super.onStop()
    }

    private fun sendInput() {
        val cmd = input.text.toString().trim()
        if (cmd.isEmpty()) return
        send(listOf(cmd))
    }

    internal fun send(commands: List<String>) {
        val engine = hub.engine ?: run { append("! moteur arrêté"); return }
        lifecycleScope.launch {
            try {
                val results = engine.sendSequence(commands)
                for ((cmd, response) in results) {
                    append("> $cmd")
                    val e = ResponseExplainer.explain(cmd, response)
                    e.lines.forEach { append("< $it") }
                    if (response is ElmResponse.Data) e.data?.let { lastData = it }
                }
            } catch (e: ForbiddenCommandException) {
                append("! REFUSÉ « ${e.input} » : ${e.reason}")
            } catch (e: Exception) {
                append("! ${e.message}")
            }
        }
    }

    internal fun evaluate(text: String) {
        val data = lastData
        formulaResult.text = when {
            data == null -> "Aucune réponse de données pour l'instant."
            text.isBlank() -> ""
            else -> try {
                val v = Formula.parse(text).evaluate(data)
                "= %s   (octets %s)".format(Ui.fmt(Math.round(v * 1000) / 1000.0), Hex.encode(data, " "))
            } catch (e: Exception) {
                "Erreur : ${e.message}"
            }
        }
    }

    private fun showSupported() {
        val pids = hub.engine?.supportedPids.orEmpty()
        append(if (pids.isEmpty()) "PID supportés : inconnus (pas encore de découverte)" else "PID supportés : " + pids.sorted().joinToString(" ") { "%02X".format(it) })
    }

    private fun append(line: String) {
        lines.addLast(line)
        while (lines.size > MAX_LINES) lines.removeFirst()
        transcript.text = lines.joinToString("\n")
    }

    private fun copy() {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Redline console", lines.joinToString("\n")))
        android.widget.Toast.makeText(this, "Journal copié", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun describe(s: LinkStatus) = when (s) {
        is LinkStatus.Polling -> "● ${hub.mode.label} · ${s.elmVersion} · protocole ${s.protocol} · ${s.fastRateHz.toInt()} Hz"
        is LinkStatus.VehicleAsleep -> "● Véhicule en veille"
        is LinkStatus.Reconnecting -> "● Reconnexion : ${s.reason}"
        else -> "● ${s::class.simpleName}"
    }

    private companion object {
        const val MAX_LINES = 400
    }
}
