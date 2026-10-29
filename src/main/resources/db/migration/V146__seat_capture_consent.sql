-- What each player of a Full (recordable) board agreed to keep live, and when
-- (EG-639). The client declares with its create, accept or search whether its
-- device can share a whole screen; the seat is then held to camera and
-- microphone, plus the screen when it can (GR-PRES-17). One row per board and
-- player, written once and never updated: it is the consent record a dispute
-- points to, and the capture monitor reads it to know what a seat must show.
--
-- No FK on lobby_id, for the same reason tournament_visits has none on
-- tournament_id: an evidence row must never be what blocks or cascades a
-- lobby delete. The id is IDENTITY, so no sequence is needed, and the unique
-- key on (lobby_id, user_id) is the only lookup, so no other index is either.
--
-- A new table the entity SeatCaptureConsent maps; ddl-auto alone would leave
-- it to Hibernate, which FreshDatabaseMigrationTest refuses.
CREATE TABLE IF NOT EXISTS seat_capture_consent (
    id                  BIGSERIAL PRIMARY KEY,
    lobby_id            VARCHAR(16)                 NOT NULL,
    user_id             BIGINT                      NOT NULL,
    requires_camera     BOOLEAN                     NOT NULL,
    requires_microphone BOOLEAN                     NOT NULL,
    requires_screen     BOOLEAN                     NOT NULL,
    declared_at         TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    created_at          TIMESTAMP,
    updated_at          TIMESTAMP,
    CONSTRAINT uq_seat_capture_consent_lobby_user UNIQUE (lobby_id, user_id)
);
