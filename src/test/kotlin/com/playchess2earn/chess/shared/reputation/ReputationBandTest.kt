package com.playchess2earn.chess.shared.reputation

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test


class ReputationBandTest {
    @Test
    fun mapsScoresToBandsInclusiveOfTheFloor() {
        assertThat(ReputationBand.of(100)).isEqualTo(ReputationBand.EXCELLENT)
        assertThat(ReputationBand.of(90)).isEqualTo(ReputationBand.EXCELLENT)
        assertThat(ReputationBand.of(89)).isEqualTo(ReputationBand.GOOD)
        assertThat(ReputationBand.of(70)).isEqualTo(ReputationBand.GOOD)
        assertThat(ReputationBand.of(69)).isEqualTo(ReputationBand.WARNING)
        assertThat(ReputationBand.of(50)).isEqualTo(ReputationBand.WARNING)
        assertThat(ReputationBand.of(49)).isEqualTo(ReputationBand.RESTRICTED)
        assertThat(ReputationBand.of(30)).isEqualTo(ReputationBand.RESTRICTED)
        assertThat(ReputationBand.of(29)).isEqualTo(ReputationBand.SUSPENDED)
        assertThat(ReputationBand.of(0)).isEqualTo(ReputationBand.SUSPENDED)
    }
}
