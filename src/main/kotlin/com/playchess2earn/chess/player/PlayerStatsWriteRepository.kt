package com.playchess2earn.chess.player

import com.playchess2earn.chess.game.ROUND_MONEY_ALL
import com.playchess2earn.chess.game.ROUND_MONEY_OF_PLAYERS
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional

/**
 * Rebuilds [PlayerStats] rows from the rounds that produced them (EG-490).
 *
 * Both statements are a **full recompute** of the players they touch, never a
 * delta. `GameConcludedEvent` is re-published on every terminal save — a rematch
 * round re-saves the already-concluded game — so a delta would count that round
 * twice. Recomputing from scratch is idempotent by construction, which is the
 * only property that makes an at-least-once event safe here.
 *
 * Rounds, not games: a staked series of four rounds is four games played and
 * four results, each from the seat its player had in it, and the money is the
 * shared rule in `RoundSeatSql` — what the ledger moved wherever the game was
 * escrowed, and otherwise what the round was played for (gating on `settled`
 * would zero the column on every deployment that has not yet turned
 * enforcement on). `WatchHighlightsRepository.findTopEarners` and the
 * performance panel read the same rule — `PlayerEarningsConsistencyTest` is
 * what keeps the three from drifting apart.
 *
 * `@Transactional` sits on the methods rather than on the callers: the listener
 * arrives inside `@ApplicationModuleListener`'s own transaction and joins it,
 * while the nightly job has none of its own.
 */
interface PlayerStatsWriteRepository : Repository<PlayerStats, Long> {
    /**
     * Recomputes both players of [gameId] over their whole history.
     *
     * A player with no finished rounds produces no row at all, which is the
     * state the board reads as zeros.
     */
    @Modifying
    @Transactional
    @Query(nativeQuery = true, value = REFRESH_FOR_GAME)
    fun refreshForGame(
        @Param("gameId") gameId: String,
        @Param("statuses") statuses: Collection<String>,
    )

    /**
     * Recomputes every player who has ever finished a round. The repair path for
     * anything a dropped event lost, and the initial backfill.
     */
    @Modifying
    @Transactional
    @Query(nativeQuery = true, value = REFRESH_ALL)
    fun refreshAll(
        @Param("statuses") statuses: Collection<String>,
    )
}

/** Newest round first; a game's rounds in reverse order of play. */
private const val NEWEST_FIRST = "m.played_at DESC, m.game_id DESC, m.round_number DESC"

/**
 * The grouped projection over the `money` CTE, one row per player.
 *
 * `win_pct` reproduces the exact half-up integer rounding the DTO used to do in
 * Kotlin, so the number does not shift as the source moves. A round a fair-play
 * verdict annulled (`A`) is a game, and none of a win, a draw or a loss — so it
 * also stays out of `last_form`, which shows results. `last_form` is aggregated
 * newest-first, truncated to five and reversed, because the wire order is
 * oldest→newest.
 */
private const val AGGREGATE = """
    SELECT m.user_id,
           cast(count(*) AS int),
           cast(count(*) FILTER (WHERE m.result = 'W') AS int),
           cast(count(*) FILTER (WHERE m.result = 'D') AS int),
           cast(count(*) FILTER (WHERE m.result = 'L') AS int),
           cast(((count(*) FILTER (WHERE m.result = 'W')) * 100 + count(*) / 2) / count(*) AS int),
           coalesce(sum(m.delta), 0),
           avg(m.bet) FILTER (WHERE m.bet > 0),
           max(m.played_at),
           coalesce(
               (array_agg(m.rating_delta ORDER BY $NEWEST_FIRST)
                   FILTER (WHERE m.rating_delta IS NOT NULL))[1], 0),
           coalesce(
               reverse(substr(string_agg(m.result, '' ORDER BY $NEWEST_FIRST)
                   FILTER (WHERE m.result <> 'A'), 1, 5)), ''),
           now()
"""

private const val COLUMNS = """
    INSERT INTO player_stats (user_id, games, wins, draws, losses, win_pct,
                              total_won, avg_stake, last_game_at, last_trend,
                              last_form, computed_at)
"""

private const val UPSERT = """
    ON CONFLICT (user_id) DO UPDATE SET
        games = excluded.games,
        wins = excluded.wins,
        draws = excluded.draws,
        losses = excluded.losses,
        win_pct = excluded.win_pct,
        total_won = excluded.total_won,
        avg_stake = excluded.avg_stake,
        last_game_at = excluded.last_game_at,
        last_trend = excluded.last_trend,
        last_form = excluded.last_form,
        computed_at = excluded.computed_at
"""

/** The players of [PlayerStatsWriteRepository.refreshForGame]'s game: whoever sat in its rounds. */
private const val REFRESH_FOR_GAME = """
    WITH players AS (
        SELECT r.white_player_id AS user_id FROM game_rounds r
         WHERE r.game_id = :gameId AND r.white_player_id IS NOT NULL
        UNION
        SELECT r.black_player_id FROM game_rounds r
         WHERE r.game_id = :gameId AND r.black_player_id IS NOT NULL
    ),
    $ROUND_MONEY_OF_PLAYERS
    $COLUMNS
    $AGGREGATE
    FROM money m
    GROUP BY m.user_id
    $UPSERT
"""

private const val REFRESH_ALL = """
    WITH $ROUND_MONEY_ALL
    $COLUMNS
    $AGGREGATE
    FROM money m
    GROUP BY m.user_id
    $UPSERT
"""
