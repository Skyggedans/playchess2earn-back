package com.playchess2earn.chess.referral

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.random.Random


class ReferralCodeGeneratorTest {

    // A fixed seed keeps the padded/suffixed cases assertable without pinning
    // the exact characters the generator happens to pick.
    private fun seeded() = Random(42)

    @Test
    fun derivesTheCodeFromTheNickname() {
        assertThat(ReferralCodeGenerator.derive("winged004", minLength = 6)).isEqualTo("WINGED004")
    }

    @Test
    fun keepsAmbiguousDigitsThatCameFromTheNickname() {
        // 0 and 1 are excluded from the alphabet we *invent* from, not from the
        // nickname itself — the code must still read as its owner's.
        assertThat(ReferralCodeGenerator.derive("l0st_r00k1e", minLength = 6)).isEqualTo("L0STR00K1E")
    }

    @Test
    fun stripsPunctuationSoDistinctNicknamesCanCollide() {
        val underscored = ReferralCodeGenerator.derive("pawn_stars99", minLength = 6)
        val plain = ReferralCodeGenerator.derive("pawnstars99", minLength = 6)

        assertThat(underscored).isEqualTo("PAWNSTARS99")
        assertThat(plain).isEqualTo(underscored)
    }

    @Test
    fun padsAShortNicknameToTheMinimumLength() {
        val code = ReferralCodeGenerator.derive("ab", minLength = 6, random = seeded())

        assertThat(code).hasSize(6)
        assertThat(code).startsWith("AB")
    }

    @Test
    fun fallsBackToAllRandomForANicknameWithNoLatinCharacters() {
        val code = ReferralCodeGenerator.derive("Гарри", minLength = 6, random = seeded())

        assertThat(code).hasSize(6)
        assertThat(code).containsPattern("^[23456789A-HJ-NP-Z]{6}$")
    }

    @Test
    fun truncatesALongNickname() {
        val code = ReferralCodeGenerator.derive("averyveryverylongnickname", minLength = 6)

        assertThat(code).isEqualTo("AVERYVERYVERYLON")
        assertThat(code).hasSize(16)
    }

    @Test
    fun suffixKeepsTheStemAndStaysWithinTheLengthLimit() {
        val code = ReferralCodeGenerator.withSuffix("PAWNSTARS99", seeded())

        assertThat(code).startsWith("PAWNSTARS99")
        assertThat(code).hasSize(13)
    }

    @Test
    fun suffixTrimsAMaxLengthStemToMakeRoom() {
        val code = ReferralCodeGenerator.withSuffix("AVERYVERYVERYLON", seeded())

        assertThat(code).hasSize(16)
        assertThat(code).startsWith("AVERYVERYVERY")
    }

    @Test
    fun suffixVariesBetweenAttempts() {
        val base = "PAWNSTARS99"
        val codes = (1..20).map { ReferralCodeGenerator.withSuffix(base) }

        assertThat(codes.toSet()).hasSizeGreaterThan(1)
    }
}
