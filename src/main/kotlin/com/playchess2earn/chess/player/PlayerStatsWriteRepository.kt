package com.playchess2earn.chess.player

import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional

/**
 * Rebuilds [PlayerStats] rows from the games that produced them.
 *
 * Both statements are a **full recompute** of the players they touch, never a
 * delta. `GameConcludedEvent` is re-published on every terminal save — a rematch
 * round re-saves the already-concluded game — so a delta would count that game
 * twice. Recomputing from scratch is idempotent by construction, which is the
 * only property that makes an at-least-once event safe here.
 *
 * The money arm is the net of the reckoning facts on the game row and gates on
 * `stake_amount > 0` alone. `settled` records whether the ledger moved, and it
 * is false for every game while `money.enforce` is off; gating on it would zero
 * the column on every deployment that has not yet turned enforcement on. See
 * `WatchHighlightsRepository.findTopEarners`, whose expression this mirrors —
 * `PlayerEarningsConsistencyTest` is what keeps the two from drifting apart.
 *
 * `@Transactional` sits on the methods rather than on the callers: the listener
 * arrives inside `@ApplicationModuleListener`'s own transaction and joins it,
 * while the nightly job has none of its own.
 */
interface PlayerStatsWriteRepository : Repository<PlayerStats, Long> {
    /**
     * Recomputes both seats of [gameId] over their whole history.
     *
     * A player with no finished games produces no row at all, which is the state
     * the board reads as zeros.
     */
    @Modifying
    @Transactional
    @Query(nativeQuery = true, value = REFRESH_FOR_GAME)
    fun refreshForGame(
        @Param("gameId") gameId: String,
        @Param("statuses") statuses: Collection<String>,
    )

    /**
     * Recomputes every player who has ever finished a game. The repair path for
     * anything a dropped event lost, and the initial backfill.
     */
    @Modifying
    @Transactional
    @Query(nativeQuery = true, value = REFRESH_ALL)
    fun refreshAll(
        @Param("statuses") statuses: Collection<String>,
    )
}

/**
 * One row per seat per finished game: the player, their result, what the game
 * moved for them, what was staked, when it was played and the rating it moved.
 */
private const val SEATS = """
    SELECT l.white_player_id AS user_id,
           CASE WHEN g.winner_side IS NULL THEN 'D'
                WHEN g.winner_side = 'WHITE' THEN 'W'
                ELSE 'L' END                                        AS result,
           CASE WHEN coalesce(g.stake_amount, 0) <= 0 THEN 0
                WHEN g.winner_side = 'WHITE'
                    THEN g.stake_amount - coalesce(g.rake_amount, 0)
                WHEN g.winner_side IS NULL THEN 0
                ELSE -g.stake_amount END                            AS delta,
           l.bet                                                    AS bet,
           coalesce(g.settled_at, g.updated_at, g.created_at)       AS played_at,
           g.white_rating_delta                                     AS rating_delta
      FROM games g
      JOIN lobby l ON l.id = g.id
     WHERE g.status IN (:statuses)
       AND l.white_player_id IS NOT NULL
    UNION ALL
    SELECT l.black_player_id,
           CASE WHEN g.winner_side IS NULL THEN 'D'
                WHEN g.winner_side = 'BLACK' THEN 'W'
                ELSE 'L' END,
           CASE WHEN coalesce(g.stake_amount, 0) <= 0 THEN 0
                WHEN g.winner_side = 'BLACK'
                    THEN g.stake_amount - coalesce(g.rake_amount, 0)
                WHEN g.winner_side IS NULL THEN 0
                ELSE -g.stake_amount END,
           l.bet,
           coalesce(g.settled_at, g.updated_at, g.created_at),
           g.black_rating_delta
      FROM games g
      JOIN lobby l ON l.id = g.id
     WHERE g.status IN (:statuses)
       AND l.black_player_id IS NOT NULL
"""

/**
 * The grouped projection. `win_pct` reproduces the exact half-up integer
 * rounding the DTO used to do in Kotlin, so the number does not shift as the
 * source moves. `last_form` is aggregated newest-first, truncated to five and
 * reversed, because the wire order is oldest→newest.
 */
private const val AGGREGATE = """
    SELECT s.user_id,
           cast(count(*) AS int),
           cast(count(*) FILTER (WHERE s.result = 'W') AS int),
           cast(count(*) FILTER (WHERE s.result = 'D') AS int),
           cast(count(*) FILTER (WHERE s.result = 'L') AS int),
           cast(((count(*) FILTER (WHERE s.result = 'W')) * 100 + count(*) / 2) / count(*) AS int),
           coalesce(sum(s.delta), 0),
           avg(s.bet) FILTER (WHERE s.bet > 0),
           max(s.played_at),
           coalesce(
               (array_agg(s.rating_delta ORDER BY s.played_at DESC)
                   FILTER (WHERE s.rating_delta IS NOT NULL))[1], 0),
           reverse(substr(string_agg(s.result, '' ORDER BY s.played_at DESC), 1, 5)),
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

private const val REFRESH_FOR_GAME = """
    WITH seats AS (
        SELECT lg.white_player_id AS user_id FROM lobby lg
         WHERE lg.id = :gameId AND lg.white_player_id IS NOT NULL
        UNION
        SELECT lg.black_player_id FROM lobby lg
         WHERE lg.id = :gameId AND lg.black_player_id IS NOT NULL
    )
    $COLUMNS
    $AGGREGATE
    FROM ($SEATS) s
    WHERE s.user_id IN (SELECT user_id FROM seats)
    GROUP BY s.user_id
    $UPSERT
"""

private const val REFRESH_ALL = """
    $COLUMNS
    $AGGREGATE
    FROM ($SEATS) s
    GROUP BY s.user_id
    $UPSERT
"""
