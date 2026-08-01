package com.playchess2earn.chess.onboarding

import com.playchess2earn.chess.shared.chess.Speed
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class RatingSeedConverterTest {
    @Test
    fun lichessBlitzReproducesTheMockupSeed() {
        // Mockup: lichess blitz 1742 -> "you'll start at 1700" (offset -50, round to 25).
        assertThat(RatingSeedConverter.convert(LinkedPlatform.LICHESS, Speed.BLITZ, 1742)).isEqualTo(1700)
    }

    @Test
    fun chessComAppliesSmallerDeflation() {
        // chess.com rapid offset -20.
        assertThat(RatingSeedConverter.convert(LinkedPlatform.CHESSDOTCOM, Speed.RAPID, 1500)).isEqualTo(1475)
        // bullet/blitz offsets are zero on chess.com.
        assertThat(RatingSeedConverter.convert(LinkedPlatform.CHESSDOTCOM, Speed.BULLET, 1600)).isEqualTo(1600)
    }

    @Test
    fun clampsToBounds() {
        assertThat(RatingSeedConverter.convert(LinkedPlatform.LICHESS, Speed.BULLET, 4000)).isEqualTo(2600)
        assertThat(RatingSeedConverter.convert(LinkedPlatform.LICHESS, Speed.BULLET, 100)).isEqualTo(600)
    }

    @Test
    fun fromExternalPicksTheMostPlayedSpeedAsPrimary() {
        val seed =
            RatingSeedConverter.fromExternal(
                LinkedPlatform.LICHESS,
                ExternalRatings(
                    blitz = SpeedRating(rating = 1700, games = 50),
                    rapid = SpeedRating(rating = 1600, games = 200),
                ),
            )

        assertThat(seed).isNotNull
        assertThat(seed!!.primarySpeed).isEqualTo(Speed.RAPID)
        assertThat(seed.primary).isEqualTo(RatingSeedConverter.convert(LinkedPlatform.LICHESS, Speed.RAPID, 1600))
        assertThat(seed.bySpeed.keys).containsExactlyInAnyOrder(Speed.BLITZ, Speed.RAPID)
    }

    @Test
    fun fromExternalIgnoresSpeedsBelowTheGamesFloor() {
        val seed =
            RatingSeedConverter.fromExternal(
                LinkedPlatform.LICHESS,
                ExternalRatings(
                    bullet = SpeedRating(rating = 2000, games = 3), // below MIN_GAMES -> dropped
                    blitz = SpeedRating(rating = 1500, games = 40),
                ),
            )

        assertThat(seed).isNotNull
        assertThat(seed!!.bySpeed.keys).containsExactly(Speed.BLITZ)
        assertThat(seed.primarySpeed).isEqualTo(Speed.BLITZ)
    }

    @Test
    fun fromExternalIsNullWhenNothingClearsTheFloor() {
        val seed =
            RatingSeedConverter.fromExternal(
                LinkedPlatform.CHESSDOTCOM,
                ExternalRatings(blitz = SpeedRating(rating = 1800, games = 4)),
            )

        assertThat(seed).isNull()
    }

    @Test
    fun fromLevelSeedsThePrimaryOnly() {
        val seed = RatingSeedConverter.fromLevel(StrengthLevel.CLUB)

        assertThat(seed.primary).isEqualTo(1600)
        assertThat(seed.primarySpeed).isNull()
        assertThat(seed.bySpeed).isEmpty()
    }
}
