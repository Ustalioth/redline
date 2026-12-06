package dev.redline.obd.transport

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.fail

class CommandGuardTest {

    private fun allowed(cmd: String): GuardedCommand = when (val r = CommandGuard.check(cmd)) {
        is GuardResult.Allowed -> r.command
        is GuardResult.Rejected -> fail("'$cmd' devrait être autorisée, refusée : ${r.reason}")
    }

    private fun rejected(cmd: String) {
        val r = CommandGuard.check(cmd)
        if (r is GuardResult.Allowed) fail("'${cmd.replace("\r", "\\r")}' devrait être refusée")
    }

    // ---- Autorisé -------------------------------------------------------------------

    @Test fun `requetes de lecture autorisees`() {
        listOf(
            "0100", "0120", "0140", "0160", "010C", "0105", "0142", "0162", "0163", "015C",
            "010C6263", "010C0D05", "010C0D0562635C", // multi-PID (6 max)
            "010C1", "0100F",                         // nombre de réponses attendues
            "0902", "0900",
            "22F190", "221234", "22F190F18C", "22F190F18CF1A0",
            "1001",
        ).forEach { allowed(it) }
    }

    @Test fun `commandes AT autorisees`() {
        listOf(
            "ATZ", "ATD", "ATI", "AT@1", "ATRV", "ATDP", "ATDPN", "ATPC",
            "ATE0", "ATE1", "ATL0", "ATL1", "ATS0", "ATS1", "ATH0", "ATH1",
            "ATAT0", "ATAT1", "ATAT2", "ATCAF1", "ATAR", "ATM0", "ATAL", "ATNL", "ATR1",
            "ATSP0", "ATSP6", "ATSPA6", "ATTP6", "ATTPA6", "ATST32", "ATSTFF",
            "ATSH7E0", "ATSH7DF", "ATSHDA10F1", "ATSH18DA10F1",
            "ATCRA", "ATCRA7E8", "ATCRA18DAF110",
            "ATFCSM0", "ATFCSM1", "ATFCSH7E0", "ATFCSD300000", "ATFCSD300810",
        ).forEach { allowed(it) }
    }

    @Test fun `normalisation espaces et casse`() {
        assertEquals("010C", allowed("01 0C").text)
        assertEquals("ATSH7E0", allowed("at sh 7e0").text)
        assertEquals("22F190", allowed("22 f1 90").text)
        assertEquals("010C\r", String(allowed("010C").toBytes(), Charsets.US_ASCII))
    }

    // ---- Interdit : services d'écriture / diagnostic actif --------------------------

    @Test fun `services interdits explicitement par le cahier des charges`() {
        listOf(
            "04",            // effacement des défauts OBD
            "0400",
            "14FFFFFF",      // UDS ClearDiagnosticInformation
            "2EF19001",      // UDS WriteDataByIdentifier
            "3101FF00",      // UDS RoutineControl
            "1101", "1103",  // UDS ECUReset
            "2701", "2702",  // UDS SecurityAccess
            "1002", "1003", "1085", "10", "100101", // session hors défaut
        ).forEach { rejected(it) }
    }

    @Test fun `autres services interdits`() {
        listOf(
            "0200", "03", "07", "08", "0A",
            "1902", "2801", "2F123403", "3B1234", "3D", "3E00", "3E80", "8501", "8502",
            "3400", "3500", "3600", "3700", "2C01", "2A01", "2301", "AA", "7F",
        ).forEach { rejected(it) }
    }

    @Test fun `tous les services hors liste blanche sont refuses`() {
        val whitelisted = setOf(0x01, 0x09, 0x22, 0x10)
        for (service in 0x00..0xFF) {
            if (service in whitelisted) continue
            for (arg in listOf("", "00", "01", "FF", "F190")) {
                rejected("%02X".format(service) + arg)
            }
        }
    }

    @Test fun `service 10 seule la sous-fonction 01`() {
        for (sub in 0x00..0xFF) {
            val cmd = "10%02X".format(sub)
            if (sub == 0x01) allowed(cmd) else rejected(cmd)
        }
    }

    @Test fun `longueurs invalides`() {
        listOf(
            "01", "09", "22", "22F1", "22F190F1", "0902AA",
            "010C0D0562635C11", // 7 PID
            "22F190F18CF1A0F1A1", // 4 DID
            "010C0",              // nombre de réponses 0
        ).forEach { rejected(it) }
    }

    // ---- Interdit : commandes AT dangereuses ou inutiles ----------------------------

    @Test fun `commandes AT refusees`() {
        listOf(
            "ATCAF0",          // permettrait de forger l'octet PCI
            "ATWM8210F13E",    // message de réveil périodique émis sur le bus
            "ATSW00", "ATSW92",
            "ATPP0CSV23", "ATPP0CON", "ATPPS",
            "ATBRD23", "ATBRT0F",
            "ATMA", "ATMR10", "ATMT7E",
            "ATBI", "ATCF7E8", "ATCM7FF", "ATV1", "ATD1", "ATCEA", "ATCEA12",
            "ATSI", "ATFI", "ATKW0", "ATIB10", "ATIIA13", "ATSR12", "ATCV1200", "ATCS",
            "ATWS", "ATLP", "ATRTR", "ATR0", "ATJE",
            "ATFCSD021101",   // trame de contrôle de flux forgée = ECUReset déguisé
            "ATFCSD3000",     // trop courte
            "ATFCSD30000000",
            "ATSHXYZ", "ATSH7E", "ATSH7E00", "ATSP", "ATSPZ", "ATSPA0", "ATTP0", "ATST00", "ATST1",
            "AT", "ATSTX", "ATFCSM2",
        ).forEach { rejected(it) }
    }

    @Test fun `commandes STN et texte libre refuses`() {
        listOf("STDI", "STI", "STPX H:7E0,D:1101", "HELLO", "0x010C", "01-0C").forEach { rejected(it) }
    }

    // ---- Tentatives de contournement ------------------------------------------------

    @Test fun `commandes chainees et caracteres de controle`() {
        listOf(
            "010C\r04", "010C\n04", "ATSH7E0\r1101", "0100\r", "\r", "\n", "01\u00000C", "0100\r\n",
        ).forEach { rejected(it) }
    }

    @Test fun `ligne vide refusee car elle repete la derniere commande`() {
        rejected("")
        rejected("   ")
        rejected("\t")
    }

    @Test fun `require leve une exception explicite`() {
        val e = assertFailsWith<ForbiddenCommandException> { CommandGuard.require("1101") }
        assertEquals("1101", e.input)
        assertIs<SecurityException>(e)
    }

    @Test fun `motif de refus lisible`() {
        val r = CommandGuard.check("2EF19001")
        assertIs<GuardResult.Rejected>(r)
        assertEquals("service 2E interdit (lecture seule)", r.reason)
    }
}
