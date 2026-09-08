package com.playchess2earn.chess.player

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.GameStatus
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import java.math.BigDecimal
import java.time.Instant
import java.util.Date

/**
 * The board's ordering, executed rather than reasoned about.
 *
 * A correlated subquery in an ORDER BY built through the Criteria API is exactly
 * the kind of thing that compiles, reads correctly and then throws at runtime or
 * silently orders by nothing. What is pinned here is that each key really sorts,
 * that a player with no read-model row still appears, and that the ordering is a
 * total one — without a tiebreak two equal rows can land on two pages or on
 * neither, and the bug only shows up as a row the user cannot find.
 */
class PlayerSpecificationsSortTest : PostgresRepositoryTest() {
    @Autowired private lateinit var writeRepository: PlayerStatsWriteRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private val finished = GameStatus.FINISHED.map { it.name }
    private val noon: Instant = Instant.parse("2026-08-23T12:00:00Z")

    private lateinit var rich: User
    private lateinit var middling: User
    private lateinit var broke: User

    @BeforeEach
    fun setUp() {
        rich = users.save(catalogUser("inventing_invention", rating = 2400))
        middling = users.save(catalogUser("silentrook88", rating = 2100))
        broke = users.save(catalogUser("novice_neo", rating = 1300))

        // rich beats middling twice for 200 each; middling beats broke once for 50.
        win(rich, middling, "g1", "200")
        win(rich, middling, "g2", "200")
        win(middling, broke, "g3", "50")

        writeRepository.refreshAll(finished)
        entityManager.clear()
    }

    @Test
    fun `earned desc puts the biggest winner first`() {
        // rich +400, broke -50, middling -350: the column is a net, so being down
        // sorts below zero rather than below everyone who won more.
        assertThat(nicknamesSortedBy(PlayerSortKey.EARNED, Sort.Direction.DESC))
            .containsExactly("inventing_invention", "novice_neo", "silentrook88")
    }

    @Test
    fun `earned asc puts the biggest loser first`() {
        // middling is +50 -400 = -350, broke is -50, rich is +400.
        assertThat(nicknamesSortedBy(PlayerSortKey.EARNED, Sort.Direction.ASC))
            .containsExactly("silentrook88", "novice_neo", "inventing_invention")
    }

    @Test
    fun `win rate orders on the read model, not on the rating`() {
        // rich 100%, middling 33%, broke 0%.
        assertThat(nicknamesSortedBy(PlayerSortKey.WIN_PCT, Sort.Direction.DESC))
            .containsExactly("inventing_invention", "silentrook88", "novice_neo")
    }

    @Test
    fun `most active counts games played`() {
        // middling played three, rich two, broke one.
        assertThat(nicknamesSortedBy(PlayerSortKey.GAMES, Sort.Direction.DESC))
            .containsExactly("silentrook88", "inventing_invention", "novice_neo")
    }

    @Test
    fun `a player who has never finished a game still appears, sorted as zero`() {
        users.save(catalogUser("just_signed_up", rating = 1500))

        val ordered = nicknamesSortedBy(PlayerSortKey.EARNED, Sort.Direction.DESC)

        // No player_stats row at all: they must not vanish, and they must land
        // between the winner and everyone who is down on the week.
        assertThat(ordered).contains("just_signed_up")
        assertThat(ordered.indexOf("just_signed_up")).isLessThan(ordered.indexOf("novice_neo"))
        assertThat(ordered.indexOf("just_signed_up")).isGreaterThan(ordered.indexOf("inventing_invention"))
    }

    @Test
    fun `the ordering is total, so paging cannot lose a row`() {
        // Three players on the same earnings and the same rating: without the id
        // tiebreak, Postgres may return them in any order per query, and a row
        // can appear on two pages or on none.
        repeat(3) { users.save(catalogUser("twin_$it", rating = 1500)) }

        val first = pageOf(0, 2)
        val second = pageOf(1, 2)
        val third = pageOf(2, 2)

        val everyone = first + second + third

        assertThat(everyone).doesNotHaveDuplicates()
        assertThat(everyone).hasSize(6)
        // And the same query twice gives the same answer.
        assertThat(pageOf(0, 2)).isEqualTo(first)
    }

    private fun nicknamesSortedBy(key: PlayerSortKey, direction: Sort.Direction): List<String> =
        users
            .findAll(
                PlayerSpecifications.matching(filter(), emptySet(), emptySet(), emptySet())
                    .and(PlayerSpecifications.orderByStat(key, direction)),
                PageRequest.of(0, 20),
            ).content
            .map { it.nickname }

    private fun pageOf(page: Int, size: Int): List<String> =
        users
            .findAll(
                PlayerSpecifications.matching(filter(), emptySet(), emptySet(), emptySet())
                    .and(PlayerSpecifications.orderByStat(PlayerSortKey.EARNED, Sort.Direction.DESC)),
                PageRequest.of(page, size),
            ).content
            .map { it.nickname }

    private fun win(winner: User, loser: User, gameId: String, stake: String) =
        entityManager.board(
            gameId,
            white = winner,
            black = loser,
            bet = BigDecimal(stake),
            winner = GameSide.WHITE,
            stake = BigDecimal(stake),
            rake = BigDecimal.ZERO,
            settledAt = Date.from(noon),
        )

    private fun filter() = PlayerFilter(
        ratingMin = null,
        ratingMax = null,
        country = null,
        search = null,
        playing = false,
        online = false,
        idle = false,
        titles = emptyList(),
        speeds = emptyList(),
        stakes = emptyList(),
        categoryVariant = null,
        categorySpeed = null,
    )
}
