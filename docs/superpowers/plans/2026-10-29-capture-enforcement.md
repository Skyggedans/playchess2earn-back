# Capture Enforcement Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A Full (recordable) game holds its players to the capture they agreed to. Each seat's required sources are declared and stored as the consent record, and a player holds at most one Full seat. The server polls LiveKit for every live Full game, and a player whose required capture stays down past a 30 s lapse loses the game (`CAPTURE_LOST`). The table sees the countdown on the presence frame, and each player's "Spectators can see me" choice is stored.

**Architecture:** `lobby` owns the declaration (`SeatCaptureConsent` + `SeatCaptureService`) and the one-Full-seat rule (`FullSeatGuard`). The guard asks `game` through a `LiveRecordableSeatPort` which boards are being played, and `game` asks the guard back, through the `LobbyService` it already holds, before a Full rematch opens a round. `game` owns the lapse clock: Redis state shaped like the disconnect window (`GameCaptureLapses`), its frame fields (`wcd`/`bcd`) and its realtime sweep (`GameService.checkCaptureDeadline`). Before it forfeits anyone, the sweep takes a last look through a `CaptureLookPort`. `livekit` implements that port against `RoomService.ListParticipants`. It also runs the 5-second ShedLocked poll and the webhook fast path. This is plan 2 of 4 for EG-639: plan 1 (recording privacy) ships before it, and the front plans 3–4 ship after it.

**Tech Stack:** Kotlin 2.3 / Spring Boot 3.5 / Spring Modulith, LiveKit server SDK 0.8.0 (`RoomServiceClient.listParticipants(roomName): Call<List<LivekitModels.ParticipantInfo>>`, `LivekitModels.TrackInfo`), Redis (`RedisTemplate`), Postgres advisory locks, ShedLock, Flyway, JUnit 5 + Mockito + AssertJ + Testcontainers.

**Spec:** `playchess2earn-front/docs/superpowers/specs/2026-10-29-fair-play-capture-design.md`, sections *Decisions*, *One Full table at a time*, *Consent*, *A lapse*, *Spectators* and *Deploy order*. The EG-639 back/front contract (items 1–10) pins the wire names quoted below.

## Global Constraints

- Read `.claude/skills/kotlin-style/SKILL.md` before the first `.kt` edit. `CLAUDE.md`'s *Migrations*, *Modulith rules* and *Locking and transactions* sections apply to every task.
- Plan 1 (`2026-10-29-recording-privacy.md`) lands first. Build on the `RecordingProperties`, `application.yml` and `.env.example` text it leaves, and do not redo any of its tasks.
- Full means `LobbyGame.recordable == true` and Off means false. There is no mode field.
- Use these wire names exactly as written:
  - `"screenCapable": Boolean?` in the bodies of `POST /lobby` and `POST /matchmaking`.
  - `PUT /lobby/{id}/accept?screenCapable=true|false`.
  - HTTP 409 with `ApiExceptionDto.error = "FULL_TABLE_HELD"`.
  - Presence frame `"wcd": Long?` and `"bcd": Long?` (epoch ms) on `/topic/game/{id}/presence`.
  - `GameConclusionReason.CAPTURE_LOST`.
  - Settings field `"showToSpectators": Boolean`, default false.
  - Property `lobby.recording.enforce-undeclared`, set by env `LOBBY_RECORDING_ENFORCE_UNDECLARED`, default false.
- No other wire change. A Full rematch refused under GR-PRES-18 (Task 5) travels over STOMP on the existing `UNABLE_TO_CONFIRM_OFFER` code with its own message, as `requireRematchAllowance` already does, so the front needs no new code for it.
- A seat that sends no `screenCapable` is undeclared. What each seat must keep live:
  - Declared: {CAMERA, MICROPHONE}, plus SCREEN_SHARE when `screenCapable == true`.
  - Undeclared: nothing while the flag is false, and {CAMERA, MICROPHONE} while it is true.
  - Off games store nothing.
- Timings (GR-PRES-17): a 30 s start window, a 30 s lapse, and a poll every 5 s. A source is live only when it is published AND unmuted. A player's LiveKit identity is `player-{userId}`.
  - The contract says "from game start". Each round has its own egress, so the window is counted from the round's own recording start (`GameRecording.recordingStartedAt`, set by `egress_started`). That is never earlier than the round's start, so nobody is judged before the recorder is there to see them, and a rematch round gets a fresh window.
- What happens when a lapse expires, case by case:
  - Normally: FORFEIT/`CAPTURE_LOST`, and the pot goes to the opponent.
  - Fewer than 2 moves: the round is voided against the lapsed player, as GR-PRES-11 does (`settleBeforeFirstMoves`).
  - Both seats lapsed when the first lapse falls due: the round is voided, both stakes are refunded and nobody is charged.
  - The room cannot be read, or the round's recording is not `RECORDING`: no lapse arms, and standing lapses stand down.
  - The seat's player has a disconnect window: no capture lapse runs, because the disconnect window governs.
  - The maintenance wall was up while the lapse ran: the lapse stands down.
  - The anti-cheat master switch is off: nothing arms and nothing forfeits.
- `GameType.TOURNAMENT` boards are outside both rules: they never count as a Full seat and are never polled. Tournament consent is still stubbed (`TournamentEntrantResolver.kt:46-48`).
- No STOMP destination changes and no token changes: `LiveKitService.createToken` keeps its grants.
- **Lock order for a Full seat, on every path:**
  1. Every refusal that touches no money, including the unlocked FULL_TABLE_HELD answer.
  2. The caller's own Full-seat claim (`pg_advisory_xact_lock`, keyed by the caller's id). A rematch CONFIRM takes both seats' claims, lowest user id first.
  3. The same check again, under the claim.
  4. The lobby row (`findByIdForUpdate`, on accept only).
  5. Money.

  No path that holds a lobby row asks for a claim.
- **Lock order for the capture forfeit:**
  1. The Redis claim.
  2. Every stand-down branch, holding no DB lock (the LiveKit look runs here, inside the sweep's transaction but before any row is locked; its call timeout is `LiveKitService`'s own).
  3. `lockPlayers` (users rows, in id order).
  4. Money.
  5. The version-checked `saveGame`.
- Every task gets a RED `test(scope): … must …` commit, then the `feat`/`fix` commit that greens it. Subjects end with `(EG-639)`. No `Co-Authored-By`. Stage by explicit path. `./gradlew test` must be green before the push, and only one heavy Gradle run per machine at a time.
- Migrations (Tasks 1, 6 and 12):
  - Write each one as `V000__…` while its task is in progress.
  - At the task's green commit, give it the next free number from `ls src/main/resources/db/migration/ | sort -t V -k2 -n | tail -1`.
  - Each one appends its checksum line, bumps `(1..N)` in `FreshDatabaseMigrationTest` and `MigrateFromEmptyDatabaseRawTest`, and moves the counts in `docs/database-bootstrap.md`. That doc still says V143 while the head is V144; the first of the three brings it to the real head.
  - Before the push, run `git pull --ff-only`. If the head moved, renumber all three migrations, together with their checksum lines and the `(1..N)` ranges.
- `FreshDatabaseMigrationTest` boots Hibernate with `ddl-auto=validate` over the migrated schema and fails on any table or column only Hibernate would create. A new entity or column therefore always comes with its migration here, never with `ddl-auto: update` alone.

## Review Focus

1. A double click on "Find an opponent" with Full: the second POST gets back the search already running, not FULL_TABLE_HELD (pinned in Task 4).
2. LiveKit's API is unreachable for a minute mid-game: nobody forfeits. Standing lapses stand down, and arm afresh once the room can be read again (pinned in Tasks 8 and 9).
3. A microphone is published but muted: it counts as missing. LiveKit sends no mute webhook, so only the poll sees this (pinned in Task 9).
4. A Rec challenge is accepted from the notification bell (`PUT /notifications/{id}/accept`): no declaration reaches the server. The accept still meets the Full-seat rule, and the seat is stored as undeclared (pinned in Task 3).
5. A recordable arena board: it never counts as a Full seat and is never polled (pinned in Tasks 2 and 10).
6. A player finishes a Full game, sits down at a new Full table, and then their old opponent's rematch offer is confirmed: the round does not open and no stake moves (pinned in Task 5).
7. A rematch round opens on a board where a lapse was running in the last round: the new round starts with no lapse and no `wcd`/`bcd` (pinned in Task 8).

## Settled before execution (2026-10-29)

The writer's open questions, answered so the executor does not stop on them:

- **Bell accept:** the front accepts Rec challenges through `PUT /lobby/{id}/accept?screenCapable=` (front plan 3, Task 9). `PUT /notifications/{id}/accept` stays as it is — undeclared, as Review Focus 4 says.
- **One Full seat from the back deploy on:** accepted. Until the new front ships, the old form makes every staked game Full, so a player holds one staked table at a time. Production is a nominal stand with no real players yet.
- **Rematch:** GR-PRES-18 covers a Full rematch too (Task 5 stays).
- **Arena boards:** out of both rules, as planned; tournament capture is EG-645.
- **A room or egress that never came up:** the round's recording row (FAILED or absent) is the flag the case panel reads; no separate list now.
- **Owner's decision on the waiting seat (front, for context):** while a Full table waits or a search runs, the client holds only the screen; camera and microphone open when the room does. The start window (Task 8/9) therefore also covers the camera and microphone being opened at game start.
- **Task 13 is not executed now** — it waits for the front deploy.

---

### Task 1: A seat's required sources are stored as its consent record

**Files:**
- Create: `src/main/kotlin/com/playchess2earn/chess/lobby/CaptureSource.kt`
- Create: `src/main/kotlin/com/playchess2earn/chess/lobby/SeatCaptureConsent.kt` (entity, repository, `requiredSources` extension)
- Create: `src/main/kotlin/com/playchess2earn/chess/lobby/SeatCaptureService.kt`
- Create: `src/main/resources/db/migration/V000__seat_capture_consent.sql`
- Modify: `src/main/kotlin/com/playchess2earn/chess/lobby/RecordingPolicy.kt` (`RecordingProperties`)
- Modify: `src/main/resources/application.yml` (`lobby.recording`, after `required-above-stake`), `.env.example` (after `#LOBBY_RECORDING_MIN_STAKE=`), `docker-compose.yml` (pc2e `environment:`, after `- LOBBY_RECORDING_MIN_STAKE`)
- Modify: `src/test/resources/db/applied-migration-checksums.txt`, `src/test/kotlin/com/playchess2earn/chess/migration/FreshDatabaseMigrationTest.kt:74`, `src/test/kotlin/com/playchess2earn/chess/migration/MigrateFromEmptyDatabaseRawTest.kt:121,181,192`, `docs/database-bootstrap.md:61,103,106-112`
- Test: `src/test/kotlin/com/playchess2earn/chess/lobby/SeatCaptureServiceTest.kt`

**Interfaces:**
- Produces:
  ```kotlin
  enum class CaptureSource { CAMERA, MICROPHONE, SCREEN_SHARE }

  @Entity
  @Table(
      name = "seat_capture_consent",
      uniqueConstraints = [UniqueConstraint(name = "uq_seat_capture_consent_lobby_user", columnNames = ["lobby_id", "user_id"])],
  )
  class SeatCaptureConsent(
      @Id @GeneratedValue(strategy = GenerationType.IDENTITY) val id: Long? = null,
      @Column(name = "lobby_id", nullable = false, length = 16) val lobbyId: String,
      @Column(name = "user_id", nullable = false) val userId: Long,
      @Column(name = "requires_camera", nullable = false) val requiresCamera: Boolean,
      @Column(name = "requires_microphone", nullable = false) val requiresMicrophone: Boolean,
      @Column(name = "requires_screen", nullable = false) val requiresScreen: Boolean,
      @Column(name = "declared_at", nullable = false) val declaredAt: Instant,
  ) : AbstractEntity()

  val SeatCaptureConsent.requiredSources: Set<CaptureSource>

  interface SeatCaptureConsentRepository : JpaRepository<SeatCaptureConsent, Long> {
      fun findByLobbyIdAndUserId(lobbyId: String, userId: Long): SeatCaptureConsent?
  }

  @Service
  class SeatCaptureService(repository: SeatCaptureConsentRepository, properties: RecordingProperties) {
      /** Stores [userId]'s declaration for [lobby] — only for a recordable board, only when [screenCapable] was sent. */
      fun declare(lobby: LobbyGame, userId: Long, screenCapable: Boolean?)

      /** What [userId]'s seat at [lobbyId] must keep live (GR-PRES-17); empty when nothing is enforced. */
      @Transactional(readOnly = true)
      fun requiredSources(lobbyId: String, userId: Long): Set<CaptureSource>
  }

  // RecordingProperties, new last field
  val enforceUndeclared: Boolean = false
  ```

There is one row per (board, player), written once and never updated. A rematch round reuses the row, and the seat follows the player through the EG-501 seat swaps, so it is keyed by user rather than by side. A game's id is its lobby's (`@MapsId`), so `lobbyId` is also the game id. The entity's KDoc says that this row is the consent record a dispute points to (the spec's *Consent*).

The migration creates the table; `ddl-auto` alone would fail `FreshDatabaseMigrationTest`. It is shaped like V112 (`tournament_visits`), the last IDENTITY table:

```sql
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
```

Its header names EG-639 and says why there is no foreign key to `lobby`: an evidence row must never be what blocks or cascades a lobby delete. The id is `IDENTITY`, so no sequence is needed. The unique key serves `findByLobbyIdAndUserId`, so no other index is needed.

- [ ] **Step 1: Write the failing tests** (mocked repository; `LobbyGame` fixture as in `LobbyServiceRowLockTest.board`)

```kotlin
@Test fun `a Full seat that can share a screen must keep camera, microphone and screen live`()  // declare(board(recordable = true), 7L, true); find → saved row; requiredSources == setOf(CAMERA, MICROPHONE, SCREEN_SHARE)
@Test fun `a Full seat on a device with no screen capture must keep camera and microphone live`() // declare(.., false) → saved requiresScreen == false; requiredSources == setOf(CAMERA, MICROPHONE)
@Test fun `a declaration says when it was made`()                                                // saved.declaredAt within [before, after]
@Test fun `an Off board stores no declaration`()                                                  // declare(board(recordable = false), 7L, true) → never save
@Test fun `a seat that sent nothing stores nothing`()                                             // declare(.., null) → never save
@Test fun `an undeclared seat is held to nothing while undeclared seats are not enforced`()       // no row, RecordingProperties() → emptySet()
@Test fun `an undeclared seat must keep camera and microphone live once undeclared seats are enforced`() // RecordingProperties(enforceUndeclared = true) → setOf(CAMERA, MICROPHONE)
```

- [ ] **Step 2: Run them and expect FAIL** (the classes do not exist yet)

Run: `./gradlew test --tests 'com.playchess2earn.chess.lobby.SeatCaptureServiceTest'`

- [ ] **Step 3: Implement the pieces above**
  - In yml, add `enforce-undeclared: ${LOBBY_RECORDING_ENFORCE_UNDECLARED:false}`. Its comment says this stays off until the client that declares `screenCapable` is deployed. Once it is on, an undeclared seat in a Full game must keep camera and microphone live, so leaving the field out is no way around the rule.
  - In `.env.example`, add `#LOBBY_RECORDING_ENFORCE_UNDECLARED=true` with the same note in one line.
  - In compose, add `- LOBBY_RECORDING_ENFORCE_UNDECLARED`.
  - The migration, renamed to `V<N>`. Append `N=0` to the checksum file, run `AppliedMigrationChecksumsTest`, and copy the real checksum from its failure message. Set `(1..N)` in the two raw tests. In the bootstrap doc, update "V1..V<N> (the latest)" and "Successfully applied <N> migrations" (both still say 143), and append "V144 widens a CHECK" if it is still missing and "V<N> adds a table" to the per-version line.

- [ ] **Step 4: Run them and expect PASS**, plus `RecordingPolicyTest`, which must stay green, and `./gradlew test --tests 'com.playchess2earn.chess.migration.*'`, where `FreshDatabaseMigrationTest` proves the table matches the entity.

- [ ] **Step 5: Commit the RED test first, then the change:**
  - `test(lobby): a Full seat must be held to the sources its player declared — camera and microphone, and the screen when the device can share one — and an undeclared seat to nothing until undeclared seats are enforced, then to camera and microphone (EG-639)`
  - `feat(lobby): each Full seat now stores the sources it must keep live and when its player declared them, as the consent record a dispute can point to, in a seat_capture_consent table V<N> creates, and LOBBY_RECORDING_ENFORCE_UNDECLARED decides whether a seat that declared nothing is held to camera and microphone (EG-639)`

### Task 2: Who already holds a Full seat

**Files:**
- Modify: `src/main/kotlin/com/playchess2earn/chess/shared/exception/ApiErrorCode.kt` (new last entry)
- Create: `src/main/kotlin/com/playchess2earn/chess/lobby/LiveRecordableSeatPort.kt`
- Create: `src/main/kotlin/com/playchess2earn/chess/lobby/FullSeatGuard.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/lobby/LobbyRepository.kt`
- Create: `src/main/kotlin/com/playchess2earn/chess/game/LiveRecordableSeatAdapter.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/game/GameRepository.kt`
- Test: `src/test/kotlin/com/playchess2earn/chess/lobby/FullSeatGuardTest.kt`, `src/test/kotlin/com/playchess2earn/chess/game/LiveRecordableSeatRepositoryTest.kt`

**Interfaces:**
- Produces:
  ```kotlin
  // ApiErrorCode
  /** A Full (recorded) create, accept or search by a player who already holds a Full seat (GR-PRES-18). Carried on a 409. */
  FULL_TABLE_HELD,

  // lobby — a fun interface, so a test can hand in `LiveRecordableSeatPort { false }`
  fun interface LiveRecordableSeatPort {
      /** Whether [userId] sits at a Full board outside tournaments that is being played, or was accepted moments ago and still waits for its game. */
      fun seatedAtLiveRecordableBoard(userId: Long): Boolean
  }

  @Component
  class FullSeatGuard(lobbyRepository: LobbyRepository, store: MatchmakingStore, liveSeats: LiveRecordableSeatPort) {
      /** Throws CodedApiException(CONFLICT, FULL_TABLE_HELD, "You already have a Full table — finish or cancel it first") when [userId] holds one. Reads only. */
      fun requireNoneHeld(userId: Long)

      /** [userId]'s Full-seat claim, held until the caller's transaction ends; the second of two claims for one player waits here. */
      @Transactional(propagation = Propagation.MANDATORY)
      fun claim(userId: Long)
  }

  // LobbyRepository
  fun existsByCreatorIdAndRecordableAndStatus(creatorId: Long, recordable: Boolean, status: LobbyGameStatus): Boolean

  @IgnorableReturnValue
  @Transactional(propagation = Propagation.MANDATORY)
  @Query(
      nativeQuery = true,
      value = "select count(*) from (select pg_advisory_xact_lock(hashtext('full-seat'), hashtext(cast(:userId as text)))) as claimed",
  )
  fun lockFullSeat(@Param("userId") userId: Long): Long

  // game
  @Component class LiveRecordableSeatAdapter(gameRepository: GameRepository) : LiveRecordableSeatPort

  // GameRepository
  @Query(
      nativeQuery = true,
      value = """
          select exists (
              select 1 from lobby l left join games g on g.id = l.id
              where l.recordable and l.status = 'ACCEPTED' and l.type <> 'TOURNAMENT'
                and (l.white_player_id = :userId or l.black_player_id = :userId)
                and (g.status in (:statuses) or (g.id is null and l.updated_at >= :since))
          )
      """,
  )
  fun existsLiveRecordableSeat(userId: Long, statuses: Collection<String>, since: Date): Boolean
  ```

A player holds a Full seat when any one of these is true:
- **(a)** A WAIT recordable board they created, posted or challenged with, still waits: `existsByCreatorIdAndRecordableAndStatus(userId, true, WAIT)`.
- **(b)** A Full search or a Full match offer of theirs stands:
  - `store.seekOfUser(userId)?.criteria?.recordable == true`, or
  - `store.pairingOfUser(userId)?.seekOf(userId)?.criteria?.recordable == true`.
- **(c)** `liveSeats.seatedAtLiveRecordableBoard(userId)` is true.

A board whose round has ended holds no seat, with or without a rematch offer standing. `GameStatus.OFFER_REMATCH` is never written: a rematch offer is `Game.rematchOffered = true` on a board that keeps its finished status (`GameService.processRematchOffer`), and that offer never expires, so counting it would lock a player out of Full play for as long as an opponent leaves it standing. What stops a rematch from opening a second Full seat is the check at the rematch itself (Task 5).

How the adapter calls the query:
- `statuses` are the names of the in-progress statuses (`GameStatus.entries.filter { it.isInProgress }`), nothing else.
- `since` is now minus a `GAME_START_WINDOW` of two minutes. The adapter's KDoc explains why: the ready event creates the game only after the accept commits, so a board accepted a moment ago has no game yet. Past two minutes, an ACCEPTED board with no game is an orphan that GR-PRES-15 leaves waiting, and it holds no seat.

`lockFullSeat`'s KDoc covers:
- It is the two-key form, as `TournamentRepository.tryLockArena` uses, because the single-key space belongs to the schema bootstrap.
- It blocks, and it is keyed by the caller's own id, so only one player's own Full requests ever queue on it. A hash collision costs a beat, never a double seat.
- `pg_advisory_xact_lock` returns `void`, which Hibernate cannot map, hence the `count(*)` around it.
- It is not a row lock, so it needs no `*RowLock` fragment and no `GameAggregateWriteBoundaryTest` entry.

The port inverts what would otherwise be a cycle: `game → lobby` exists and `lobby` imports nothing from `game`. Say so in KDoc, as `GameRoomReconciler` does.

- [ ] **Step 1: Write the failing tests**

```kotlin
// FullSeatGuardTest — mocked LobbyRepository and port, MatchmakingStore over FakeRedis (as MatchmakingServiceTest)
@Test fun `a player waiting at a Full board of their own holds a Full seat`()   // existsByCreatorIdAndRecordableAndStatus(7, true, WAIT) true → CodedApiException, statusCode CONFLICT, code FULL_TABLE_HELD
@Test fun `a player searching for a Full game holds a Full seat`()               // store.saveSeek(seek(userId = 7, recordable = true)) → refused
@Test fun `a player offered a Full pairing holds a Full seat`()                  // store.savePairing(pairing with 7, recordable) → refused
@Test fun `a player seated at a live Full board holds a Full seat`()             // port true → refused
@Test fun `an Off board, an Off search and an Off game hold nothing`()           // recordable = false throughout, port false → no throw
@Test fun `the claim takes the player's own lock`()                              // claim(7) → verify(lobbyRepository).lockFullSeat(7)
// LiveRecordableSeatRepositoryTest : PostgresRepositoryTest — through LiveRecordableSeatAdapter(games); fixture as GamePlayerGamesRepositoryTest.board, plus recordable, type, lobby status ACCEPTED
@Test fun `a recorded game being played holds its two seats`()                   // PROGRESS → true for white and for black
@Test fun `a recorded game that has ended holds nothing, even with a rematch offered`() // RESIGN, rematchOffered = true → false
@Test fun `an unrecorded game holds nothing`()                                   // recordable = false, PROGRESS → false
@Test fun `a recorded arena board holds nothing`()                               // TOURNAMENT, PROGRESS → false
@Test fun `a board accepted a moment ago holds its seats before its game exists`() // ACCEPTED lobby, no games row → true
@Test fun `an accepted board whose game never came holds nothing after two minutes`() // as above, updated_at set 10 min back by a native update → false
```

- [ ] **Step 2: Run them and expect FAIL**

Run: `./gradlew test --tests 'com.playchess2earn.chess.lobby.FullSeatGuardTest' --tests 'com.playchess2earn.chess.game.LiveRecordableSeatRepositoryTest'`

- [ ] **Step 3: Implement the pieces above.**

- [ ] **Step 4: Run them and expect PASS**, then `./gradlew test --tests '*ModularityTests*'` and expect PASS.

- [ ] **Step 5: Commit the RED test first, then the change:**
  - `test(lobby): a player must count as holding a Full seat while a Full board of theirs waits, while a Full search or offer of theirs stands, and while they sit at a Full game that is being played or about to start — an Off table, an ended board or an arena board must count for nothing (EG-639)`
  - `feat(lobby): the server can tell whether a player already holds a Full seat and can take a per-player claim that queues a player's own Full requests behind each other, with FULL_TABLE_HELD as the code a refusal will carry (EG-639)`

### Task 3: A lobby create or accept declares its seat, and a second Full seat is refused

**Files:**
- Modify: `src/main/kotlin/com/playchess2earn/chess/lobby/dto/LobbyGameCreateDto.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/lobby/LobbyController.kt:75-80`
- Modify: `src/main/kotlin/com/playchess2earn/chess/lobby/LobbyRepository.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/lobby/LobbyService.kt` (constructor; `createGame` :226; `acceptGame` :309; `createMatchmakingPairing` :463; new `requireFullSeatFree`)
- Modify: the ten hand-built `LobbyService(` calls in `src/test/kotlin/com/playchess2earn/chess/lobby/` (`LobbyAcceptRaceTest`, `LobbyCommissionTest`, `LobbyOnlineFlagsTest`, `LobbyPairLimitTest`, `LobbyServiceGeoTest`, `LobbyServiceLockTest`, `LobbyServiceMayStakeTest`, `LobbyServiceResponsibleTest`, `LobbyServiceRowLockTest`, `LobbyServiceServiceAccountTest`; all use named arguments): add `seatCapture = mock(SeatCaptureService::class.java), fullSeats = mock(FullSeatGuard::class.java)`
- Modify: `docs/game-rules.md` (the Presence table, after GR-PRES-16)
- Test: `src/test/kotlin/com/playchess2earn/chess/lobby/LobbyServiceCaptureTest.kt`, `src/test/kotlin/com/playchess2earn/chess/lobby/LobbyFullTableRaceTest.kt`

**Interfaces:**
- Consumes: `SeatCaptureService.declare` (Task 1); `FullSeatGuard.requireNoneHeld` and `FullSeatGuard.claim` (Task 2).
- Produces:
  ```kotlin
  // LobbyGameCreateDto
  @param:JsonProperty("screenCapable") val screenCapable: Boolean? = null,
  // LobbyController
  @PutMapping("/{id}/accept")
  fun acceptGame(authentication: Authentication, @PathVariable id: String, @RequestParam(required = false) screenCapable: Boolean?): LobbyGameDto
  // LobbyService constructor gains seatCapture: SeatCaptureService and fullSeats: FullSeatGuard, before `self`
  fun acceptGame(user: User, id: String, screenCapable: Boolean? = null): LobbyGameDto
  fun createMatchmakingPairing(/* the eight existing parameters */, whiteScreenCapable: Boolean? = null, blackScreenCapable: Boolean? = null): LobbyGame
  /** GR-PRES-18 for [user]: asks, takes their claim and asks again. Needs the caller's transaction; Task 5's rematch is its other caller. */
  @Transactional(propagation = Propagation.MANDATORY)
  fun requireFullSeatFree(user: User)
  // LobbyRepository
  /** The board's Full flag, read without a lock: it never changes after the create. Null when there is no board. */
  @Query("select l.recordable from LobbyGame l where l.id = :id")
  fun findRecordableById(id: String): Boolean?
  ```

`requireFullSeatFree(user)` is the three calls in order: `fullSeats.requireNoneHeld(uid)`, `fullSeats.claim(uid)`, `fullSeats.requireNoneHeld(uid)`. A user with no id (the transient principal `requireUnlocked` tolerates) skips it.

The order inside each method:
- **`createGame`:** after every existing refusal (the duplicate-challenge check and the pair allowance included), and only when `createDto.recordable`: `requireFullSeatFree(user)`. Then `saveAndFlush`, then `seatCapture.declare(saved, uid, createDto.screenCapable)`, and only after that `moneyService.reserve`.
- **`acceptGame`:** right after `requireUnlocked`, if `lobbyRepository.findRecordableById(id) == true`, call `requireFullSeatFree(user)`. This happens before `findByIdForUpdate`. A null or false answer (no board, or a mocked repository) falls through to the locked read, which keeps every existing accept test's stubs working. After `saveAndFlush`, call `seatCapture.declare(saved, uid, screenCapable)`.
- **`createMatchmakingPairing`:** after `saveAndFlush`, declare both seats. It takes no claim: the search took the claim (Task 4), and the pairing is the same seat.
- `NotificationService.accept` keeps calling `acceptGame(user, id)`. The bell sends no declaration, so the seat is stored as undeclared and still meets the rule.

The GR-PRES-18 row, with Frontend `—` (the front's copy names its own test in plans 3–4; Task 5 widens the sentence to the rematch):

| GR-PRES-18 | A player holds at most one Full seat outside tournaments: a Full board they posted or challenged with that still waits, a Full matchmaking search or offer, or a Full game they sit at that is being played or about to start. A second Full create, accept or search is refused with 409 FULL_TABLE_HELD before any money moves, and of two at the same moment exactly one goes through. Off tables are not limited. | LobbyFullTableRaceTest#of two Full creates by one player at the same moment, one posts and the other is refused before any money moves | — |

- [ ] **Step 1: Write the failing tests**

```kotlin
// LobbyServiceCaptureTest — mocks, built like LobbyServiceRowLockTest
@Test fun `a Full create stores the creator's declaration`()                    // createGame(creator, dto(recordable = true, screenCapable = true)) → verify(seatCapture).declare(saved, 7L, true)
@Test fun `a Full accept stores the joiner's declaration`()                     // findRecordableById true; acceptGame(acceptor, "g1", screenCapable = false) → declare(saved, 8L, false)
@Test fun `a matchmaking pairing stores both players' declarations`()           // createMatchmakingPairing(.., whiteScreenCapable = true, blackScreenCapable = null) → declare(lobby, white.id, true) and declare(lobby, black.id, null)
@Test fun `a Full create by a player who holds a Full seat is refused before any money moves`() // requireNoneHeld throws → verifyNoInteractions(moneyService); never saveAndFlush; never claim
@Test fun `a Full accept by a player who holds a Full seat is refused before the board is locked`() // findRecordableById true, requireNoneHeld throws → never findByIdForUpdate; no money
@Test fun `a Full seat is asked for again under the claim, before the board is written`() // inOrder(fullSeats, lobbyRepository): requireNoneHeld, claim, requireNoneHeld, saveAndFlush
@Test fun `an accept that declares nothing still meets the Full-seat rule`()    // acceptGame(acceptor, "g1") on a Full board → requireNoneHeld and claim called; declare(saved, 8L, null)
@Test fun `an Off create or accept never asks the Full-seat guard`()             // verifyNoInteractions(fullSeats)
// LobbyFullTableRaceTest : PostgresRepositoryTest, @Transactional(propagation = NOT_SUPPORTED), built like LobbyAcceptRaceTest — real LobbyRepository,
// real FullSeatGuard(lobbies, MatchmakingStore(FakeRedis().template), LiveRecordableSeatPort { false }), each create in its own TransactionTemplate on its own thread
@Test
@GameRule("GR-PRES-18")
fun `of two Full creates by one player at the same moment, one posts and the other is refused before any money moves`()
// the first create is held inside moneyService.reserve (doAnswer + latch) until
// `select count(*) from pg_locks where locktype = 'advisory' and not granted` reads 1, then released;
// one WAIT board exists for the creator; the rival threw CodedApiException with code FULL_TABLE_HELD and status 409;
// reserve was called exactly once
```

- [ ] **Step 2: Run them and expect FAIL**

Run: `./gradlew test --tests 'com.playchess2earn.chess.lobby.LobbyServiceCaptureTest' --tests 'com.playchess2earn.chess.lobby.LobbyFullTableRaceTest' --tests 'com.playchess2earn.chess.GameRulesContractTest'`

- [ ] **Step 3: Implement it as ordered above**, update the ten test constructions, and add the GR-PRES-18 row.

- [ ] **Step 4: Run every lobby test and the contract, and expect PASS:** `./gradlew test --tests 'com.playchess2earn.chess.lobby.*' --tests 'com.playchess2earn.chess.notification.*' --tests '*GameRulesContractTest*'`

- [ ] **Step 5: Commit the RED test first, then the change:**
  - `test(lobby): a Full create or accept must store its player's declaration, and a player who already holds a Full seat must be refused a second one with FULL_TABLE_HELD before the board is locked or any money moves — of two Full creates at once, exactly one posts (EG-639)`
  - `feat(lobby): a Full create or accept now records which sources its player declared, and a player who already holds a Full seat is refused another with 409 FULL_TABLE_HELD — answered before any lock and asked again under the player's own claim, so two creates at once post one board (GR-PRES-18) (EG-639)`

### Task 4: A matchmaking search declares its seat, pairs Full with Full, and is refused a second Full seat

**Files:**
- Modify: `src/main/kotlin/com/playchess2earn/chess/lobby/dto/MatchmakingDto.kt` (`MatchmakingSearchDto`)
- Modify: `src/main/kotlin/com/playchess2earn/chess/lobby/MatchmakingRecords.kt` (`MatchmakingCriteria`)
- Modify: `src/main/kotlin/com/playchess2earn/chess/lobby/MatchmakingService.kt` (constructor; `startSearch` :86-154; `toCriteria`/`toDto` :536-556)
- Modify: `src/main/kotlin/com/playchess2earn/chess/lobby/MatchmakingSettlement.kt:51-61`
- Test: `src/test/kotlin/com/playchess2earn/chess/lobby/MatchmakingServiceTest.kt` (its hand-built `MatchmakingService` gains `fullSeats = mock(FullSeatGuard::class.java)`), `src/test/kotlin/com/playchess2earn/chess/lobby/MatchmakingSettlementTest.kt`, `src/test/kotlin/com/playchess2earn/chess/RedisMapperRoundtripTest.kt`

**Interfaces:**
- Consumes: `FullSeatGuard` (Task 2); `LobbyService.createMatchmakingPairing(.., whiteScreenCapable, blackScreenCapable)` (Task 3).
- Produces: `MatchmakingSearchDto.screenCapable: Boolean? = null` (`@param:JsonProperty("screenCapable")`), `MatchmakingCriteria.screenCapable: Boolean? = null`. The `MatchmakingService` constructor gains `fullSeats: FullSeatGuard`.

The order inside `startSearch`, which becomes `@Transactional`:
1. The existing checks, then `userId`, then the two idempotent returns (:107-108).
2. When `search.recordable`: `fullSeats.requireNoneHeld(userId)`, then `fullSeats.claim(userId)`.
3. The two idempotent returns again. A double click that waited on the claim gets back the search the first click started.
4. `fullSeats.requireNoneHeld(userId)` again.
5. The money check, then the queue.

The transaction exists only so the claim has something to be held by: it ends once the seek is in Redis and the method returns. The pushes the method publishes already wait for a commit (`AfterCommitListener`, `fallbackExecution = true`), so nothing a player sees changes. The claim is a database lock taken before the queue's Redisson pool lock, and no path takes them the other way round.

The pool key already carries `recordable` (`MatchmakingCriteria.pool`), so Full meets only Full (contract item 4). This task pins that with a test and does not change it. `screenCapable` stays out of `pool`, as `side` does, so a phone's Full search still meets a desktop's.

A seek round-trips through the redis mapper with `FAIL_ON_UNKNOWN_PROPERTIES` on. `NON_NULL` keeps an undeclared criteria free of the field. That is what lets a replica still running the previous build read every seek the old client causes during the rolling deploy.

- [ ] **Step 1: Write the failing tests**

```kotlin
// MatchmakingServiceTest — fullSeats = mock(FullSeatGuard::class.java)
@Test fun `a Full search by a player who holds a Full seat is refused before they join the queue`() // requireNoneHeld(1) throws FULL_TABLE_HELD → thrown; store.seekOfUser(1) == null
@Test fun `a second identical Full search returns the search already running`()                    // startSearch(alice, full) twice → second phase SEARCHING, no throw; verify(fullSeats, times(1)).claim(1L)
@Test fun `an Off search never asks the Full-seat guard`()                                          // verifyNoInteractions(fullSeats)
@Test fun `a Full seeker never meets an Off one`()                                                   // alice recordable, bob not → both SEARCHING
@Test fun `a seeker who can share a screen meets a Full seeker who cannot`()                        // screenCapable true vs false, both recordable → PROPOSED
@Test fun `the search echoes the declaration it was made with`()                                     // state.criteria?.screenCapable == true
// MatchmakingSettlementTest
@Test fun `a confirmed pairing hands each player's declaration to the lobby`()                      // verify createMatchmakingPairing(.., whiteScreenCapable = true, blackScreenCapable = null)
// RedisMapperRoundtripTest
@Test fun `a seek that declared its screen comes back with it`()                                    // round trip equals, criteria.screenCapable == true
@Test fun `a seek that declared nothing writes no screenCapable`()                                   // the serializer's JSON for the seek doesNotContain "screenCapable"
```

- [ ] **Step 2: Run them and expect FAIL**

Run: `./gradlew test --tests 'com.playchess2earn.chess.lobby.Matchmaking*' --tests 'com.playchess2earn.chess.RedisMapperRoundtripTest'`

- [ ] **Step 3: Implement it as ordered above.** `MatchmakingSettlement.start` passes `pairing.white.criteria.screenCapable` and `pairing.black.criteria.screenCapable`.

- [ ] **Step 4: Run them and expect PASS.**

- [ ] **Step 5: Commit the RED test first, then the change:**
  - `test(lobby): a Full search must be refused to a player who already holds a Full seat while a double click gets the search already running, Full must meet only Full, and each player's screen declaration must reach the game they are paired into (EG-639)`
  - `feat(lobby): a matchmaking search now carries screenCapable into the seat it ends in and is refused with FULL_TABLE_HELD when the player already holds a Full seat, under the same per-player claim as a create or an accept, while Full still pairs only with Full (EG-639)`

### Task 5: A Full rematch opens no second Full seat

A finished board holds no seat (Task 2), so without this a player could sit down at a new Full table and then confirm an old opponent's rematch, and one "Stop sharing" would lapse two games: the spec's reason for the rule.

**Files:**
- Modify: `src/main/kotlin/com/playchess2earn/chess/game/GameService.kt` (`processRematchOffer`: OFFER after `requireRematchAllowance` ~:2802; CONFIRM before `escrowStakes` ~:2845; new private `requireFullSeatsFree`)
- Modify: `docs/game-rules.md` (the GR-PRES-18 sentence)
- Test: `src/test/kotlin/com/playchess2earn/chess/game/GameServiceFullRematchTest.kt` (built like `GameServiceStakedRematchTest`, with `lobbyService` mocked)

**Interfaces:**
- Consumes: `LobbyService.requireFullSeatFree` (Task 3), through the `@Lazy lobbyService` `GameService` already holds, so no constructor of `GameService` changes and none of its 42 hand-built tests does either.
- Produces: `private fun requireFullSeatsFree(game: Game, actor: User, players: List<User>)`.

What it does, only on a recordable board (arena boards are already refused a rematch by `requireNotArena`):
- **OFFER:** the offerer alone, after `requireRematchAllowance`.
- **CONFIRM:** both seats, lowest user id first, after `requireStandingOffer`, `requireFinishedBoard`, `requireNotArena` and the offer-to-self check, and before `escrowStakes`, so no stake moves for a refused round.
- Each player goes through `lobbyService.requireFullSeatFree(player)`. A `CodedApiException` with `FULL_TABLE_HELD` is turned into a `GameException(StompErrorCode.UNABLE_TO_CONFIRM_OFFER, …, game.id, actor.id)`, the shape `refusingStake` uses. The actor's own reads "You already have a Full table — finish or cancel it first". The opponent's reads "Your opponent is at another Full table right now", which says no more about the opponent than `OPPONENT_STAKE_REFUSED` does. The existing code is used deliberately, so the front needs nothing new (see *Global Constraints*).
- The board itself never counts against its players here: its round has ended, so it is outside both (c) branches of Task 2.

The new GR-PRES-18 sentence: "A second Full create, accept, search or rematch is refused — the create, accept or search with 409 FULL_TABLE_HELD — before any money moves, …"; the rest of the row is unchanged.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun `a Full rematch is refused to a player who sits at another Full table, before any stake moves`() // CONFIRM; requireFullSeatFree(confirmer) throws FULL_TABLE_HELD → GameException UNABLE_TO_CONFIRM_OFFER, own message; never moneyService.reserve; never saveGame
@Test fun `a Full rematch is refused when the opponent sits at another Full table, without saying where`()   // throws for the offerer → "Your opponent is at another Full table right now"
@Test fun `a Full rematch asks for both seats, lowest id first, before the stakes are taken`()              // inOrder(lobbyService, moneyService): requireFullSeatFree(low), requireFullSeatFree(high), reserve
@Test fun `a Full rematch offer by a player who sits at another Full table is refused`()                     // OFFER → refused; rematchOffered stays null
@Test fun `an Off rematch never asks`()                                                                        // recordable = false → never requireFullSeatFree
```

- [ ] **Step 2: Run them and expect FAIL**

Run: `./gradlew test --tests 'com.playchess2earn.chess.game.GameServiceFullRematchTest'`

- [ ] **Step 3: Implement it as described**, and widen the GR-PRES-18 sentence.

- [ ] **Step 4: Run them and expect PASS**, then `./gradlew test --tests 'com.playchess2earn.chess.game.*Rematch*' --tests '*GameRulesContractTest*'`.

- [ ] **Step 5: Commit the RED test first, then the change:**
  - `test(game): a Full rematch must not open a round for a player who already sits at another Full table — refused at the offer and at the confirmation, before any stake moves, without telling the other player where they sit (EG-639)`
  - `feat(game): a Full rematch now asks the lobby's Full-seat rule for both players under their own claims before any stake moves, so a finished Full board can no longer reopen as a second Full table (GR-PRES-18) (EG-639)`

### Task 6: CAPTURE_LOST is an ending the database accepts

**Files:**
- Modify: `src/main/kotlin/com/playchess2earn/chess/game/GameConclusionReason.kt`
- Create: `src/main/resources/db/migration/V000__game_conclusion_reason_capture_lost.sql`
- Modify: `src/main/kotlin/com/playchess2earn/chess/game/FrameSequenceGenerator.kt:305-313` (`SEPARATE_TERMINAL_REASONS`)
- Modify: `src/test/resources/db/applied-migration-checksums.txt`, `src/test/kotlin/com/playchess2earn/chess/migration/FreshDatabaseMigrationTest.kt:74`, `src/test/kotlin/com/playchess2earn/chess/migration/MigrateFromEmptyDatabaseRawTest.kt:121,181,192`, `docs/database-bootstrap.md:61,103,106-112`
- Test: `src/test/kotlin/com/playchess2earn/chess/migration/GameEndingCheckMigrationTest.kt`, `src/test/kotlin/com/playchess2earn/chess/game/FrameSequenceGeneratorTest.kt`

**Interfaces:**
- Produces: `GameConclusionReason.CAPTURE_LOST`. Its KDoc reads: a required capture (camera, microphone or screen) stayed down past its lapse in a Full game (GR-PRES-17); it is a forfeit to the opponent, or a void before both sides have moved or with both seats down. The class KDoc's `concludedBy` paragraph also adds CAPTURE_LOST: the round voided against the lapsed player names them, and the both-seats void names nobody.

The migration copies V136's shape exactly:
- It covers both `games` and `game_rounds`.
- It uses `ADD COLUMN IF NOT EXISTS` and the `to_regclass` guards.
- It drops `*_conclusion_reason_check` and adds it back with V136's eleven values plus `'CAPTURE_LOST'`.
- Its header names EG-639 and says why the migration is needed: Hibernate never widens a CHECK it did not create.

- [ ] **Step 1: Write the failing tests**

```kotlin
// GameEndingCheckMigrationTest — the literal, so it fails on V136's CHECK before the enum exists
@Test fun `a game lost to a lapsed capture survives the constraint on both tables`()  // migrateReason(); insertReason("games", "CAPTURE_LOST").isSuccess and the same on "game_rounds"
// FrameSequenceGeneratorTest — modelled on the TIMEOUT_INSUFFICIENT_MATERIAL case
@Test fun `a game lost to a lapsed capture ends on a frame of its own, as a disconnect does`() // FORFEIT, CAPTURE_LOST, two plies → statuses START, START, PROGRESS, FORFEIT; last["cr"] == "CAPTURE_LOST"
```

- [ ] **Step 2: Run them and expect FAIL**

Run: `./gradlew test --tests 'com.playchess2earn.chess.migration.GameEndingCheckMigrationTest' --tests 'com.playchess2earn.chess.game.FrameSequenceGeneratorTest'`

- [ ] **Step 3: Implement**
  - Add the enum value, the migration (renamed to `V<N>`) and the set entry.
  - Point `migrateReason()` at `migrate(from = "<N-1>", to = "<N>")`, and update the KDoc line above it.
  - Append `N=0` to the checksum file, run `AppliedMigrationChecksumsTest`, and copy the real checksum from its failure message.
  - Set `(1..N)` in the two raw tests.
  - In the bootstrap doc, update "V1..V<N> (the latest)" and "Successfully applied <N> migrations", and append "V<N> widens a CHECK" and "`N | N` from V<N>" to the verification lines.

- [ ] **Step 4: Run them and expect PASS**, plus `./gradlew test --tests 'com.playchess2earn.chess.migration.*'`.

- [ ] **Step 5: Commit the RED test first, then the change:**
  - `test(game): a game lost to a lapsed capture must be storable on both games and game_rounds, and must end on a terminal frame of its own (EG-639)`
  - `feat(game): CAPTURE_LOST is an ending — V<N> widens the conclusion-reason CHECK on games and game_rounds to it, and a replayed round that ended so closes on its own terminal frame as a disconnect does (EG-639)`

### Task 7: A lapse is a deadline the table sees

**Files:**
- Create: `src/main/kotlin/com/playchess2earn/chess/game/GameCaptureProperties.kt`
- Create: `src/main/kotlin/com/playchess2earn/chess/game/GameCaptureLapses.kt`
- Create: `src/main/kotlin/com/playchess2earn/chess/game/GameCaptureService.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/game/dto/StompGamePresenceDto.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/game/GamePresenceService.kt` (constructor; `snapshot` :159; new `publishQuietly`)
- Modify: `src/main/kotlin/com/playchess2earn/chess/ChessApplication.kt:61-108` (register `GameCaptureProperties`)
- Modify: `src/main/resources/application.yml` (`game:` block, after `first-move`)
- Test: `src/test/kotlin/com/playchess2earn/chess/game/GameCaptureLapsesTest.kt`, `src/test/kotlin/com/playchess2earn/chess/game/GameCaptureServiceTest.kt`, `src/test/kotlin/com/playchess2earn/chess/game/GamePresenceServiceTest.kt`

**Interfaces:**
- Produces:
  ```kotlin
  @ConfigurationProperties(prefix = "game.capture")
  data class GameCaptureProperties(
      /** From a round's recording start, how long each player has to have every required source live (GR-PRES-17). */
      val startWindow: Duration = Duration.ofSeconds(30),
      /** How long a required source may stay down before the game is lost (GR-PRES-17). */
      val lapse: Duration = Duration.ofSeconds(30),
  )

  @Component
  class GameCaptureLapses(redisTemplate: RedisTemplate<String, Any>) {
      fun arm(gameId: String, side: GameSide, deadline: Long): Boolean  // only when none runs; true when this call armed it
      fun disarm(gameId: String, side: GameSide): Boolean               // true when one ran
      fun deadlines(gameId: String): Map<GameSide, Long>
      fun sweepAgainAt(gameId: String, at: Long)
      fun clear(gameId: String)
      companion object { const val CAPTURE_DEADLINES = "game_capture_deadlines" }
  }

  @Service
  class GameCaptureService(lapses: GameCaptureLapses, presence: GamePresenceService, properties: GameCaptureProperties) {
      /** The monitor's reading of one seat: lapsed arms one lapse (now + lapse), not lapsed stands it down; a frame goes out only on a change. */
      fun observe(gameId: String, side: GameSide, lapsed: Boolean, now: Long = System.currentTimeMillis())
      /** Stands every lapse of [gameId] down: the room cannot be read, or the round is not being recorded. */
      fun standDown(gameId: String)
  }

  // StompGamePresenceDto, new last fields
  /** Epoch ms at which White forfeits for a lapsed capture (GR-PRES-17); null when none runs. */
  @param:JsonProperty("wcd") val whiteCaptureDeadline: Long? = null,
  @param:JsonProperty("bcd") val blackCaptureDeadline: Long? = null,

  // GamePresenceService
  private val captureLapses: GameCaptureLapses = GameCaptureLapses(redisTemplate),  // new last constructor parameter, defaulted as GameService's clockIndex is
  fun publishQuietly(gameId: String)                                                // the existing broadcastQuietly, public
  ```

The Redis layout copies the disconnect window's:
- One hash `game_capture_lapse:{gameId}` maps side → deadline ms. `arm` uses `putIfAbsent` (HSETNX), and the hash has a 6 h TTL.
- The ZSET `game_capture_deadlines` holds the earliest deadline per game. The game's entry is dropped once no lapse runs.

`observe` arms only when `lapsed` and the side has no entry in `presence.offlineDeadlines(gameId)` (the disconnect window governs). In every other case it disarms. It calls `presence.publishQuietly(gameId)` only when `arm` or `disarm` returned true.

`GamePresenceService.clear` is left alone and does **not** clear the lapses. It also runs mid-game: the disconnect sweep calls it for an orphaned disconnect entry (`GameService.kt:483`), and folding the lapses into it would wipe a running capture lapse without a frame. `GameService` clears the lapses itself at every ending and every new round (Task 8).

In yml, write literal `capture:` → `start-window: PT30S`, `lapse: PT30S`. The comment says these are GR-PRES-17's numbers and deliberately not environment knobs.

- [ ] **Step 1: Write the failing tests**

```kotlin
// GameCaptureLapsesTest : RedisTest — GameCaptureLapses(RedisTest.redisTemplate)
@Test fun `a lapse arms once and keeps its first deadline`()               // arm(g, WHITE, 1_000) true; arm(g, WHITE, 2_000) false; deadlines(g) == mapOf(WHITE to 1_000)
@Test fun `the sweep index holds the earlier of two lapses`()              // WHITE 2_000, BLACK 1_000 → score of g in CAPTURE_DEADLINES == 1_000
@Test fun `a lapse stood down leaves the index when it was the last`()     // disarm true; score null; disarm again false
@Test fun `clearing a game drops both lapses and its index entry`()
// GameCaptureServiceTest — mocked lapses and presence
@Test fun `a seat seen lapsed arms a 30 s lapse and tells the table`()     // observe(g, WHITE, true, now = 1_000) → arm(g, WHITE, 31_000); publishQuietly(g)
@Test fun `a seat seen lapsed again sends no frame`()                      // arm false → never publishQuietly
@Test fun `a seat whose capture came back is stood down and the table told`() // disarm true → publishQuietly
@Test fun `a disconnected seat arms no capture lapse`()                    // offlineDeadlines == {WHITE: x} → never arm; disarm(g, WHITE)
@Test fun `standing a game down drops both seats`()
// GamePresenceServiceTest — the builder passes captureLapses = mock
@Test fun `the presence frame carries each side's capture deadline`()      // deadlines {WHITE: 5_000} → whiteCaptureDeadline 5_000, black null; ObjectMapper().writeValueAsString(snapshot) contains "\"wcd\":5000", not "bcd"
@Test fun `dropping a game's disconnect bookkeeping leaves its capture lapses running`() // clear("g1") → verifyNoInteractions(lapses)
```

- [ ] **Step 2: Run them and expect FAIL**

Run: `./gradlew test --tests 'com.playchess2earn.chess.game.GameCapture*' --tests 'com.playchess2earn.chess.game.GamePresenceServiceTest'`

- [ ] **Step 3: Implement the pieces above.**

- [ ] **Step 4: Run them and expect PASS**, plus `./gradlew test --tests 'com.playchess2earn.chess.shared.web.DisconnectWhileBrokerDownTest'`, whose positional construction must still compile thanks to the default (it runs over the real `RedisTest` template, so the default reads a real, empty hash).

- [ ] **Step 5: Commit the RED test first, then the change:**
  - `test(game): a lapsed capture must arm one 30-second deadline per seat that the presence frame carries as wcd or bcd, its return must stand it down, and a disconnected seat must arm none (EG-639)`
  - `feat(game): a lapsed capture is now a deadline the table sees — armed once per seat in Redis beside the disconnect windows and carried on the presence frame as wcd and bcd (EG-639)`

### Task 8: An expired lapse forfeits the game, and every void case holds

**Files:**
- Create: `src/main/kotlin/com/playchess2earn/chess/game/CaptureLookPort.kt` (port, `CaptureBoard`, `Game.captureBoard()`)
- Modify: `src/main/kotlin/com/playchess2earn/chess/game/GameService.kt`:
  - the end of the constructor parameter list;
  - `checkCaptureDeadline`, placed after `checkDisconnectDeadline` (:477-562);
  - `voidForThePlatform`, placed after `voidAgainst` (:667);
  - `clearLastRoundTriggers` (:2019) and `cleanUp` (:2025), which also clear the capture lapses once the change commits;
  - `CAPTURE_CHECK_LOCK`, placed beside `DISCONNECT_CHECK_LOCK` (:3312).
- Modify: `src/main/kotlin/com/playchess2earn/chess/game/GameSchedule.kt` (`captureDeadlineChecker`, after `disconnectDeadlineChecker` :73)
- Modify: `src/main/resources/application.yml` (the master-switch comment at :557-561 gains "no capture forfeit")
- Modify: `src/test/kotlin/com/playchess2earn/chess/ScheduledJobPlacementTest.kt:69-80` (add to `REALTIME`), `src/test/kotlin/com/playchess2earn/chess/ScheduledJobLockWindowTest.kt` (KDoc "nine realtime jobs" → "ten")
- Modify: `docs/game-rules.md` (GR-PRES-17 row), `CLAUDE.md:90` ("same 96" → "same 98"; the front's copy catches up in plans 3–4)
- Test: `src/test/kotlin/com/playchess2earn/chess/game/GameServiceCaptureForfeitTest.kt`, `src/test/kotlin/com/playchess2earn/chess/game/GameServiceRematchTest.kt`, `src/test/kotlin/com/playchess2earn/chess/game/GameScheduleTest.kt`

**Interfaces:**
- Consumes: `GameCaptureLapses`, `GameCaptureProperties`, `GamePresenceService.publishQuietly` (Task 7); `GameConclusionReason.CAPTURE_LOST` (Task 6).
- Produces:
  ```kotlin
  /** One live board as the capture rule reads it: the room (= game id = lobby id), the round being played, who sits where now. */
  data class CaptureBoard(val gameId: String, val roundNumber: Int, val whiteUserId: Long, val blackUserId: Long)

  fun Game.captureBoard(): CaptureBoard?   // from seats; null while a seat is empty

  fun interface CaptureLookPort {
      /**
       * The seats of [board] whose required capture is down right now. Empty
       * inside the start window and for seats nothing is required of; null when
       * the rule cannot be applied at all — the room cannot be read, or the round
       * is not being recorded — which no player is blamed for (GR-PRES-17).
       */
      fun lapsedSides(board: CaptureBoard): Set<GameSide>?

      companion object {
          /** Answers null: what a GameService built by hand sees, so it never forfeits for capture. */
          val UNREADABLE: CaptureLookPort = CaptureLookPort { null }
      }
  }

  // GameService, new last constructor parameters (defaulted; Spring treats a defaulted Kotlin parameter as optional, so
  // the service still starts before Task 9 publishes the CaptureLookPort bean)
  private val captureLapses: GameCaptureLapses = GameCaptureLapses(redisTemplate),
  private val capture: GameCaptureProperties = GameCaptureProperties(),
  private val captureLook: CaptureLookPort = CaptureLookPort.UNREADABLE,

  @Transactional
  fun checkCaptureDeadline(gameId: String)

  // GameSchedule
  @Scheduled(fixedRate = 1000, scheduler = SchedulingConfig.REALTIME_SCHEDULER)
  fun captureDeadlineChecker()   // as disconnectDeadlineChecker, over GameCaptureLapses.CAPTURE_DEADLINES, guarded("capture", …)
  ```

The port KDoc says why it is a port: `livekit → game` exists, and the last look has to come from `livekit`. That is the `GameRoomReconciler` inversion.

`checkCaptureDeadline` works in this order. "Stand down" below means `captureLapses.disarm` (or `clear` for every lapse), then `gamePresenceService.publishQuietly(gameId)`, then `redisTemplate.delete(claim)`.
1. If `antiCheat.enabled` is false: `captureLapses.clear(gameId)` and return.
2. If no lapse runs: `clear` and return. If none is due yet: `sweepAgainAt(gameId, earliest)` and return.
3. Take the claim `"$CAPTURE_CHECK_LOCK::$gameId"` with `TIMER_CLAIM_TTL_SECONDS` and register `releaseUnlessCommitted(claim)`, as the disconnect sweep does.
4. `loadGame`. If the game is no longer in progress: `captureLapses.clear(gameId)` and return. (Not `gamePresenceService.clear`: that is the disconnect bookkeeping, and the lapses are no longer part of it.)
5. If the due side has a disconnect window (`gamePresenceService.offlineDeadlines`): stand that side down.
6. If `maintenanceState.wasDownBetween(Instant.ofEpochMilli(deadline - capture.lapse.toMillis()), now)`: stand that side down.
7. Ask `captureLook.lapsedSides(board)`. If it answers null: stand every lapse down. If the due side is not in the answer: stand that side down.
8. If both sides are armed and both are in the look: call `voidForThePlatform(loaded)`.
9. Else, if `moves.size < 2`: call `settleBeforeFirstMoves(loaded, side, GameConclusionReason.CAPTURE_LOST)`.
10. Else: `copy(currentSide = null, winnerSide = side.negate(), status = FORFEIT, conclusionReason = CAPTURE_LOST)`, then `settleRating`, `cleanUp`, `self.saveGame`, `publishGameState(short)` and `runningGamesService.refreshAfterCommit`. This is `checkDisconnectDeadline`'s tail.

`voidForThePlatform(game)` runs, in order:
1. `lockPlayers(game)`.
2. `cleanUp(game)`.
3. `moneyService.cancelReserve(game.lobby.id)`.
4. `stampRefund(game.copy(status = CANCEL, conclusionReason = CAPTURE_LOST, concludedBy = null), refunded)`.
5. Save, publish and refresh.

It charges no penalty and writes no reputation entry: nobody is blamed for the platform, as in GR-PRES-07.

The lapses end with the round they belong to. `cleanUp` (every ending) and `clearLastRoundTriggers` (every new round) each gain `afterCommit { captureLapses.clear(id) }`, next to the presence clear they already defer. A lapse keyed by side must not survive into a round whose seats are swapped (EG-501), and a rolled-back ending must not lose the lapse that would retry it, which is why both wait for the commit. A hand-built `GameService` test that reaches `cleanUp` now also runs `GameCaptureLapses.clear` on its mocked template: `delete` and `opsForZSet().remove`, the calls `removeTimerDeadlineAfterCommit` already makes there.

The locking story, for the KDoc:
- Steps 1–7 hold no DB lock, and the LiveKit call happens there.
- After them, the users rows are locked first, by `settleRating`, `settleBeforeFirstMoves` or `lockPlayers`. Money moves next, and the save comes last and is version-checked.
- A move that commits in between makes the save fail, and the next tick judges the game again.

The GR-PRES-17 row, with Frontend `—`:

| GR-PRES-17 | In a Full game outside tournaments each player has 30 s from the round's recording start to have every required source live (published and unmuted): camera and microphone, and the screen too when they declared it capable. After that a required source down arms a 30 s lapse that its return clears, and a lapse that runs out loses the game to the opponent (CAPTURE_LOST). Before both sides have moved it voids the round against the lapsed player instead (GR-PRES-11). Both seats lapsed when the first lapse falls due void the round and refund both. No lapse runs while the room cannot be read or the round is not being recorded, and a seat with a disconnect window gives way to it. | GameServiceCaptureForfeitTest#an expired capture lapse once both sides have moved forfeits the game to the opponent | — |

- [ ] **Step 1: Write the failing tests** (built like `GameServiceForfeitTest`, with `captureLapses` mocked, a `CaptureLookPort { … }` stub and `GameCaptureProperties()`)

```kotlin
@Test
@GameRule("GR-PRES-17")
fun `an expired capture lapse once both sides have moved forfeits the game to the opponent`()   // WHITE due, look {WHITE} → saved FORFEIT, winnerSide BLACK, CAPTURE_LOST; ratingService.settle called
@Test fun `a lapse before both sides have moved voids the round against the lapsed player`()    // plies = 1 → CANCEL, CAPTURE_LOST, concludedBy "u1"; cancelReserve("g1"); chargeCancelPenalty(u1, "g1"); recordLeftGame("u1", "g1")
@Test fun `both seats lapsed when the first falls due voids the round and charges nobody`()    // both armed, look both → CANCEL, CAPTURE_LOST, concludedBy null; cancelReserve; never chargeCancelPenalty; never recordLeftGame
@Test fun `a lapse that meets a disconnect window gives way to it`()                           // offlineDeadlines {WHITE} → never saveGame; disarm("g1", WHITE)
@Test fun `a room that cannot be read at the last look forfeits nobody`()                      // look null → never saveGame; lapses cleared
@Test fun `a player whose capture is back by the last look keeps the game`()                   // look emptySet → never saveGame; disarm WHITE
@Test fun `a lapse that ran behind the maintenance wall forfeits nobody`()                     // wasDownBetween true → never saveGame
@Test fun `a late lapse never overwrites a game that already ended`()                          // FINISH → never saveGame; captureLapses.clear("g1"); never gamePresenceService.clear
@Test fun `a lapse not yet due is swept again when it is`()                                    // deadline in the future → sweepAgainAt; claim never taken
@Test fun `with the anti-cheat switch off a lapse forfeits nobody`()                           // AntiCheatProperties(enabled = false) → never saveGame; clear
@Test fun `a game lost to a lapse drops its capture lapses once the end commits`()              // after the forfeit → verify(captureLapses).clear("g1")
// GameServiceRematchTest — its builder passes captureLapses = mock
@Test fun `a new round starts with no capture lapse from the last one`()                        // as `a new round starts with no clock deadline and no grace window from the last one` → verify(captureLapses).clear("g1")
// GameScheduleTest
@Test fun `the capture sweep checks every game whose lapse has run out, and a failure is a WARN line`()
```

- [ ] **Step 2: Run them and expect FAIL**

Run: `./gradlew test --tests 'com.playchess2earn.chess.game.GameServiceCaptureForfeitTest' --tests 'com.playchess2earn.chess.game.GameServiceRematchTest' --tests 'com.playchess2earn.chess.game.GameScheduleTest'`

- [ ] **Step 3: Implement it as ordered above.** Then add the GR-PRES-17 row, the placement-list entry, the KDoc count, the master-switch comment and the count in `CLAUDE.md`.

- [ ] **Step 4: Run them and expect PASS**, then `./gradlew gameRulesTest` and `./gradlew test --tests 'com.playchess2earn.chess.game.*' --tests '*ScheduledJob*' --tests '*ModularityTests*' --tests '*GameAggregateWriteBoundaryTest*' --tests '*TransactionalPublishingTest*'`, and expect PASS. The whole `game` package runs here because every hand-built `GameService` test now passes through the new clear in `cleanUp`.

- [ ] **Step 5: Commit the RED test first, then the change:**
  - `test(game): a required capture down past its 30-second lapse must lose the game to the opponent once both have moved — and must void instead before that or when both seats lapsed, forfeit nobody when the room cannot be read, the capture is back, the player is disconnected, or the wall was up, and leave no lapse behind into the next round (EG-639)`
  - `feat(game): a Full game is now lost by the player whose required capture stays down past its lapse — the realtime sweep settles it as CAPTURE_LOST under the disconnect sweep's claim, takes a last look at the room first, voids instead before the first moves or with both seats down, blames nobody for an unreadable room, a disconnect or the wall, and drops the lapses with every ending and every new round (GR-PRES-17) (EG-639)`

### Task 9: A seat's capture is judged from what the room shows

**Files:**
- Create: `src/main/kotlin/com/playchess2earn/chess/livekit/ParticipantIdentity.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/livekit/LiveKitService.kt` (`createToken` :69-71 uses `playerIdentity`; new `listParticipants`)
- Create: `src/main/kotlin/com/playchess2earn/chess/livekit/CaptureLookAdapter.kt`
- Test: `src/test/kotlin/com/playchess2earn/chess/livekit/LiveKitServiceRoomsTest.kt` (exists; add to it), `src/test/kotlin/com/playchess2earn/chess/livekit/CaptureLookAdapterTest.kt`

**Interfaces:**
- Consumes: `CaptureLookPort` and `CaptureBoard` (Task 8); `GameCaptureProperties` (Task 7); `SeatCaptureService.requiredSources` and `CaptureSource` (Task 1).
- Produces:
  ```kotlin
  internal fun playerIdentity(userId: Long): String   // "player-$userId", the seat identity createToken mints
  internal fun playerIdOf(identity: String): Long?    // null for a spectator's or anything else

  // LiveKitService
  /** [gameId]'s room as LiveKit lists it now, in one attempt: a poll that fails is asked again next tick. LiveKitException(BAD_GATEWAY) on a non-2xx (a room never created or gone) or an IOException. */
  fun listParticipants(gameId: String): List<LivekitModels.ParticipantInfo>

  @Component
  class CaptureLookAdapter(liveKitService: LiveKitService, recordingRepository: GameRecordingRepository, seatCapture: SeatCaptureService, capture: GameCaptureProperties) : CaptureLookPort
  ```

`listParticipants` calls `roomServiceClient.listParticipants(gameId).execute()` once, not through `executeWithRetry`.

`CaptureLookAdapter.lapsedSides(board)` works in this order:
1. Read `recordingRepository.findByGameIdAndRoundNumber(board.gameId, board.roundNumber)`. If its status is not `RECORDING`, or `recordingStartedAt` is null, answer null. That round is not being recorded because its room or egress never came up, and its FAILED or absent recording row is the flag the case panel reads through plan 1's endpoint.
2. If now is before `recordingStartedAt + capture.startWindow`, answer `emptySet()` without calling LiveKit.
3. Call `liveKitService.listParticipants(board.gameId)`. A `LiveKitException` answers null.
4. For each side:
   - `required = seatCapture.requiredSources(board.gameId, userId)`.
   - `live` = the sources of the participant whose identity is `playerIdentity(userId)`, from tracks with `!muted`. Map CAMERA → CAMERA, MICROPHONE → MICROPHONE and SCREEN_SHARE → SCREEN_SHARE, and ignore every other source (SCREEN_SHARE_AUDIO included).
   - The side is lapsed when `!live.containsAll(required)`.

`livekit → lobby` is a new module edge (`SeatCaptureService`). `lobby` imports nothing from `livekit`, so it closes no cycle; `ModularityTests` confirms it.

- [ ] **Step 1: Write the failing tests**

```kotlin
// LiveKitServiceRoomsTest — roomServiceClient.listParticipants returns a mocked Call
@Test fun `a room's participants come back from one call`()
@Test fun `a room LiveKit does not know cannot be read`()                 // Response.error(404, …) → LiveKitException; execute() called once
@Test fun `a network failure is not retried`()                            // execute() throws IOException → LiveKitException; called once
// CaptureLookAdapterTest — mocked LiveKitService, recording repo, SeatCaptureService; participants built with LivekitModels builders
@Test fun `a seat missing its declared screen is lapsed`()                // required {CAMERA, MICROPHONE, SCREEN_SHARE}, player-7 publishes camera + mic → {WHITE}
@Test fun `a published but muted microphone counts as missing`()          // mic TrackInfo muted = true → {WHITE}
@Test fun `a seat with every required source live is not lapsed`()       // → emptySet()
@Test fun `a seat nothing is required of is never lapsed`()               // requiredSources emptySet, nothing published → emptySet()
@Test fun `nothing is lapsed inside the start window`()                   // recordingStartedAt = now - 10 s → emptySet(); listParticipants never called
@Test fun `a round that is not being recorded cannot be judged`()         // status FAILED, and no row → null
@Test fun `a room LiveKit cannot list cannot be judged`()                 // listParticipants throws LiveKitException → null
@Test fun `a spectator's tracks never stand in for a player's`()          // spectator-abc publishes everything, player-7 nothing → {WHITE}
```

- [ ] **Step 2: Run them and expect FAIL**

Run: `./gradlew test --tests 'com.playchess2earn.chess.livekit.LiveKitServiceRoomsTest' --tests 'com.playchess2earn.chess.livekit.CaptureLookAdapterTest'`

- [ ] **Step 3: Implement the pieces above.**

- [ ] **Step 4: Run them and expect PASS**, then `./gradlew test --tests 'com.playchess2earn.chess.livekit.*' --tests '*ModularityTests*'` and expect PASS.

- [ ] **Step 5: Commit the RED test first, then the change:**
  - `test(livekit): a Full seat must count as lapsed when a required source is unpublished or muted after the start window, and a seat must never be judged while the round is not recorded or the room cannot be read (EG-639)`
  - `feat(livekit): the server can now read a Full game's room and say whose required capture is down — published and unmuted from the seat's own player identity, nothing inside the start window, and no answer at all for a round that is not being recorded or a room LiveKit cannot list (EG-639)`

### Task 10: The server watches every live Full game's room

**Files:**
- Create: `src/main/kotlin/com/playchess2earn/chess/livekit/CaptureMonitorService.kt`
- Create: `src/main/kotlin/com/playchess2earn/chess/livekit/CaptureMonitorSchedule.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/game/GameRepository.kt`
- Test: `src/test/kotlin/com/playchess2earn/chess/livekit/CaptureMonitorServiceTest.kt`, `src/test/kotlin/com/playchess2earn/chess/game/CaptureBoardRepositoryTest.kt`

**Interfaces:**
- Consumes: `CaptureLookPort` (Task 8, implemented in Task 9); `GameCaptureService` (Task 7).
- Produces:
  ```kotlin
  // GameRepository — JPQL constructor expressions, as findSeriesScore's
  //   select new com.playchess2earn.chess.game.CaptureBoard(g.id, g.currentRoundNumber, g.lobby.whitePlayer.id, g.lobby.blackPlayer.id)
  //   from Game g where g.lobby.recordable = true and g.lobby.type <> :excluded and g.status in :statuses [and g.id = :id]
  // The lobby's seats are the round's own: a rematch swaps them (Game.seats, EG-501).
  fun findCaptureBoards(statuses: List<GameStatus>, excluded: GameType): List<CaptureBoard>
  fun findCaptureBoard(id: String, statuses: List<GameStatus>, excluded: GameType): CaptureBoard?

  @Service
  class CaptureMonitorService(gameRepository: GameRepository, look: CaptureLookPort, gameCapture: GameCaptureService, antiCheat: AntiCheatProperties) {
      /** One pass over every live Full board outside tournaments (GR-PRES-17). */
      fun pollOnce()
      /** One board: each seat armed or stood down from what the room shows now. */
      fun check(board: CaptureBoard)
      /** The webhook's fast path: [gameId] looked at now, off the request thread. */
      @Async
      fun recheckSoon(gameId: String)
  }

  @Component
  class CaptureMonitorSchedule(monitor: CaptureMonitorService) {
      @Scheduled(fixedDelayString = "\${livekit.capture-poll-rate:PT5S}")
      @SchedulerLock(
          name = "captureMonitor",
          lockAtLeastFor = "#{@lockWindows.atLeast('\${livekit.capture-poll-rate:PT5S}')}",
          lockAtMostFor = "#{@lockWindows.atMost('\${livekit.capture-poll-rate:PT5S}', 'PT1M')}",
      )
      fun poll()
  }
  ```

How `CaptureMonitorService` works:
- **Boards:** it reads `findCaptureBoards(GameStatus.entries.filter { it.isInProgress }, GameType.TOURNAMENT)`.
- **`check`:** if the look answers null, it calls `gameCapture.standDown(gameId)`. Otherwise it calls `gameCapture.observe(gameId, side, side in lapsed)` for both sides.
- **`pollOnce`:** it puts one try/catch with a WARN around each board, so one board that fails does not stop the pass.
- **Anti-cheat:** every entry point returns at once while `antiCheat.enabled` is false.
- **Scheduling:** the job is on the shared pool, because it waits on the network, so it takes no `scheduler =`. ShedLock makes one replica poll per period, and `ScheduledJobLockWindowTest` holds the window to the period's property (it reads the inline `PT5S` default, so no yml key is needed).
- **`recheckSoon`:** `@Async` reaches the bean through its proxy only from another bean; the webhook controller (Task 11) is that caller.

- [ ] **Step 1: Write the failing tests**

```kotlin
// CaptureMonitorServiceTest — mocks
@Test fun `every live Full board is looked at and each seat reported`()   // look {WHITE} → observe(g1, WHITE, true), observe(g1, BLACK, false)
@Test fun `a board that cannot be judged has every lapse stood down`()    // look null → standDown("g1"); never observe
@Test fun `one board that fails does not stop the pass`()                 // look throws for b1 → b2 still observed
@Test fun `only live Full boards outside tournaments are asked for`()     // verify findCaptureBoards(inProgress, TOURNAMENT)
@Test fun `with the anti-cheat switch off nothing is looked at`()         // verifyNoInteractions(look, gameCapture)
@Test fun `a recheck looks at that one board`()                           // findCaptureBoard("g1", …) → board → observe both sides
@Test fun `a recheck for a board no longer watched does nothing`()        // null → verifyNoInteractions(look)
// CaptureBoardRepositoryTest : PostgresRepositoryTest — fixture as GamePlayerGamesRepositoryTest
@Test fun `only live Full boards outside tournaments are watched, with the seats of the round being played`() // PUBLIC and CHALLENGE in; Off, TOURNAMENT, FINISH out; ids and round match
@Test fun `one board is found by its id while it is watched`()
```

- [ ] **Step 2: Run them and expect FAIL**

Run: `./gradlew test --tests 'com.playchess2earn.chess.livekit.CaptureMonitorServiceTest' --tests 'com.playchess2earn.chess.game.CaptureBoardRepositoryTest'`

- [ ] **Step 3: Implement the pieces above.**

- [ ] **Step 4: Run them and expect PASS**, then `./gradlew test --tests '*ScheduledJob*' --tests '*ModularityTests*'` and expect PASS.

- [ ] **Step 5: Commit the RED test first, then the change:**
  - `test(livekit): every live Full board outside tournaments must be looked at every pass, each seat armed or stood down from what its room shows, and one board that fails must not stop the others (EG-639)`
  - `feat(livekit): the server now watches every live Full game's room — every five seconds, on one replica, it arms or stands down each seat's lapse from what is published and unmuted (EG-639)`

### Task 11: Track webhooks are the fast path, and CameraPresence says what is true

**Files:**
- Modify: `src/main/kotlin/com/playchess2earn/chess/livekit/LiveKitWebhookController.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/livekit/CameraPresence.kt:15-29,49`
- Modify: `src/main/kotlin/com/playchess2earn/chess/livekit/CameraPresenceService.kt:9-27`
- Test: `src/test/kotlin/com/playchess2earn/chess/livekit/LiveKitWebhookControllerTest.kt` (new)

**Interfaces:**
- Consumes: `CaptureMonitorService.recheckSoon` (Task 10) and `playerIdOf` (Task 9).
- Produces: the controller constructor gains `captureMonitor: CaptureMonitorService`.

How the controller changes:
- **`track_published`:** camera presence as today. In addition, when the track is CAMERA, MICROPHONE or SCREEN_SHARE, the room name is present and `playerIdOf(identity) != null`, it calls `captureMonitor.recheckSoon(gameId)`, wrapped in try/catch, so the webhook still answers 2xx at once.
- **`track_unpublished`:** `markDark` for a camera, plus the same recheck.
- **`track_muted`:** the branch is removed. LiveKit sends no mute webhooks, so the poll is what sees a mute. Say that in the KDoc on the `when`.

The comment corrections:
- **`CameraPresence.identity`:** the identity is `player-{userId}` (`LiveKitService.createToken`), not the nickname.
- **Class KDoc:** the record stays a record, feeding a report and a moderator. Enforcement belongs to the capture monitor (GR-PRES-17): a required source down past its 30 s lapse loses the game. That is the product owner's decision, made knowing that a dropped connection and a covered camera look identical from here.
- **`CameraPresenceService` KDoc:** the identity sentence is corrected the same way.

- [ ] **Step 1: Write the failing tests** (mocked `WebhookReceiver` returning `LivekitWebhook.WebhookEvent` built with the protobuf builders)

```kotlin
@Test fun `a player's screen share going away is looked at at once`()   // track_unpublished, SCREEN_SHARE, player-7, room g1 → recheckSoon("g1"); 200
@Test fun `a player's microphone appearing is looked at at once`()      // track_published, MICROPHONE → recheckSoon("g1")
@Test fun `a spectator's track is not a capture event`()                 // identity spectator-abc → never recheckSoon
@Test fun `a camera track still feeds camera presence`()                 // track_published CAMERA, recording round 1 → markPublished("g1", 1, "player-7")
@Test fun `a recheck that throws still answers 200`()                    // recheckSoon throws → 200, so LiveKit does not retry
```

- [ ] **Step 2: Run them and expect FAIL** (the constructor has no monitor yet)

Run: `./gradlew test --tests 'com.playchess2earn.chess.livekit.LiveKitWebhookControllerTest' --tests 'com.playchess2earn.chess.livekit.CameraPresenceServiceTest'`

- [ ] **Step 3: Implement it as described.**

- [ ] **Step 4: Run them and expect PASS.**

- [ ] **Step 5: Commit the RED test first, then the change:**
  - `test(livekit): a player's camera, microphone or screen appearing or going away must have the room looked at at once, while a spectator's track must not (EG-639)`
  - `feat(livekit): a track a player publishes or unpublishes now has the room looked at at once instead of at the next poll, the track_muted branch LiveKit never sends is gone, and CameraPresence says what is true — the identity is player-{userId}, and a capture that stays down now loses the game by the owner's decision (EG-639)`

### Task 12: Each player decides whether spectators may see them

**Files:**
- Modify: `src/main/kotlin/com/playchess2earn/chess/settings/UserSettings.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/settings/dto/UserSettingsDto.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/settings/UserSettingsService.kt` (`toDto`, `toEntity`)
- Create: `src/main/resources/db/migration/V000__user_settings_show_to_spectators.sql`
- Modify: the checksum file, both raw tests' ranges and the bootstrap doc, as in Task 6 Step 3
- Test: `src/test/kotlin/com/playchess2earn/chess/settings/UserSettingsServiceTest.kt` (new), `src/test/kotlin/com/playchess2earn/chess/migration/UserSettingsSpectatorsMigrationTest.kt` (new)

**Interfaces:**
- Produces: `UserSettings.showToSpectators: Boolean = false` (`@Column(name = "show_to_spectators", nullable = false)`), `UserSettingsDto.showToSpectators: Boolean = false` (`@param:JsonProperty("showToSpectators")`). KDoc: one switch covers the player's camera, microphone and screen together. The publishing client enforces it with LiveKit track subscription permissions. It never affects the opponent or the recording.

The migration:
- It is guarded by `to_regclass('public.user_settings') IS NULL → RETURN`.
- It runs `ALTER TABLE user_settings ADD COLUMN IF NOT EXISTS show_to_spectators BOOLEAN NOT NULL DEFAULT FALSE`.

It is needed because `ddl-auto` cannot add a NOT NULL column to a table that already has rows, which is the V41 precedent, and because `FreshDatabaseMigrationTest` refuses a column only Hibernate would add.

`recordCameraDefault` and `recordScreenDefault` stay in the entity, the DTO, the repository and onboarding until Task 13, each with a comment saying why. The client in production parses settings with `json['recordCameraDefault'] as bool` (`user_settings_model.g.dart:66-67`), and the primary `ObjectMapper` (`JacksonMapper.mapper`, a bare `jacksonObjectMapper()`) refuses unknown fields. Removing either field before the front ships would therefore break the client's settings screen and its autosave. Both are already defaulted to false on `UserSettingsDto` and on `OnboardingCompleteRequest`, so the new front can stop sending them before Task 13 without a 400.

- [ ] **Step 1: Write the failing tests**

```kotlin
// UserSettingsServiceTest — mocked repository and UserService
@Test fun `a new player is hidden from spectators`()                            // no row → getForCurrentUser(..).showToSpectators == false
@Test fun `a player who lets spectators see them is stored so`()               // update(dto(showToSpectators = true)) → saved entity true; returned dto true
@Test fun `a settings body that does not know the switch keeps it off`()       // jacksonObjectMapper().readValue<UserSettingsDto>(json without the key).showToSpectators == false
// UserSettingsSpectatorsMigrationTest — raw container, baselineVersion(N-1).target(N), as GameEndingCheckMigrationTest
@Test fun `every existing player starts hidden from spectators`()              // stub user_settings(id, user_id) with one row → column false, NOT NULL, default false; an insert without it succeeds
```

- [ ] **Step 2: Run them and expect FAIL**

Run: `./gradlew test --tests 'com.playchess2earn.chess.settings.*' --tests 'com.playchess2earn.chess.migration.UserSettingsSpectatorsMigrationTest'`

- [ ] **Step 3: Implement it**, including the migration chores (number, checksum, ranges, doc).

- [ ] **Step 4: Run them and expect PASS**, plus `./gradlew test --tests 'com.playchess2earn.chess.migration.*' --tests 'com.playchess2earn.chess.TextLimitsTest'`.

- [ ] **Step 5: Commit the RED test first, then the change:**
  - `test(settings): a player must be hidden from spectators until they choose otherwise, existing players included (EG-639)`
  - `feat(settings): showToSpectators is stored per player, off by default and for everyone already registered, while the two record-by-default fields stay on the wire until the client that stops reading them is deployed (EG-639)`

### Task 13 (only after the front is deployed): the two record-by-default settings are gone, and undeclared seats are enforced

Do not start this task until plans 3–4 are in production.

**Files:**
- Modify: `src/main/kotlin/com/playchess2earn/chess/settings/UserSettings.kt`, `src/main/kotlin/com/playchess2earn/chess/settings/dto/UserSettingsDto.kt`, `src/main/kotlin/com/playchess2earn/chess/settings/UserSettingsService.kt` (drop `updateRecordingDefaults` and the mapper lines), `src/main/kotlin/com/playchess2earn/chess/settings/UserSettingsRepository.kt` (drop `updateRecordingDefaults`, and reword the KDoc of `withdrawFromView`, which points at it)
- Modify: `src/main/kotlin/com/playchess2earn/chess/onboarding/dto/OnboardingDtos.kt:89-96`, `src/main/kotlin/com/playchess2earn/chess/onboarding/OnboardingService.kt:76`
- Test: `src/test/kotlin/com/playchess2earn/chess/settings/UserSettingsServiceTest.kt`, `src/test/kotlin/com/playchess2earn/chess/onboarding/OnboardingServiceCompleteTest.kt`

The change:
- Remove `recordCameraDefault` and `recordScreenDefault` from the entity, the DTO and both mappers.
- Remove `recordCamera` and `recordScreen` from `OnboardingCompleteRequest`, and remove the `updateRecordingDefaults` call.
- Add `@JsonIgnoreProperties(ignoreUnknown = true)` to `UserSettingsDto` and `OnboardingCompleteRequest`. A tab opened before the deploy still autosaves the old fields.
- Keep the columns. V41's `DEFAULT FALSE` keeps inserts working, and `ddl-auto` never drops a column. `FreshDatabaseMigrationTest` does not flag a column the entity no longer maps.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun `a settings body from a tab opened before the deploy is still accepted`()   // JSON with recordCameraDefault and recordScreenDefault → reads, no exception
@Test fun `the settings answer no longer carries the old fields`()                     // ObjectMapper().writeValueAsString(dto) contains neither name
// OnboardingServiceCompleteTest: completing onboarding writes no recording defaults (UserSettingsService untouched)
```

- [ ] **Step 2: Run them and expect FAIL.** Then **Step 3: Implement the removal.** Then **Step 4: Run them and expect PASS**: `./gradlew test --tests 'com.playchess2earn.chess.settings.*' --tests 'com.playchess2earn.chess.onboarding.*' --tests 'com.playchess2earn.chess.migration.FreshDatabaseMigrationTest'`.

- [ ] **Step 5: Commit the RED test first, then the change:**
  - `test(settings): a settings body from a tab opened before the deploy must still be accepted with the two old record-by-default fields, and the answer must no longer carry them (EG-639)`
  - `refactor(settings): recordCameraDefault and recordScreenDefault are gone from the settings and onboarding contract now that no deployed client reads them, and a stale tab that still sends them is not refused (EG-639)`

- [ ] **Step 6: Turn on enforcement for undeclared seats.** Set `LOBBY_RECORDING_ENFORCE_UNDECLARED=true` in the host's `.env`, restart `pc2e`, and record the date in EG-639.

---

**Deploy order** (state it in EG-639):

1. **Plan 1 first.** It must be in production before anything here.
2. **This plan's Tasks 1–12 next**, in one push, back-first. All three migrations ride along: the `seat_capture_consent` table, the CAPTURE_LOST CHECK widening and `show_to_spectators`.
   - The client in production sends no `screenCapable`, so no seat is ever declared. With `LOBBY_RECORDING_ENFORCE_UNDECLARED` unset, no lapse arms for that client, and nobody can be forfeited for a source their client cannot publish. So no `wcd`/`bcd` and no `CAPTURE_LOST` ever reach that client.
   - FULL_TABLE_HELD applies from this deploy on. The current form makes every staked game Full, so until the front ships a player holds one staked table at a time: one posted board, one search or one game in play, and a Full rematch is refused while they sit at another Full table.
3. **The front (plans 3–4)** next.
4. **Task 13** after that, pushed and deployed only once the front is in production.
5. **`LOBBY_RECORDING_ENFORCE_UNDECLARED=true`** on the host last, after step 3, with a restart.
