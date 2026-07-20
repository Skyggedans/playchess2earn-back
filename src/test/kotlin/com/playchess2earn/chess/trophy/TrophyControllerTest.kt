package com.playchess2earn.chess.trophy

import com.playchess2earn.chess.trophy.dto.TrophyDto
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock


class TrophyControllerTest {

    private val trophyQueryService = mock(TrophyQueryService::class.java)
    private val controller = TrophyController(trophyQueryService)

    @Test
    fun returnsTheQueryServicesTrophies() {
        val dto = TrophyDto(
            key = TrophyKey.CLIMBER,
            category = TrophyCategory.MASTERY,
            rarity = TrophyRarity.RARE,
            tiers = listOf(1500, 1700, 2000),
            xp = listOf(50, 120, 300),
            single = false,
            have = 1684,
            rival = null,
            lock = null,
        )

        given(trophyQueryService.getTrophies(7)).willReturn(listOf(dto))

        assertThat(controller.trophies(7)).containsExactly(dto)
    }
}
