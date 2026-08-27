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
) {
    data class Allowance(
        /**
         * Whether the allowance refuses anything.
         *
         * OFF, so this ships built but not blocking — the shape `money.enforce`
         * and `reputation.gating.enforce` use, and for the same reason: a
         * deployment that has not made the decision must not start refusing
         * people because a default said so.
         *
         * Turning it on walls every account that has ALREADY withdrawn more than
         * [lifetimeUsd], including before this existed. That is the correct
         * reading of "we require identity above $500 in total" and it is what
         * this switch exists to let somebody decide deliberately.
         */
        val enforce: Boolean = false,
        /** How much may leave, ever, without a verified identity behind it. */
        val lifetimeUsd: BigDecimal = BigDecimal("500.00"),
    )
}
