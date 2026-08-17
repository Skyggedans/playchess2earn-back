-- Whether each player's camera was actually on during a recorded game.
--
-- Until now a denied camera was silently tolerated: the game carried on, the
-- backend never heard about it, and game_recording.status could reach COMPLETED
-- for an mp4 containing no video at all. On a platform where the camera is the
-- only thing that sees the room a player is sitting in, that is the failure that
-- matters — the player with something to hide is the one who declines.
--
-- LiveKit was already reporting all of it; track_published / track_unpublished /
-- track_muted were being logged and dropped.
--
-- A record, not an enforcement: a dropped connection and a covered lens look
-- identical from here, so this feeds a moderator, never an automatic forfeit.
-- dark_events is kept for that reason — a flapping connection reads differently
-- from one deliberate cut.
CREATE TABLE IF NOT EXISTS camera_presence (
    id                 BIGSERIAL    PRIMARY KEY,
    game_id            VARCHAR(255) NOT NULL,
    round_number       INTEGER      NOT NULL,
    identity           VARCHAR(255) NOT NULL,
    published          BOOLEAN      NOT NULL DEFAULT FALSE,
    went_dark          BOOLEAN      NOT NULL DEFAULT FALSE,
    first_published_at TIMESTAMP,
    last_dark_at       TIMESTAMP,
    dark_events        INTEGER      NOT NULL DEFAULT 0,
    created_at         TIMESTAMP,
    updated_at         TIMESTAMP,
    CONSTRAINT uq_camera_presence_round_participant
        UNIQUE (game_id, round_number, identity)
);

CREATE INDEX IF NOT EXISTS idx_camera_presence_game
    ON camera_presence (game_id, round_number);
