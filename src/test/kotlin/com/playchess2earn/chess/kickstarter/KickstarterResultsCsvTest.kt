package com.playchess2earn.chess.kickstarter

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class KickstarterResultsCsvTest {
    @Test
    fun `the three required columns are read in any order, money into cents`() {
        val rows =
            KickstarterResultsCsv.parse(
                """
                amount,refTag,pledges
                "$1,234.50",ChessQueen-YT,12
                99,pawnstar,1
                """.trimIndent(),
            )

        assertThat(rows).containsExactly(
            TagResult(tag = "chessqueen-yt", pledges = 12, amountCents = 123_450),
            TagResult(tag = "pawnstar", pledges = 1, amountCents = 9_900),
        )
    }

    @Test
    fun `dropped and minimum tier columns are read when present`() {
        val rows =
            KickstarterResultsCsv.parse(
                """
                ref_tag,pledges,amount,dropped_pledges,dropped_amount,min_tier_pledges,min_tier_amount
                queen,10,1000.00,2,150.00,3,30.00
                """.trimIndent(),
            )

        assertThat(rows.single()).isEqualTo(
            TagResult(
                tag = "queen",
                pledges = 10,
                amountCents = 100_000,
                droppedCents = 15_000,
                minTierCents = 3_000,
                droppedPledges = 2,
                minTierPledges = 3,
            ),
        )
    }

    @Test
    fun `a file without the required columns is refused with the line that is wrong`() {
        assertThatThrownBy { KickstarterResultsCsv.parse("creator,count\nqueen,1") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("refTag")

        assertThatThrownBy { KickstarterResultsCsv.parse("refTag,pledges,amount\nqueen,many,10") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("line 2")
    }

    @Test
    fun `a tag listed twice is refused rather than summed silently`() {
        assertThatThrownBy { KickstarterResultsCsv.parse("refTag,pledges,amount\nqueen,1,10\nQueen,2,20") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("queen")
    }
}
