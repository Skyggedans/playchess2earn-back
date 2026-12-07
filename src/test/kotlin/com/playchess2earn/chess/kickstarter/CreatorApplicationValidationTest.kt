package com.playchess2earn.chess.kickstarter

import com.playchess2earn.chess.kickstarter.dto.CreatorApplicationDto
import com.playchess2earn.chess.kickstarter.dto.CreatorPlatformDto
import jakarta.validation.Validation
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class CreatorApplicationValidationTest {
    private val validator = Validation.buildDefaultValidatorFactory().validator

    private fun application(
        nickname: String = "ChessQueen",
        email: String = "queen@example.com",
        country: String = "DE",
        platforms: List<CreatorPlatformDto> = listOf(CreatorPlatformDto(CreatorPlatform.YOUTUBE, "https://youtube.com/@queen", 12_000)),
        hasAcceptedTerms: Boolean = true,
        hasAcceptedDataProcessing: Boolean = true,
        hasPledgedAdDisclosure: Boolean = true,
    ) = CreatorApplicationDto(
        displayName = "Queen",
        nickname = nickname,
        email = email,
        country = country,
        platforms = platforms,
        contentLanguage = "English",
        comment = null,
        hasAcceptedTerms = hasAcceptedTerms,
        hasAcceptedDataProcessing = hasAcceptedDataProcessing,
        hasPledgedAdDisclosure = hasPledgedAdDisclosure,
    )

    private fun violations(dto: CreatorApplicationDto): Set<String> = validator.validate(dto).map { it.propertyPath.toString() }.toSet()

    @Test
    fun `a complete application has no violations`() {
        assertThat(violations(application())).isEmpty()
    }

    @Test
    fun `each of the three agreements is required`() {
        assertThat(violations(application(hasAcceptedTerms = false))).containsExactly("hasAcceptedTerms")
        assertThat(violations(application(hasAcceptedDataProcessing = false))).containsExactly("hasAcceptedDataProcessing")
        assertThat(violations(application(hasPledgedAdDisclosure = false))).containsExactly("hasPledgedAdDisclosure")
    }

    @Test
    fun `an application needs a nickname, a real email, a country code and at least one platform`() {
        assertThat(violations(application(nickname = " "))).contains("nickname")
        assertThat(violations(application(email = "not-an-email"))).contains("email")
        assertThat(violations(application(country = "Germany"))).contains("country")
        assertThat(violations(application(platforms = emptyList()))).contains("platforms")
    }

    @Test
    fun `a platform needs an http link and a non-negative audience`() {
        val bad = listOf(CreatorPlatformDto(CreatorPlatform.TIKTOK, "javascript:alert(1)", -5))

        assertThat(violations(application(platforms = bad))).contains("platforms[0].url", "platforms[0].audience")
    }

    @Test
    fun `no field asks for bank details or documents`() {
        val fields = CreatorApplicationDto::class.java.declaredFields.map { it.name.lowercase() }

        assertThat(fields).noneMatch { name -> listOf("iban", "bank", "account", "passport", "document", "tax", "wallet").any { it in name } }
    }
}
