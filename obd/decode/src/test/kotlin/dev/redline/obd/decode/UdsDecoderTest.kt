package dev.redline.obd.decode

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

class UdsDecoderTest {
    @Test fun positive() {
        val r = UdsDecoder.readDataByIdentifier(Hex.decode("62 1234 0A0B"), 0x1234)
        assertIs<UdsResult.Positive>(r)
        assertContentEquals(Hex.decode("0A0B"), r.data)
    }

    @Test fun `DID inattendu`() =
        assertIs<UdsResult.Invalid>(UdsDecoder.readDataByIdentifier(Hex.decode("62 1235 00"), 0x1234))

    @Test fun negative() {
        val r = UdsDecoder.readDataByIdentifier(Hex.decode("7F2231"), 0x1234)
        assertIs<UdsResult.Negative>(r)
        assertEquals(0x31, r.nrc)
        assertEquals("requestOutOfRange (DID non supporté)", r.description)
    }

    @Test fun invalide() {
        assertIs<UdsResult.Invalid>(UdsDecoder.readDataByIdentifier(ByteArray(0), 1))
        assertIs<UdsResult.Invalid>(UdsDecoder.readDataByIdentifier(Hex.decode("6212"), 1))
        assertIs<UdsResult.Invalid>(UdsDecoder.readDataByIdentifier(Hex.decode("410C00"), 1))
    }
}
