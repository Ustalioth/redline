package dev.redline.obd.elm

import dev.redline.obd.decode.Hex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResponseExplainerTest {
    private fun data(vararg msgs: Pair<String?, String>) = ElmResponse.Data(msgs.map { (h, p) -> EcuMessage(h, Hex.decode(p)) })

    @Test fun `DID positif`() {
        val e = ResponseExplainer.explain("22ABCD", data("7E8" to "62ABCD7D10"))
        assertContentEquals(Hex.decode("7D10"), e.data)
        assertTrue(e.lines.any { "DID ABCD : 2 octet(s) A=7D(125) B=10(16)" in it }, e.lines.joinToString("\n"))
    }

    @Test fun `NRC traduit`() {
        val e = ResponseExplainer.explain("22ABCD", data("7E8" to "7F2231"))
        assertNull(e.data)
        assertTrue(e.lines.any { "NRC 31 requestOutOfRange" in it })
    }

    @Test fun `multi-PID`() {
        val e = ResponseExplainer.explain("010C05", data(null to "410C1AF8057D"))
        assertContentEquals(Hex.decode("1AF8"), e.data)
        assertTrue(e.lines.any { "PID 05 : A=7D(125)" in it })
    }

    @Test fun `erreurs et texte`() {
        assertTrue("contact coupé" in ResponseExplainer.explain("0100", ElmResponse.Error(ElmError.NO_DATA, emptyList())).lines.single())
        assertTrue("12.4V" in ResponseExplainer.explain("ATRV", ElmResponse.Text(listOf("12.4V"))).lines)
        assertTrue("timeout" in ResponseExplainer.explain("0100", ElmResponse.Timeout).lines.single())
    }
}
