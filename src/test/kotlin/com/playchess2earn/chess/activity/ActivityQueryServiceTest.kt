package com.playchess2earn.chess.activity

import com.playchess2earn.chess.activity.dto.ActivityKind
import com.playchess2earn.chess.game.GameHistoryService
import com.playchess2earn.chess.game.GameSide
import com.playchess2earn.chess.game.dto.GameHistoryDto
import com.playchess2earn.chess.money.BalanceTransaction
import com.playchess2earn.chess.money.BalanceTransactionRepository
import com.playchess2earn.chess.money.BalanceTxType
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.reputation.ReputationQueryService
import com.playchess2earn.chess.reputation.ReputationSource
import com.playchess2earn.chess.reputation.dto.ReputationEventDto
import com.playchess2earn.chess.shared.chess.GameVariant
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.tournament.Tournament
import com.playchess2earn.chess.tournament.TournamentRepository
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.data.domain.Pageable
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Date

/**
 * Who sees what, and how a merged feed pages without repeating or skipping.
 *
 * The privacy split is the load-bearing half: the same URL answers a visitor
 * and the owner, so a row that leaks is a row nobody asked the service about.
 */
class ActivityQueryServiceTest {
    private val balanceTransactionRepository = mock(BalanceTransactionRepository::class.java)
    private val reputationQueryService = mock(ReputationQueryService::class.java)
    private val gameHistoryService = mock(GameHistoryService::class.java)
    private val tournamentRepository = mock(TournamentRepository::class.java)

    private val owner = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))

    private fun at(day: Int, hour: Int): Date =
        Date.from(LocalDate.of(2026, 8, day).atTime(hour, 0).toInstant(ZoneOffset.UTC))

    private fun ledgerRow(
        id: Long,
        type: BalanceTxType,
        amount: String,
        day: Int,
        referenceId: String? = null,
    ): BalanceTransaction {
        val row =
            BalanceTransaction(
                id = id,
                user = owner,
                type = type,
                amount = BigDecimal(amount),
                balanceAfter = BigDecimal(amount),
                referenceType = if (referenceId == null) null else MoneyService.REF_TOURNAMENT,
                referenceId = referenceId,
            )

        row.createdAt = at(day, 12)

        return row
    }

    private fun game(
        id: String,
        day: Int,
        hour: Int,
        speed: Speed = Speed.BULLET,
        winnerSide: GameSide? = GameSide.WHITE,
        money: String = "0",
        ratingDelta: Int = 3,
        annulled: Boolean = false,
    ) = GameHistoryDto(
        id = id,
        annulled = annulled,
        variant = GameVariant.CLASSIC,
        speed = speed,
        timeBase = 60,
        timeIncrement = 0,
        opponentNickname = "opp",
        opponentRating = 1500,
        side = GameSide.WHITE,
        winnerSide = winnerSide,
        ratingDelta = ratingDelta,
        stake = BigDecimal(money.removePrefix("-")),
        money = BigDecimal(money),
        playedAt = at(day, hour).time,
    )

    private fun service(
        ledger: List<BalanceTransaction> = emptyList(),
        reputation: List<ReputationEventDto> = emptyList(),
        games: List<GameHistoryDto> = emptyList(),
        tournaments: List<Tournament> = emptyList(),
    ): ActivityQueryService {
        // An honest fake: it applies the type filter and the cursor the real
        // query applies, so a service that asks for the wrong types (a visitor
        // seeing a deposit) still fails here rather than being handed the lot.
        given(
            balanceTransactionRepository.findByTypeBefore(
                anyLong(),
                nn(any()),
                nn(any(Date::class.java)),
                nn(any(Pageable::class.java)),
            ),
        ).willAnswer { invocation ->
            val types = invocation.getArgument<Collection<BalanceTxType>>(1)
            val before = invocation.getArgument<Date>(2)
            val pageable = invocation.getArgument<Pageable>(3)

            ledger
                .filter { it.type in types && (it.createdAt?.time ?: 0L) < before.time }
                .sortedByDescending { it.createdAt?.time ?: 0L }
                .take(pageable.pageSize)
        }

        // The cursor-less first page is a SECOND query, not a null parameter:
        // Postgres cannot infer the type of a bare `? is null`, and the
        // far-future sentinel it replaced was out of timestamp range outright.
        given(
            balanceTransactionRepository.findByTypeNewest(
                anyLong(),
                nn(any()),
                nn(any(Pageable::class.java)),
            ),
        ).willAnswer { invocation ->
            val types = invocation.getArgument<Collection<BalanceTxType>>(1)
            val pageable = invocation.getArgument<Pageable>(2)

            ledger
                .filter { it.type in types }
                .sortedByDescending { it.createdAt?.time ?: 0L }
                .take(pageable.pageSize)
        }
        given(reputationQueryService.getEvents(anyLong())).willReturn(reputation)
        given(gameHistoryService.history(anyLong())).willReturn(games)
        given(tournamentRepository.findAllById(anyIterable())).willReturn(tournaments)

        return ActivityQueryService(
            balanceTransactionRepository,
            reputationQueryService,
            gameHistoryService,
            tournamentRepository,
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> anyIterable(): Iterable<T> = org.mockito.ArgumentMatchers.any() ?: emptyList<T>()

    /** Launders a Mockito matcher (platform null) into a non-null type. */
    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun tournament(id: String, name: String) =
        Tournament(
            id = id,
            name = name,
            slug = id,
            organizer = owner,
            startsAt = Instant.EPOCH,
            endsAt = Instant.EPOCH.plusSeconds(3600),
            durationMins = 60,
        )

    private fun reputationEvent(id: Long, day: Int) =
        ReputationEventDto(
            id = id,
            delta = -5,
            reason = "Abandoned a game",
            source = ReputationSource.SYSTEM,
            caseId = null,
            gameId = "g$id",
            createdAt = at(day, 9).time,
        )

    @Test
    fun `a day of play is one row per speed, not one per game`() {
        val service =
            service(
                games =
                    listOf(
                        game("a", day = 3, hour = 10),
                        game("b", day = 3, hour = 11, winnerSide = GameSide.BLACK),
                        game("c", day = 3, hour = 12, winnerSide = null),
                        game("d", day = 3, hour = 13, speed = Speed.BLITZ),
                    ),
            )

        val feed = service.feed(userId = 1L, viewerId = 1L, before = null, limit = 20)

        assertThat(feed).hasSize(2)

        val bullet = feed.first { it.counts?.speed == Speed.BULLET }

        assertThat(bullet.kind).isEqualTo(ActivityKind.GAMES_PLAYED)
        assertThat(bullet.counts?.games).isEqualTo(3)
        assertThat(bullet.counts?.wins).isEqualTo(1)
        assertThat(bullet.counts?.draws).isEqualTo(1)
        assertThat(bullet.counts?.losses).isEqualTo(1)
    }

    @Test
    fun `an annulled round is a game played and nobody's result`() {
        // EG-445: a guilty verdict annuls the cheat's round. It was played, so
        // it is a game; it is neither side's win, so it must not fall through
        // to "whatever is not a win or a draw" and read as a loss.
        val service =
            service(
                games =
                    listOf(
                        game("g1", day = 2, hour = 10, winnerSide = GameSide.WHITE),
                        game("g1", day = 2, hour = 11, winnerSide = GameSide.BLACK, annulled = true),
                    ),
            )

        val counts = service.feed(userId = 1L, viewerId = 1L, before = null, limit = 20).single().counts!!

        assertThat(counts.games).isEqualTo(2)
        assertThat(counts.wins).isEqualTo(1)
        assertThat(counts.draws).isEqualTo(0)
        assertThat(counts.losses).isEqualTo(0)
    }

    @Test
    fun `a visitor sees that a tournament was won, never for how much`() {
        val service =
            service(
                ledger = listOf(ledgerRow(1L, BalanceTxType.TOURNAMENT_WIN, "25.00", day = 4, referenceId = "t1")),
                tournaments = listOf(tournament("t1", "Monthly of Prize")),
            )

        val visitor = service.feed(userId = 1L, viewerId = 2L, before = null, limit = 20).single()

        assertThat(visitor.kind).isEqualTo(ActivityKind.TOURNAMENT_PRIZE)
        assertThat(visitor.subjectName).isEqualTo("Monthly of Prize")
        // Absent, not zeroed: "we are not telling you" and "it was nothing" are
        // different claims.
        assertThat(visitor.amountUsd).isNull()

        val own = service.feed(userId = 1L, viewerId = 1L, before = null, limit = 20).single()

        assertThat(own.amountUsd).isEqualByComparingTo("25.00")
    }

    @Test
    fun `a visitor never learns what was deposited, referred or rewarded`() {
        val service =
            service(
                ledger =
                    listOf(
                        ledgerRow(1L, BalanceTxType.CRYPTO_DEPOSIT, "100.00", day = 4),
                        ledgerRow(2L, BalanceTxType.REFERRAL_BONUS, "5.00", day = 5),
                        ledgerRow(3L, BalanceTxType.MISSION_REWARD, "2.00", day = 6),
                        ledgerRow(4L, BalanceTxType.FAIRPLAY_REFUND, "8.00", day = 7),
                    ),
            )

        assertThat(service.feed(userId = 1L, viewerId = 2L, before = null, limit = 20)).isEmpty()
        assertThat(service.feed(userId = 1L, viewerId = null, before = null, limit = 20)).isEmpty()
        assertThat(service.feed(userId = 1L, viewerId = 1L, before = null, limit = 20)).hasSize(4)
    }

    @Test
    fun `a day's net is the owner's business alone`() {
        val service = service(games = listOf(game("a", day = 3, hour = 10, money = "12.50")))

        assertThat(service.feed(1L, viewerId = 1L, before = null, limit = 20).single().amountUsd)
            .isEqualByComparingTo("12.50")
        assertThat(service.feed(1L, viewerId = 2L, before = null, limit = 20).single().amountUsd).isNull()
    }

    @Test
    fun `reputation is public, as its own endpoint already is`() {
        val service = service(reputation = listOf(reputationEvent(9L, day = 2)))

        val row = service.feed(1L, viewerId = null, before = null, limit = 20).single()

        assertThat(row.kind).isEqualTo(ActivityKind.REPUTATION)
        assertThat(row.reputationDelta).isEqualTo(-5)
    }

    @Test
    fun `paging by the cursor neither repeats a row nor skips one`() {
        val service =
            service(
                reputation = (1L..5L).map { reputationEvent(it, day = it.toInt()) },
            )

        val first = service.feed(1L, viewerId = 1L, before = null, limit = 2)
        val second = service.feed(1L, viewerId = 1L, before = first.last().at, limit = 2)
        val third = service.feed(1L, viewerId = 1L, before = second.last().at, limit = 2)

        val ids = (first + second + third).map { it.id }

        assertThat(ids).doesNotHaveDuplicates()
        assertThat(ids).hasSize(5)
    }

    @Test
    fun `a day of play is one bucket however the cursor falls on it`() {
        // The bucket is keyed on the day's LAST game, so a cursor landing inside
        // that day drops the whole bucket rather than re-emitting a partial one.
        val service =
            service(
                games =
                    listOf(
                        game("a", day = 3, hour = 9),
                        game("b", day = 3, hour = 20),
                        game("c", day = 4, hour = 9),
                    ),
            )

        val first = service.feed(1L, viewerId = 1L, before = null, limit = 1)
        val second = service.feed(1L, viewerId = 1L, before = first.single().at, limit = 5)

        assertThat(first.single().counts?.games).isEqualTo(1)
        assertThat(second).hasSize(1)
        assertThat(second.single().counts?.games).isEqualTo(2)
    }

    @Test
    fun `an oversized limit is clamped rather than honoured`() {
        val service = service(reputation = (1L..40L).map { reputationEvent(it, day = 1) })

        assertThat(service.feed(1L, viewerId = 1L, before = null, limit = 5000)).hasSize(40)
    }
}
