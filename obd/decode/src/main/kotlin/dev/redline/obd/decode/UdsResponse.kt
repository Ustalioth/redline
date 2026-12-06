package dev.redline.obd.decode

/** Décodage d'une réponse au service UDS 0x22 (ReadDataByIdentifier). */
sealed interface UdsResult {
    data class Positive(val did: Int, val data: ByteArray) : UdsResult
    data class Negative(val service: Int, val nrc: Int) : UdsResult {
        val description: String get() = NRC[nrc] ?: "NRC inconnu"
    }
    data class Invalid(val reason: String) : UdsResult

    companion object {
        val NRC = mapOf(
            0x10 to "generalReject",
            0x11 to "serviceNotSupported",
            0x12 to "subFunctionNotSupported",
            0x13 to "incorrectMessageLengthOrInvalidFormat",
            0x14 to "responseTooLong",
            0x21 to "busyRepeatRequest",
            0x22 to "conditionsNotCorrect",
            0x31 to "requestOutOfRange (DID non supporté)",
            0x33 to "securityAccessDenied",
            0x78 to "requestCorrectlyReceived-ResponsePending",
            0x7E to "subFunctionNotSupportedInActiveSession",
            0x7F to "serviceNotSupportedInActiveSession",
        )
    }
}

object UdsDecoder {
    /** [expectedDid] : DID demandé (16 bits). La réponse doit le refléter. */
    fun readDataByIdentifier(payload: ByteArray, expectedDid: Int): UdsResult {
        if (payload.isEmpty()) return UdsResult.Invalid("Réponse vide")
        return when (payload.u(0)) {
            0x62 -> {
                if (payload.size < 3) return UdsResult.Invalid("Réponse 62 trop courte")
                val did = (payload.u(1) shl 8) or payload.u(2)
                if (did != expectedDid) UdsResult.Invalid("DID %04X reçu, %04X attendu".format(did, expectedDid))
                else UdsResult.Positive(did, payload.copyOfRange(3, payload.size))
            }
            0x7F -> if (payload.size >= 3) UdsResult.Negative(payload.u(1), payload.u(2))
            else UdsResult.Invalid("Réponse négative tronquée")
            else -> UdsResult.Invalid("Service de réponse inattendu %02X".format(payload.u(0)))
        }
    }
}
