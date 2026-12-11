package dev.redline.obd.decode

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DataSourceConfigTest {

    /** Le fichier réellement embarqué dans l'APK. */
    private val shipped = File("../../app/src/main/assets/datasources.json").readText()

    @Test fun `le fichier livre est valide`() {
        val cfg = DataSourceConfig.load(shipped)
        assertTrue(DataSourceConfig.DASHBOARD_SIGNALS.all { cfg[it] != null })

        val rpm = cfg["rpm"]!!.sources.single()
        assertIs<CompiledSource.Pid>(rpm)
        assertEquals("010C", rpm.request)

        // Les sources UDS "TODO" sont désactivées donc absentes une fois compilées.
        assertTrue(cfg["torque"]!!.sources.none { it is CompiledSource.Uds })
        assertIs<CompiledSource.Derived>(cfg["torque"]!!.sources.first())

        val battery = cfg["battery"]!!.sources
        assertIs<CompiledSource.At>(battery[0])
        assertIs<CompiledSource.Pid>(battery[1])

        assertTrue(cfg["torque_ref"]!!.once)
    }

    @Test fun `le fichier livre signale les DID a completer`() {
        val w = DataSourceConfig.warnings(DataSourceConfig.parse(shipped))
        assertEquals(2, w.count { "DID UDS à compléter" in it })
    }

    @Test fun `couple derive calcule`() {
        val cfg = DataSourceConfig.load(shipped)
        val pct = (cfg["torque_actual_pct"]!!.sources[0] as CompiledSource.Pid).formula.evaluate(Hex.decode("8C"))
        val ref = (cfg["torque_ref"]!!.sources[0] as CompiledSource.Pid).formula.evaluate(Hex.decode("01AE"))
        val torque = Formula.parse("torque_actual_pct/100*torque_ref")
            .evaluate(variables = mapOf("torque_actual_pct" to pct, "torque_ref" to ref))
        assertEquals(64.5, torque, 1e-9) // 15 % de 430 Nm
        // Talisman : 0162 inutilisable, le couple livré est l'estimation par la charge.
        val est = (cfg["torque"]!!.sources[0] as CompiledSource.Derived).formula
        assertEquals(setOf("engine_load", "rpm"), est.dependencies)
        assertEquals(0.15 * 400, est.evaluate(variables = mapOf("engine_load" to 15.0, "rpm" to 2000.0)), 1e-9)
    }

    @Test fun `source UDS activee avec TODO refusee`() {
        val text = """
            {"version":1,"signals":[{"id":"oil_temp","sources":[
              {"type":"uds","header":"7E0","did":"TODO","formula":"TODO"}]}]}
        """.trimIndent()
        val e = assertFailsWith<ConfigException> { DataSourceConfig.load(text) }
        assertTrue(e.problems.any { "DID 'TODO' invalide" in it })
    }

    @Test fun `source UDS complete acceptee`() {
        val text = """
            {"version":1,"signals":[{"id":"oil_temp","sources":[
              {"type":"uds","header":"7e0","rxHeader":"7E8","did":"abcd","formula":"A-40"}]}]}
        """.trimIndent()
        val uds = DataSourceConfig.load(text)["oil_temp"]!!.sources.single()
        assertIs<CompiledSource.Uds>(uds)
        assertEquals("22ABCD", uds.request)
        assertEquals("7E0", uds.header)
    }

    @Test fun `erreurs detectees`() {
        val text = """
            {"version":1,"signals":[
              {"id":"a","sources":[{"type":"derived","formula":"b+1"}]},
              {"id":"b","sources":[{"type":"derived","formula":"a+1"}]},
              {"id":"c","sources":[{"type":"derived","formula":"zz"}]},
              {"id":"d","sources":[{"type":"pid","pid":"0C","formula":"A+B+C"}]},
              {"id":"e","sources":[{"type":"pid","pid":"00","formula":"A"}]},
              {"id":"f","sources":[{"type":"at","cmd":"ATMA"}]},
              {"id":"g","sources":[{"type":"uds","header":"7E","did":"1234","formula":"A"}]},
              {"id":"a","sources":[]}
            ]}
        """.trimIndent()
        val p = assertFailsWith<ConfigException> { DataSourceConfig.load(text) }.problems.joinToString("\n")
        assertContains(p, "dépendance circulaire")
        assertContains(p, "signaux inconnus")
        assertContains(p, "ne renvoie que 2 octet(s)")
        assertContains(p, "réservé à la découverte")
        assertContains(p, "ATMA")
        assertContains(p, "en-tête '7E' invalide")
        assertContains(p, "défini plusieurs fois")
    }

    @Test fun `cle inconnue refusee (faute de frappe)`() {
        assertFailsWith<Exception> {
            DataSourceConfig.load("""{"version":1,"signals":[{"id":"x","polMs":10,"sources":[]}]}""")
        }
    }
}
