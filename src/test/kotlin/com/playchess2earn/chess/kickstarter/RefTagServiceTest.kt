package com.playchess2earn.chess.kickstarter

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class RefTagServiceTest {
    private val tags = FakeRefTagRepository()
    private val service = RefTagService(tags)

    @Test
    fun `a nickname becomes a lowercase hyphenated tag with no special characters`() {
        assertThat(RefTagSlug.of("Magnus_Fan 2024!!")).isEqualTo("magnus-fan-2024")
        assertThat(RefTagSlug.of("  --Chess.Queen--  ")).isEqualTo("chess-queen")
        assertThat(RefTagSlug.of("Ünïcode Çhess")).isEqualTo("unicode-chess")
    }

    @Test
    fun `a nickname with nothing usable in it still gets a tag`() {
        assertThat(RefTagSlug.of("Гарри")).isEqualTo("creator")
        assertThat(RefTagSlug.of("!!!")).isEqualTo("creator")
    }

    @Test
    fun `a long nickname is cut without leaving a hyphen at the end`() {
        val slug = RefTagSlug.of("a".repeat(30) + "-" + "b".repeat(30))

        assertThat(slug.length).isLessThanOrEqualTo(RefTagSlug.MAX_BASE_LENGTH)
        assertThat(slug).doesNotEndWith("-")
    }

    @Test
    fun `an influencer gets a base tag and one tag per platform`() {
        val issued = service.issue(influencerId = 7, nickname = "ChessQueen", platforms = listOf(RefTagPlatform.YOUTUBE, RefTagPlatform.TIKTOK))

        assertThat(issued.map { it.tag }).containsExactly("chessqueen", "chessqueen-yt", "chessqueen-tt")
        assertThat(issued).allMatch { it.influencerId == 7L }
    }

    @Test
    fun `a taken tag moves the whole family to the next free number`() {
        tags.save(KickstarterFakes.tag("chessqueen", influencerId = 1))
        tags.save(KickstarterFakes.tag("chessqueen-2-yt", influencerId = 2))

        val issued = service.issue(influencerId = 3, nickname = "chessqueen", platforms = listOf(RefTagPlatform.YOUTUBE))

        assertThat(issued.map { it.tag }).containsExactly("chessqueen-3", "chessqueen-3-yt")
    }

    @Test
    fun `a reserved word is never handed out as a tag`() {
        val issued = service.issue(influencerId = 4, nickname = "Site", platforms = emptyList())

        assertThat(issued.single().tag).isEqualTo("site-2")
    }

    @Test
    fun `every issued tag is unique across many influencers with the same nickname`() {
        val all = (1L..20L).flatMap { service.issue(influencerId = it, nickname = "Pawn Star", platforms = RefTagPlatform.entries) }

        assertThat(all.map { it.tag }).doesNotHaveDuplicates()
    }
}
