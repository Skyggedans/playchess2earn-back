package com.playchess2earn.chess.shared.kyc

import org.springframework.boot.context.properties.ConfigurationProperties
import java.math.BigDecimal
import java.time.Duration

/**
 * Identity verification: what it costs to skip it, and what a document may be.
 *
 * In `shared` rather than in `kyc` because two modules read it — `crypto`
 * applies the allowance, `kyc` reports the review window and the upload limits —
 * and a properties class inside `kyc` would give `crypto` an edge into it for
 * the sake of a config value.
 *
 * Every field has a default. A new property with none kills every test slice
 * that boots a context, and the test profile only supplies what cannot default.
 */
@ConfigurationProperties(prefix = "kyc")
data class KycProperties(
    val allowance: Allowance = Allowance(),
    /** What the screen promises a review takes. Copy, not a deadline. */
    val reviewEtaHours: Int = 2,
    /** Ceiling for one uploaded document. Must fit under `spring.servlet.multipart`. */
    val documentMaxBytes: Long = 4L * 1024 * 1024,
    /** Below this on either side a document is too small to read. */
    val documentMinDimension: Int = 400,
    /** Above this on either side it is a decompression risk, not a photograph. */
    val documentMaxDimension: Int = 6000,
    /**
     * Re-encode an accepted document to JPEG before storing it.
     *
     * Strips EXIF — including the GPS coordinates a phone attaches and we never
     * asked for — and destroys anything that survived the type checks. The cost
     * is EXIF orientation: a photo may reach the reviewer rotated. A person can
     * tilt their head; this dial exists in case that proves worse than it sounds.
     */
    val reEncodeDocuments: Boolean = true,
    /** How long an admin's link to a document stays usable. It is a credential. */
    val signedUrlTtl: Duration = Duration.ofMinutes(5),
    /** How long an accepted document survives its decision. */
    val approvedDocumentRetention: Duration = Duration.ofDays(30),
    /** A refused document proved nothing, so it goes sooner. */
    val rejectedDocumentRetention: Duration = Duration.ofDays(7),
    /**
     * The key of the document fingerprint (EG-844). A secret: from the
     * deployment's environment (`KYC_DOCUMENT_PEPPER`), never the code. Blank,
     * the app boots and reads normally and only an approval answers 503 —
     * the shape the private bucket uses. Changing it orphans every stored
     * fingerprint, so it is set once.
     */
    val documentFingerprintPepper: String = "",
) {
    data class Allowance(
        /**
         * Whether the allowance refuses anything.
         *
         * ON, with a [lifetimeUsd] of zero: nothing leaves without a verified
         * identity behind it, which is what the site tells people — "before your
         * first withdrawal, you verify your identity once" (EG-843). A deployment
         * that wants the old $500 allowance back sets `KYC_ALLOWANCE_LIFETIME_USD`;
         * switching this off lifts the identity requirement entirely.
         *
         * Read against the CURRENT standing, so an account that withdrew under an
         * earlier allowance verifies before its next withdrawal like anybody else.
         */
        val enforce: Boolean = true,
        /** How much may leave, ever, without a verified identity behind it. */
        val lifetimeUsd: BigDecimal = BigDecimal("0.00"),
    )
}
