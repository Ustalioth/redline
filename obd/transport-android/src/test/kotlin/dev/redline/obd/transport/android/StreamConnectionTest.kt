package dev.redline.obd.transport.android

import dev.redline.obd.transport.CommandGuard
import dev.redline.obd.transport.TransportException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.PipedInputStream
import java.io.PipedOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StreamConnectionTest {

    private class Rig {
        val toPhone = PipedOutputStream()
        val input = PipedInputStream(toPhone)
        val output = ByteArrayOutputStream()
        var closed = false
        val conn = StreamConnection(input, output, Closeable { closed = true; input.close() }, "test")
    }

    @Test fun `ecriture et lecture`(): Unit = runBlocking {
        val r = Rig()
        r.conn.write(CommandGuard.require("010C"))
        assertEquals("010C\r", r.output.toString(Charsets.US_ASCII))
        r.toPhone.write("410C1AF8\r\r>".toByteArray()); r.toPhone.flush()
        val sb = StringBuilder()
        withTimeout(2_000) { while ('>' !in sb) sb.append(String(r.conn.incoming.receive(), Charsets.US_ASCII)) }
        assertEquals("410C1AF8\r\r>", sb.toString())
        r.conn.close()
        assertTrue(r.closed)
    }

    @Test fun `perte de connexion signalee`(): Unit = runBlocking {
        val r = Rig()
        r.toPhone.close() // le dongle coupe : fin de flux
        val e = assertFailsWith<TransportException> { withTimeout(2_000) { r.conn.incoming.receive() } }
        assertTrue("perdue" in e.message!!)
        assertFalse(r.conn.isOpen)
        assertFailsWith<TransportException> { r.conn.write(CommandGuard.require("ATZ")) }
    }
}
