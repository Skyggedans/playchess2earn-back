package com.playchess2earn.chess.game

/*
 * One row per player per round: the shared source of every read model that
 * counts games played, results or money (EG-490).
 *
 * A rematch is a new round under the same game id, and since EG-434 every round
 * of a staked series moves money of its own. The `games` row describes only the
 * round being played now: a rematch puts it back to START and clears its result
 * and its settlement, and a round that ends in CANCEL leaves the row cancelled
 * for good. Anything that counted the row therefore saw a series of N rounds as
 * one game with the last round's result, lost the whole series while a rematch
 * was being played, and lost it for ever when the last round was voided. These
 * fragments read `game_rounds` instead.
 *
 * Whose round it is and which colour they had come from the round's own seats
 * (EG-501): every rematch swaps the colours, and the lobby seats the players as
 * the latest round has them. V128 seated every round, and every save since
 * seats the round it writes, so the seat columns are what a player is matched
 * on — they carry `idx_game_rounds_white_player` / `_black_player`.
 *
 * Each fragment is a list of CTEs for a `WITH` clause, built at compile time
 * because a `@Query` needs a constant. They all take `:statuses` (the round
 * statuses that count, `GameStatus.FINISHED` everywhere today); the `_OF_USER`
 * ones take `:userId`, the `_OF_PLAYERS` ones read a `players(user_id)` CTE the
 * caller defines first, and `ROUND_MONEY_SINCE` takes `:since`.
 *
 * `seat` columns: game_id, round_number, round_count (rounds the match has had,
 * the current one included), status, side, user_id, opponent_id,
 * opponent_nickname (as seated in the round), winner_side, annulled, result,
 * rating_delta, stake_amount, rake_amount, settled, played_at, bet, game_type,
 * variant, time_limit, time_base, time_increment, duration_ms (the game's,
 * across every round).
 *
 * `result` is W, D or L from this player's side, or A for a round a fair-play
 * verdict annulled (EG-445): played, but nobody's win and nobody's loss, the
 * same reading the series score takes.
 *
 * `rating_delta` is the round's own. A round settled before V115 has none; for
 * a game of one round the game's figure is that round's, so it stands in.
 *
 * `played_at` is when the round ended, as a timestamptz. Compare it with bound
 * `java.util.Date` parameters as the other windows do; the driver sends them
 * with the JVM's offset, which is the zone `settled_at` was written in.
 */

private const val SEAT_COLUMNS_WHITE = """
           r.game_id                                                   AS game_id,
           r.number                                                    AS round_number,
           g.current_round_number                                      AS round_count,
           r.status                                                    AS status,
           'WHITE'                                                     AS side,
           r.white_player_id                                           AS user_id,
           r.black_player_id                                           AS opponent_id,
           coalesce(r.black_player_nickname, g.black_player_nickname)  AS opponent_nickname,
           r.winner_side                                               AS winner_side,
           r.annulled_by_case_id IS NOT NULL                           AS annulled,
           CASE WHEN r.annulled_by_case_id IS NOT NULL THEN 'A'
                WHEN r.winner_side IS NULL THEN 'D'
                WHEN r.winner_side = 'WHITE' THEN 'W'
                ELSE 'L' END                                           AS result,
           coalesce(r.white_rating_delta,
                    CASE WHEN g.current_round_number = 1 THEN g.white_rating_delta END) AS rating_delta,
"""

private const val SEAT_COLUMNS_BLACK = """
           r.game_id,
           r.number,
           g.current_round_number,
           r.status,
           'BLACK',
           r.black_player_id,
           r.white_player_id,
           coalesce(r.white_player_nickname, g.white_player_nickname),
           r.winner_side,
           r.annulled_by_case_id IS NOT NULL,
           CASE WHEN r.annulled_by_case_id IS NOT NULL THEN 'A'
                WHEN r.winner_side IS NULL THEN 'D'
                WHEN r.winner_side = 'BLACK' THEN 'W'
                ELSE 'L' END,
           coalesce(r.black_rating_delta,
                    CASE WHEN g.current_round_number = 1 THEN g.black_rating_delta END),
"""

private const val SEAT_COLUMNS_COMMON = """
           r.stake_amount,
           r.rake_amount,
           r.settled,
           coalesce(r.ended_at, r.settled_at, g.updated_at, g.created_at) AS played_at,
           l.bet,
           l.type                                                      AS game_type,
           l.variant,
           l.time_limit,
           l.time                                                      AS time_base,
           l.time_increment,
           g.duration_ms
"""

private const val SEAT_FROM_WITH_BOTS = """
    FROM game_rounds r
    JOIN games g ON g.id = r.game_id
    JOIN lobby l ON l.id = r.game_id
    WHERE r.status IN (:statuses)
"""

/*
 * A round against one of the platform's bots (EG-882) counts for nothing: no
 * game played, no result, no trophy metric, no money. Only the history reads
 * it, through [ROUND_MONEY_OF_USER_WITH_BOTS].
 */
private const val SEAT_FROM = """
    $SEAT_FROM_WITH_BOTS
      AND NOT EXISTS (
          SELECT 1 FROM user_roles ub
           WHERE ub.roles = 'BOT' AND ub.user_id IN (r.white_player_id, r.black_player_id)
      )
"""

/** Every round of a game that has a round ended at or after `:since`, or one with no end on record. */
private const val GAMES_SINCE = """
      AND r.game_id IN (
          SELECT w.game_id FROM game_rounds w
           WHERE w.ended_at >= :since OR w.ended_at IS NULL
      )
"""

private const val SEAT_OF_USER = """
    seat AS (
        SELECT $SEAT_COLUMNS_WHITE $SEAT_COLUMNS_COMMON $SEAT_FROM
           AND r.white_player_id = :userId
        UNION ALL
        SELECT $SEAT_COLUMNS_BLACK $SEAT_COLUMNS_COMMON $SEAT_FROM
           AND r.black_player_id = :userId
    )
"""

private const val SEAT_OF_USER_WITH_BOTS = """
    seat AS (
        SELECT $SEAT_COLUMNS_WHITE $SEAT_COLUMNS_COMMON $SEAT_FROM_WITH_BOTS
           AND r.white_player_id = :userId
        UNION ALL
        SELECT $SEAT_COLUMNS_BLACK $SEAT_COLUMNS_COMMON $SEAT_FROM_WITH_BOTS
           AND r.black_player_id = :userId
    )
"""

private const val SEAT_OF_PLAYERS = """
    seat AS (
        SELECT $SEAT_COLUMNS_WHITE $SEAT_COLUMNS_COMMON $SEAT_FROM
           AND r.white_player_id IN (SELECT p.user_id FROM players p)
        UNION ALL
        SELECT $SEAT_COLUMNS_BLACK $SEAT_COLUMNS_COMMON $SEAT_FROM
           AND r.black_player_id IN (SELECT p.user_id FROM players p)
    )
"""

private const val SEAT_ALL = """
    seat AS (
        SELECT $SEAT_COLUMNS_WHITE $SEAT_COLUMNS_COMMON $SEAT_FROM
           AND r.white_player_id IS NOT NULL
        UNION ALL
        SELECT $SEAT_COLUMNS_BLACK $SEAT_COLUMNS_COMMON $SEAT_FROM
           AND r.black_player_id IS NOT NULL
    )
"""

private const val SEAT_SINCE = """
    seat AS (
        SELECT $SEAT_COLUMNS_WHITE $SEAT_COLUMNS_COMMON $SEAT_FROM
           AND r.white_player_id IS NOT NULL $GAMES_SINCE
        UNION ALL
        SELECT $SEAT_COLUMNS_BLACK $SEAT_COLUMNS_COMMON $SEAT_FROM
           AND r.black_player_id IS NOT NULL $GAMES_SINCE
    )
"""

/*
 * What each round moved for its player — the `delta` column of the `money` CTE.
 *
 * The ledger is the truth wherever it was used, and the round records say
 * which round moved what:
 *
 *  - A casual round moves nothing.
 *  - A game the ledger escrowed (the player has a `GAME_RESERVE` under it) moved
 *    what the ledger says. A round that settled (`settled`) moved exactly what
 *    its record says: `MoneyService.settle` posts GAME_LOSS = -stake and
 *    GAME_WIN = stake - rake from the same numbers. Whatever the ledger moved
 *    that no settled round accounts for belongs to the earliest round that did
 *    not settle — in practice the first round of a series played before V123,
 *    which has no record (before EG-434 only a lobby's first round escrowed).
 *    Every other round moved nothing. So a game's rounds always add up to its
 *    GAME_WIN and GAME_LOSS rows.
 *  - A game the ledger never escrowed — every game while `money.enforce` is
 *    off — moved nothing anywhere, and the round counts what it was played
 *    for: its record's stake and rake, gated on the stake and not on
 *    `settled`, which is false for every such round. A round with no record
 *    counts nothing. Gating on `settled` here would zero every money figure on
 *    a deployment that has not turned enforcement on.
 *
 * An annulled round keeps its money: the verdict's refund and clawback are
 * ledger rows of the tribunal case, shown on their own.
 */
private const val MONEY = """
    ledger AS (
        SELECT bt.reference_id AS game_id,
               bt.user_id,
               bool_or(bt.type = 'GAME_RESERVE') AS escrowed,
               coalesce(sum(bt.amount) FILTER (WHERE bt.type IN ('GAME_WIN', 'GAME_LOSS')), 0) AS net
          FROM balance_transactions bt
         WHERE bt.reference_type = 'LobbyGame'
           AND bt.reference_id IN (SELECT s.game_id FROM seat s)
         GROUP BY bt.reference_id, bt.user_id
    ),
    priced AS (
        SELECT s.*,
               CASE WHEN coalesce(s.stake_amount, 0) <= 0 THEN 0
                    WHEN s.winner_side = s.side THEN s.stake_amount - coalesce(s.rake_amount, 0)
                    WHEN s.winner_side IS NULL THEN 0
                    ELSE -s.stake_amount END                                    AS recorded,
               coalesce(lg.escrowed, false)                                     AS escrowed,
               coalesce(lg.net, 0)                                              AS ledger_net,
               s.settled IS NOT TRUE
                   AND row_number() OVER (
                       PARTITION BY s.game_id, s.user_id
                       ORDER BY (s.settled IS TRUE), s.round_number
                   ) = 1                                                        AS first_unsettled
          FROM seat s
          LEFT JOIN ledger lg ON lg.game_id = s.game_id AND lg.user_id = s.user_id
    ),
    money AS (
        SELECT p.*,
               CASE WHEN p.bet <= 0 THEN 0
                    WHEN NOT p.escrowed THEN p.recorded
                    WHEN p.settled IS TRUE THEN p.recorded
                    WHEN p.first_unsettled
                        THEN p.ledger_net - coalesce(
                            sum(p.recorded) FILTER (WHERE p.settled IS TRUE)
                                OVER (PARTITION BY p.game_id, p.user_id), 0)
                    ELSE 0 END                                                  AS delta
          FROM priced p
    )
"""

/** `seat` for one player: `:statuses`, `:userId`. */
const val ROUND_SEATS_OF_USER = SEAT_OF_USER

/** `seat` for every player: `:statuses`. */
const val ROUND_SEATS_ALL = SEAT_ALL

/** `seat`, `ledger`, `priced`, `money` for one player: `:statuses`, `:userId`. */
const val ROUND_MONEY_OF_USER = "$SEAT_OF_USER, $MONEY"

/**
 * [ROUND_MONEY_OF_USER] with the rounds against a bot kept (EG-882): the game
 * history's, which shows every game played, counted or not.
 */
const val ROUND_MONEY_OF_USER_WITH_BOTS = "$SEAT_OF_USER_WITH_BOTS, $MONEY"

/** `seat` … `money` for the caller's `players(user_id)` CTE: `:statuses`. */
const val ROUND_MONEY_OF_PLAYERS = "$SEAT_OF_PLAYERS, $MONEY"

/** `seat` … `money` for every player: `:statuses`. */
const val ROUND_MONEY_ALL = "$SEAT_ALL, $MONEY"

/**
 * `seat` … `money` for every player, over the games that have a round ended
 * since `:since`: `:statuses`, `:since`. Whole games, not just the rounds in the
 * window, because a round's money can depend on the game's other rounds; the
 * caller filters `played_at` to its window.
 */
const val ROUND_MONEY_SINCE = "$SEAT_SINCE, $MONEY"
