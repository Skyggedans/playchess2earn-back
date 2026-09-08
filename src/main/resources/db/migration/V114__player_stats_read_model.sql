-- The players catalog's sortable aggregates, precomputed.
--
-- The board sorts on total winnings, win rate and games played. None of those is
-- a column on `users`, so PlayerService used to page on `rating` and then run a
-- grouped join over games⋈lobby for the twelve rows it got back -- which can
-- order a page but never the board. This table is what makes them ORDER BY
-- columns.
--
-- Money is the net of the reckoning facts on the game row -- stake, rake, winner
-- -- the same expression WatchHighlightsRepository.findTopEarners and
-- GamePerformanceRepository.findUserGamesBetween carry, and deliberately NOT the
-- ledger: GAME_RESERVE / GAME_RESERVE_RELEASE are escrow movements, so summing
-- balance transactions counts a stake as a loss when it is posted and again when
-- it is returned.
--
-- No FK to `users`: this is a derived cache, and a closed account's aggregates
-- are not worth a cascade. Rows exist only for users who have finished a game;
-- the board reads it through a coalesced subquery, so a brand-new account still
-- lists, with zeros.
--
-- Table + indexes are also created by Hibernate (ddl-auto=update); guarded and
-- idempotent, like V95 / V113.
DO $$
BEGIN
    CREATE TABLE IF NOT EXISTS player_stats (
        user_id      bigint         NOT NULL PRIMARY KEY,
        games        integer        NOT NULL DEFAULT 0,
        wins         integer        NOT NULL DEFAULT 0,
        draws        integer        NOT NULL DEFAULT 0,
        losses       integer        NOT NULL DEFAULT 0,
        win_pct      integer        NOT NULL DEFAULT 0,
        total_won    numeric(19, 2) NOT NULL DEFAULT 0,
        avg_stake    numeric(19, 2),
        last_game_at timestamp,
        -- Rating change from the most recent rated game, and the last up-to-5
        -- results oldest->newest ("WWLDW"). Denormalised here so rendering a page
        -- is one primary-key batch read instead of three windowed scans.
        last_trend   integer        NOT NULL DEFAULT 0,
        last_form    varchar(5)     NOT NULL DEFAULT '',
        computed_at  timestamp      NOT NULL DEFAULT now()
    );

    -- The board's ORDER BY reads this table through a correlated subquery keyed
    -- on the primary key; INCLUDE makes each of those lookups index-only.
    CREATE INDEX IF NOT EXISTS idx_player_stats_cover
        ON player_stats (user_id)
        INCLUDE (total_won, games, win_pct, avg_stake, last_trend, last_form);

    -- The weekly rail and any future "top by X" read this directly.
    CREATE INDEX IF NOT EXISTS idx_player_stats_total_won ON player_stats (total_won DESC);

    -- The refresh walks a player's whole history from the seat columns, and
    -- NOTHING indexes them today: `lobby` carries only idx_lobby_tournament
    -- (V48). Without these, concluding one game sequentially scans lobby twice.
    IF to_regclass('public.lobby') IS NOT NULL THEN
        CREATE INDEX IF NOT EXISTS idx_lobby_white_player ON lobby (white_player_id);
        CREATE INDEX IF NOT EXISTS idx_lobby_black_player ON lobby (black_player_id);
    END IF;
END $$;
