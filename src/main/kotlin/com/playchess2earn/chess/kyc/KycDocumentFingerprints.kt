package com.playchess2earn.chess.kyc

import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.kyc.KycProperties
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * One document, one fingerprint (EG-844): HMAC-SHA256 over the issuing
 * country, the document type and the number, keyed with a pepper that lives in
 * the deployment's secrets and nowhere in the code or the database.
 *
 * Keyed rather than a plain hash because document numbers are short and
 * structured: a bare SHA-256 of one can be reversed by trying every number of
 * that country's format. Without the pepper the column proves nothing, and
 * with it the only question it can answer is "was this document seen before".
 *
 * The number is normalised first — upper case, letters and digits only — so
 * the same passport typed with a space, a dash or in lower case by two
 * reviewers is still one document.
 */
@Component
class KycDocumentFingerprints(
    private val properties: KycProperties,
) {
    /** Whether a pepper is configured; without one nothing may be approved. */
    val isConfigured: Boolean get() = properties.documentFingerprintPepper.isNotBlank()

    fun of(
        country: String,
        type: KycIdDocumentType,
        number: String,
    ): String {
        if (!isConfigured) {
            throw ApiException(HttpStatus.SERVICE_UNAVAILABLE, "The document fingerprint key is not configured")
        }

        val normalised = normalise(number)

        if (normalised.isEmpty()) throw ApiException(HttpStatus.BAD_REQUEST, "The document number is empty")

        val mac = Mac.getInstance(ALGORITHM)

        mac.init(SecretKeySpec(properties.documentFingerprintPepper.toByteArray(Charsets.UTF_8), ALGORITHM))

        val message = "${country.trim().uppercase()}|${type.name}|$normalised"

        return mac.doFinal(message.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val ALGORITHM = "HmacSHA256"

        fun normalise(number: String): String = number.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }
    }
}
