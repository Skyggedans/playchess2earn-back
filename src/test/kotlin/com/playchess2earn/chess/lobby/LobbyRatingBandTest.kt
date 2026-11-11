package com.playchess2earn.chess.lobby

import com.playchess2earn.chess.GameRule
import com.playchess2earn.chess.shared.chess.GameType
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.CodedApiException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus

/**
 * Who may sit down at an open board (EG-723).
 *
 * The create form has always had a rating range, the board has always stored
 * it, and nothing ever read it: a 1500 who asked for 1400–1600 was joined by
 * whoever pressed first. The range is now the board's rule.
 */
class LobbyRatingBandTest {
    private fun band(
        min: Int = -100,
        max: Int = 100,
        type: GameType = GameType.PUBLIC,
    ) = LobbyRatingBand(creatorRating = 1500, offsetMin = min, offsetMax = max, type = type)

    @Test
    @GameRule("GR-PRES-19")
    fun `an open board seats only a rating inside the range its creator set`() {
        assertThatCode { band().requireAdmits(1400) }.doesNotThrowAnyException()
        assertThatCode { band().requireAdmits(1600) }.doesNotThrowAnyException()

        for (rating in listOf(1399, 1601, 900, 2400)) {
            assertThatThrownBy { band().requireAdmits(rating) }
                .isInstanceOfSatisfying(CodedApiException::class.java) {
                    assertThat(it.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
                    assertThat(it.code).isEqualTo(ApiErrorCode.RATING_OUT_OF_RANGE)
                }
        }
    }

    @Test
    fun `an end of the scale leaves that side open`() {
        // The slider stops at 750 either way: at the stop it means "anyone".
        assertThat(band(min = -750, max = 100).admits(100)).isTrue()
        assertThat(band(min = -750, max = 100).admits(1601)).isFalse()
        assertThat(band(min = -100, max = 750).admits(3200)).isTrue()
        assertThat(band(min = -100, max = 750).admits(1399)).isFalse()
        assertThat(band(min = -750, max = 750).admits(1)).isTrue()
    }

    @Test
    fun `a challenge names its opponent and is not limited`() {
        assertThat(band(type = GameType.CHALLENGE).admits(2400)).isTrue()
    }

    @Test
    fun `the range a board admits is what its row can show`() {
        assertThat(band().bounds()).isEqualTo(1400 to 1600)
        assertThat(band(min = -750, max = 100).bounds()).isEqualTo(null to 1600)
        assertThat(band(min = -750, max = 750).bounds()).isEqualTo(null to null)
    }
}
