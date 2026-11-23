package com.playchess2earn.chess.analysis

import com.playchess2earn.chess.analysis.dto.AnalysisCreditPurchaseDto
import jakarta.validation.Validation
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The purchase body (EG-807), validated as Spring would — there is no MockMvc
 * here, so a constraint in the wrong position would go unnoticed. The key is
 * what makes a retried purchase buy once, so a purchase without one is
 * refused before anything is looked at.
 */
class AnalysisCreditPurchaseDtoTest {
    private val validator = Validation.buildDefaultValidatorFactory().validator

    private fun violations(dto: AnalysisCreditPurchaseDto): List<String> =
        validator.validate(dto).map { "${it.propertyPath}.${it.message}" }.sorted()

    @Test
    fun `a pack and a client key make a valid purchase`() {
        assertThat(violations(AnalysisCreditPurchaseDto(packId = "credits-10", idempotencyKey = "3f2a9c1e-5b7d-4e2f-9a1b-0c6d8e7f1a2b")))
            .isEmpty()
    }

    @Test
    fun `the pack and the key are both required`() {
        assertThat(violations(AnalysisCreditPurchaseDto(packId = " ", idempotencyKey = null)))
            .containsExactly("idempotencyKey.required", "packId.required")
    }

    @Test
    fun `a key too short, too long or with anything but letters, digits, dashes and underscores is refused`() {
        listOf("short", "k".repeat(65), "key with spaces", "key;drop").forEach { key ->
            assertThat(violations(AnalysisCreditPurchaseDto(packId = "credits-10", idempotencyKey = key)))
                .`as`(key)
                .containsExactly("idempotencyKey.format")
        }
    }
}
