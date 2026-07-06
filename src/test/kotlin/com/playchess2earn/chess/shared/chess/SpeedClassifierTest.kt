package com.playchess2earn.chess.shared.chess

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test


class SpeedClassifierTest {

    @Test
    fun bucketsByEstimatedDurationFromMilliseconds() {
        // estimated seconds = base/1000 + 40 * increment/1000
        assertThat(SpeedClassifier.classify(GameTimeLimit.LIMITED, 60_000, 0)).isEqualTo(Speed.BULLET)
        assertThat(SpeedClassifier.classify(GameTimeLimit.LIMITED, 179_000, 0)).isEqualTo(Speed.BULLET)
        assertThat(SpeedClassifier.classify(GameTimeLimit.LIMITED, 180_000, 0)).isEqualTo(Speed.BLITZ)
        assertThat(SpeedClassifier.classify(GameTimeLimit.LIMITED, 120_000, 2_000)).isEqualTo(Speed.BLITZ)
        assertThat(SpeedClassifier.classify(GameTimeLimit.LIMITED, 300_000, 0)).isEqualTo(Speed.BLITZ)
        assertThat(SpeedClassifier.classify(GameTimeLimit.LIMITED, 480_000, 0)).isEqualTo(Speed.RAPID)
        assertThat(SpeedClassifier.classify(GameTimeLimit.LIMITED, 600_000, 0)).isEqualTo(Speed.RAPID)
        assertThat(SpeedClassifier.classify(GameTimeLimit.LIMITED, 1_500_000, 0)).isEqualTo(Speed.CLASSICAL)
        assertThat(SpeedClassifier.classify(GameTimeLimit.LIMITED, 1_800_000, 0)).isEqualTo(Speed.CLASSICAL)
    }

    @Test
    fun unlimitedIsAlwaysCorrespondence() {
        assertThat(SpeedClassifier.classify(GameTimeLimit.UNLIMITED, 0, 0)).isEqualTo(Speed.CORRESPONDENCE)
        assertThat(SpeedClassifier.classify(GameTimeLimit.UNLIMITED, 60_000, 0)).isEqualTo(Speed.CORRESPONDENCE)
    }

    @Test
    fun categoryOfPairsVariantWithSpeed() {
        val category = SpeedClassifier.categoryOf(GameVariant.CHESS_960, GameTimeLimit.LIMITED, 600_000, 0)

        assertThat(category).isEqualTo(GameCategory(GameVariant.CHESS_960, Speed.RAPID))
    }
}
