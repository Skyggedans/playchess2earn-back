package com.playchess2earn.chess.geo

import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class GeoWaitlistService(
    private val geoWaitlistRepository: GeoWaitlistRepository,
) {
    /**
     * Records an address, idempotently.
     *
     * A repeat submit is a person double-clicking, not an error: the unique
     * index makes the second one a no-op rather than a duplicate row, and the
     * caller is told nothing either way. Nothing about this form should ever
     * report failure to the person filling it in.
     */
    @Transactional
    fun join(
        email: String,
        countryCode: String?,
    ) {
        val normalised = email.trim().lowercase()

        if (normalised.isEmpty()) return

        try {
            geoWaitlistRepository.save(
                GeoWaitlistEntry(email = normalised, countryCode = countryCode?.uppercase()),
            )
        } catch (_: DataIntegrityViolationException) {
            // Already on the list — which is the outcome they asked for.
        }
    }
}
