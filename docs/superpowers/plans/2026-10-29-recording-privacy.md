# Recording Privacy Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Game recordings stop being readable by anyone with a game id: only the panel of an open tribunal case about the game and administrators may open one, recordings are deleted 30 days after they end unless a case still needs them, and the staked-must-record rule ships switched off.

**Architecture:** A `RecordingReviewPort` in `livekit`, implemented by a `RecordingReviewAdapter` in `tribunal` (the `PayoutHoldPort` pattern), answers the two questions the recording side cannot: "does this viewer sit on an open panel about this game" and "which of these games are held by a case". The read endpoints go through a `RecordingAccess` check; a ShedLocked `RecordingRetentionSchedule` deletes expired objects by prefix and stamps the row. Plan 1 of 4 for EG-639; the next plan (capture enforcement) builds on nothing here but ships after it.

**Tech Stack:** Kotlin 2.3 / Spring Boot 3.5 / Spring Modulith, AWS SDK v2 `S3Client`, ShedLock, JUnit 5 + Mockito + AssertJ.

**Spec:** `playchess2earn-front/docs/superpowers/specs/2026-10-29-fair-play-capture-design.md` — sections *Privacy gaps found on the way*, *Privacy prerequisites (back, ship first)*, *Decisions* 1.

## Global Constraints

- Read `.claude/skills/kotlin-style/SKILL.md` before the first `.kt` edit.
- Who may open a recording: an `ADMIN`, or a reviewer with a `TribunalVote` row on an `OPEN` case whose `gameId` is the game and whose `roundNumber` is that round or null. Appeals are cases too (`appealOfCaseId != null`) and carry the game and round. A resolved case opens nothing.
- Retention: 30 days after `recordingEndedAt` (or `createdAt` when it never ended). A game is held while any case about it is `OPEN` or `ESCALATED`, or `RESOLVED` and still appealable (`TribunalAppealPolicy.blockReason(case, now) == null`).
- `GET /game/{gameId}/recording/token` stays `permitAll` — spectators connect with it.
- Egress object layout is `recordings/{gameId}/round-{n}/{time}.mp4` (`LiveKitService.kt:229`).
- Every task: RED `test(scope): … must …` commit, then the `fix`/`feat` that greens it. Subjects end with `(EG-639)`. No `Co-Authored-By`. Stage by explicit path. `./gradlew test` green before the push.

## Review Focus

1. A moderator who sat on a case that has since resolved asks again → 403, not the video (pinned in Task 4).
2. A chat or collusion case has a null `gameId` → never matches any recording, never holds one (pinned in Task 3).
3. An S3 delete that fails for one recording → that row stays unpurged and the sweep moves on to the next; it is retried next run (pinned in Task 5).
4. A recording stuck in `RECORDING`/`FINALIZING` with no `s3Key` and no `recordingEndedAt` → still purged by prefix from its `createdAt` (pinned in Task 5).
5. The MinIO route on prod keeps an anonymous-download bucket from before this change → Task 1 closes it on the next `minio-init` run, but an already-initialised bucket keeps its policy until that one-shot runs again; the deploy note in Task 1 says so.

---

### Task 1: The recordings bucket is not anonymously readable

**Files:**
- Modify: `docker-compose.yml:576-588` (`minio-init`)

The `minio-init` one-shot runs `mc anonymous set download local/pc2e-recordings`, and `docker-compose.prod.yml:287-289` overrides only its profile and image, so the MinIO route in production inherits it. The client reads recordings only through presigned URLs (`RecordingService.presignGet`), which need no anonymous policy.

- [ ] **Step 1: Replace the policy line**

`mc anonymous set download local/pc2e-recordings` → `mc anonymous set none local/pc2e-recordings`, and the comment above the service says why: recordings carry players' cameras (and soon screens) and are served only through short-lived presigned URLs.

- [ ] **Step 2: Verify the rendered prod config**

Run: `docker compose -f docker-compose.yml -f docker-compose.prod.yml --profile minio config minio-init | grep 'anonymous set'`
Expected: `mc anonymous set none local/pc2e-recordings`

- [ ] **Step 3: Commit**

```bash
git add docker-compose.yml
git commit -m "fix(livekit): the recordings bucket no longer grants anonymous downloads — minio-init sets the policy to none, so a recording is reachable only through the presigned URL the server hands out, in production's MinIO route as well as in dev (EG-639)"
```

Deploy note for the ticket: an existing MinIO volume keeps its old policy until `minio-init` runs again — `docker compose --profile minio up minio-init` once on the host.

### Task 2: The staked-must-record rule ships switched off

**Files:**
- Modify: `src/main/kotlin/com/playchess2earn/chess/lobby/RecordingPolicy.kt` (`RecordingProperties.enforceForStakes` default)
- Modify: `src/main/resources/application.yml:721` (`${LOBBY_RECORDING_ENFORCE:true}` → `:false`), the comment block above it
- Modify: `.env.example:326`
- Test: `src/test/kotlin/com/playchess2earn/chess/lobby/RecordingPolicyTest.kt`

**Interfaces:** none new. `RecordingPolicy` and its seven tests stay; they construct `RecordingProperties` explicitly.

- [ ] **Step 1: Write the failing test**

```kotlin
@Test
fun `by default a staked game may be played unrecorded`() {
    val policy = RecordingPolicy(RecordingProperties(), AntiCheatProperties(enabled = true))

    assertThatCode { policy.requireRecordingFor(BigDecimal("10"), isRecordable = false) }
        .doesNotThrowAnyException()
}
```

(Construct `AntiCheatProperties` the way the file's existing tests do.)

- [ ] **Step 2: Run it — expect FAIL** (`ApiException: Games played for a stake must be recorded`)

Run: `./gradlew test --tests 'com.playchess2earn.chess.lobby.RecordingPolicyTest'`

- [ ] **Step 3: Flip the defaults**

`enforceForStakes: Boolean = false`; yml default `false`; the yml comment says the rule is off by the owner's decision (EG-639) and is turned back on with `LOBBY_RECORDING_ENFORCE=true`, optionally above `LOBBY_RECORDING_MIN_STAKE`; `.env.example` shows `#LOBBY_RECORDING_ENFORCE=true` as the way back.

- [ ] **Step 4: Run it — expect PASS**, plus `AntiCheatKillSwitchTest` (it sets its own properties; it must stay green).

- [ ] **Step 5: Commit** the RED test first, then the change: `test(lobby): a staked game must be creatable unrecorded under the shipped defaults (EG-639)`, `feat(lobby): a staked game may be played unrecorded again — the rule that refused it ships switched off and comes back with LOBBY_RECORDING_ENFORCE=true, so the creator chooses Off or Full at any stake (EG-639)`.

### Task 3: The tribunal answers who may see and what must be kept

**Files:**
- Create: `src/main/kotlin/com/playchess2earn/chess/livekit/RecordingReviewPort.kt`
- Create: `src/main/kotlin/com/playchess2earn/chess/tribunal/RecordingReviewAdapter.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/tribunal/TribunalCaseRepository.kt`
- Test: `src/test/kotlin/com/playchess2earn/chess/tribunal/RecordingReviewAdapterTest.kt`

**Interfaces:**
- Produces:
  ```kotlin
  // livekit
  interface RecordingReviewPort {
      fun sitsOnOpenPanel(nickname: String, gameId: String, roundNumber: Int): Boolean
      fun heldGameIds(gameIds: Collection<String>, now: Date): Set<String>
  }
  // tribunal
  @Component
  class RecordingReviewAdapter(
      cases: TribunalCaseRepository,
      votes: TribunalVoteRepository,
      appealPolicy: TribunalAppealPolicy,
  ) : RecordingReviewPort
  // TribunalCaseRepository
  fun findAllByGameIdAndStatus(gameId: String, status: CaseStatus): List<TribunalCase>
  fun findAllByGameIdIn(gameIds: Collection<String>): List<TribunalCase>
  ```

The edge is `tribunal → livekit`; neither module points at the other today, so no cycle. KDoc on the port says why it is a port (the `PayoutHoldPort` note) and that one bean implements it.

- [ ] **Step 1: Write the failing tests** (mocked repositories and `TribunalAppealPolicy`, as `PayoutHoldAdapterTest` does)

```kotlin
@Test fun `a reviewer on an open case about the game may see its round`()            // vote row present, case OPEN, roundNumber 2 → sitsOnOpenPanel(nick, g, 2) == true
@Test fun `a whole-game case opens every round to its panel`()                        // case.roundNumber == null → true for round 3
@Test fun `a case about another round opens nothing`()                                // case round 1, asked round 2 → false
@Test fun `a moderator not on the panel may not see`()                                // no vote row → false
@Test fun `an open appeal opens the video to the appeal's panel`()                   // appealOfCaseId = 7, OPEN, vote row → true
@Test fun `an open or escalated case holds its game`()                                // heldGameIds(["g1","g2"]) == setOf("g1") for OPEN on g1, and for ESCALATED
@Test fun `a resolved case holds its game while it can still be appealed`()           // RESOLVED, blockReason == null → held; blockReason == WINDOW_CLOSED → not held
@Test fun `a case with no game holds nothing`()                                       // gameId null rows are never returned by findAllByGameIdIn; result empty
```

- [ ] **Step 2: Run — expect FAIL** (classes do not exist)

Run: `./gradlew test --tests 'com.playchess2earn.chess.tribunal.RecordingReviewAdapterTest'`

- [ ] **Step 3: Implement** the two derived queries and the adapter. `sitsOnOpenPanel`: OPEN cases about the game whose `roundNumber` is null or equal, any with `votes.findByCaseIdAndReviewerNickname(case.id!!, nickname) != null`. `heldGameIds`: one `findAllByGameIdIn`, keep a case's `gameId` when status is OPEN or ESCALATED, or RESOLVED with `appealPolicy.blockReason(case, now) == null`.

- [ ] **Step 4: Run — expect PASS**, then `./gradlew test --tests '*ModularityTests*'` — expect PASS (no cycle).

- [ ] **Step 5: Commit** RED then green: `test(tribunal): a recording must open only to the panel of an open case about its game and round, and a case must hold its game's recordings while it is open or still appealable (EG-639)`, `feat(tribunal): the tribunal tells the recording side who sits on an open panel about a game and which games a case still holds (EG-639)`.

### Task 4: The recording endpoints answer the panel and admins only

**Files:**
- Create: `src/main/kotlin/com/playchess2earn/chess/livekit/RecordingAccess.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/livekit/RecordingController.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/livekit/RecordingService.kt:195-203`
- Modify: `src/main/kotlin/com/playchess2earn/chess/shared/security/WebSecurityConfig.kt:117-118`
- Test: `src/test/kotlin/com/playchess2earn/chess/livekit/RecordingAccessTest.kt`, `src/test/kotlin/com/playchess2earn/chess/shared/security/WebSecurityConfigTest.kt`

**Interfaces:**
- Consumes: `RecordingReviewPort.sitsOnOpenPanel` (Task 3).
- Produces:
  ```kotlin
  @Component
  class RecordingAccess(private val review: RecordingReviewPort) {
      /** Throws LiveKitException(FORBIDDEN, "Recordings are open only to the panel reviewing this game") unless allowed. */
      fun requireMayView(viewer: UserPrincipal, gameId: String, roundNumber: Int)
  }
  // RecordingService
  fun getRecordingForGame(gameId: String, viewer: UserPrincipal): RecordingDto?
  fun getRecordingForRound(gameId: String, roundNumber: Int, viewer: UserPrincipal): RecordingDto?
  ```

The check runs before the row is read, so a refused caller learns nothing about whether a recording exists. The controller takes `authentication: Authentication` and passes `authentication.principal as UserPrincipal`.

- [ ] **Step 1: Write the failing tests**

```kotlin
// RecordingAccessTest — RecordingAccess with a mocked port
@Test fun `an admin may open any recording`()                         // roles {USER, ADMIN}, port never asked
@Test fun `a reviewer on the open panel may open it`()                // port.sitsOnOpenPanel(nick, "g1", 2) == true → no throw
@Test fun `a moderator off the panel is refused`()                    // MODERATOR, port false → LiveKitException with status FORBIDDEN
@Test fun `a player of the game is refused`()                         // USER who played g1, port false → FORBIDDEN
@Test fun `a panelist of a case that has resolved is refused`()       // port false (resolved cases open nothing) → FORBIDDEN
// RecordingService — through RecordingServiceTransactionTest's construction
@Test fun `a refused viewer is not told whether a recording exists`() // access throws → repo.findByGameIdAndRoundNumber never called
// WebSecurityConfigTest.signedInRoutes(), two rows
Arguments.of("GET", "/game/g1/recording"),
Arguments.of("GET", "/game/g1/rounds/2/recording"),
```

- [ ] **Step 2: Run — expect FAIL**

Run: `./gradlew test --tests 'com.playchess2earn.chess.livekit.RecordingAccessTest' --tests 'com.playchess2earn.chess.livekit.RecordingServiceTransactionTest' --tests 'com.playchess2earn.chess.shared.security.WebSecurityConfigTest'`
Expected: RecordingAccess unresolved; the two signed-in rows return 404 instead of 401.

- [ ] **Step 3: Implement** — the two `authorize(..., permitAll)` lines become `authenticated` (the token line stays `permitAll`, with a comment that it is the only open one and why); `RecordingAccess`; service and controller signatures as above; `RecordingService` gains the `recordingAccess` constructor parameter (update `RecordingServiceTransactionTest`'s construction).

- [ ] **Step 4: Run — expect PASS**

- [ ] **Step 5: Commit** RED then green: `test(livekit): a game's recording must open only to an admin or to the panel of an open case about it, and never to a signed-out visitor (EG-639)`, `fix(livekit): a game's recording is no longer handed to anyone who knows the game id — the endpoints need a signed-in admin or a reviewer seated on an open case about that game and round, and a refused caller is not told whether a recording exists (EG-639)`.

### Task 5: Recordings expire 30 days after they end unless a case holds them

**Files:**
- Modify: `src/main/kotlin/com/playchess2earn/chess/livekit/GameRecording.kt` (field `purgedAt`, repository query, `recordingPrefix`)
- Modify: `src/main/kotlin/com/playchess2earn/chess/livekit/LiveKitService.kt:229` (use `recordingPrefix`)
- Modify: `src/main/kotlin/com/playchess2earn/chess/livekit/LiveKitProperties.kt`
- Create: `src/main/kotlin/com/playchess2earn/chess/livekit/RecordingStorage.kt`
- Create: `src/main/kotlin/com/playchess2earn/chess/livekit/RecordingRetentionService.kt`
- Create: `src/main/kotlin/com/playchess2earn/chess/livekit/RecordingRetentionSchedule.kt`
- Test: `src/test/kotlin/com/playchess2earn/chess/livekit/RecordingRetentionServiceTest.kt`, `src/test/kotlin/com/playchess2earn/chess/livekit/RecordingStorageTest.kt`

**Interfaces:**
- Consumes: `RecordingReviewPort.heldGameIds` (Task 3).
- Produces:
  ```kotlin
  fun recordingPrefix(gameId: String, roundNumber: Int): String = "recordings/$gameId/round-$roundNumber/"
  // GameRecording
  @Column(name = "purged_at") var purgedAt: Instant? = null
  // GameRecordingRepository — ended rows by recordingEndedAt, never-ended rows by createdAt, oldest first
  fun findPurgeCandidates(endedBefore: Instant, createdBefore: Date, pageable: Pageable): List<GameRecording>
  // LiveKitProperties
  val recordingRetention: Duration = Duration.ofDays(30)
  @Component class RecordingStorage(s3: S3Client, props: S3Properties) {
      /** Deletes every object under [prefix]; returns how many. */
      fun deletePrefix(prefix: String): Int
  }
  @Service class RecordingRetentionService(repo, review: RecordingReviewPort, storage: RecordingStorage, liveKitProps, transactionManager) {
      /** One pass; returns how many recordings were purged. */
      fun purgeExpired(now: Instant): Int
  }
  @Component class RecordingRetentionSchedule(service: RecordingRetentionService)
  ```

`purgedAt` needs a migration after all — `FreshDatabaseMigrationTest` refuses a column Hibernate would still have to add — so it ships as `V145__game_recording_purged_at.sql` (guarded, `ADD COLUMN IF NOT EXISTS`, nullable `timestamptz`), with its checksum line and the migration counts bumped. A purge deletes by prefix, so a round whose egress never reported a key is cleaned too. Per recording: delete, then in its own transaction set `purgedAt = now`, `s3Key = null`, `location = null`; one try/catch per recording (the `TribunalTimeoutSchedule` shape). `toDto` already returns no URL without an `s3Key`. Batch size 200 per pass.

- [ ] **Step 1: Write the failing tests**

```kotlin
// RecordingRetentionServiceTest — mocked repo, port, storage
@Test fun `a recording that ended more than 30 days ago is deleted and stamped`()   // storage.deletePrefix("recordings/g1/round-1/") called; saved row has purgedAt == now, s3Key == null
@Test fun `a recording held by a case is kept`()                                     // port.heldGameIds returns {"g1"} → deletePrefix never called for g1
@Test fun `a failed delete leaves the row for the next pass and the sweep goes on`() // deletePrefix throws for g1 → g1 not saved; g2 purged; returns 1
@Test fun `the window is the retention setting`()                                    // findPurgeCandidates called with endedBefore == now - 30d
// RecordingStorageTest — mocked S3Client
@Test fun `every object under the prefix is deleted`()                                // listObjectsV2 returns two keys → deleteObjects with both; returns 2
@Test fun `an empty prefix deletes nothing`()                                         // no keys → deleteObjects never called; returns 0
```

- [ ] **Step 2: Run — expect FAIL**

Run: `./gradlew test --tests 'com.playchess2earn.chess.livekit.RecordingRetention*' --tests 'com.playchess2earn.chess.livekit.RecordingStorageTest'`

- [ ] **Step 3: Implement** the pieces above. The schedule: `@Scheduled(fixedDelayString = "\${livekit.recording-retention-sweep-rate:PT1H}")`, `@SchedulerLock(name = "recordingRetention", lockAtLeastFor/lockAtMostFor through @lockWindows as TribunalTimeoutSchedule does, at most PT30M)`, no `scheduler =`. KDoc on the service names the owner's decision (30 days = the auto-detection sweep window; a case holds it through its appeal window) and that the form's note says "kept 30 days".

- [ ] **Step 4: Run — expect PASS**, then `./gradlew test --tests '*ScheduledJobPlacementTest*' --tests '*ModularityTests*'` — expect PASS.

- [ ] **Step 5: Commit** RED then green: `test(livekit): a recording must be deleted 30 days after it ends unless a case about its game still holds it, and one failed delete must not stop the sweep (EG-639)`, `feat(livekit): recordings expire — 30 days after a round's recording ends its objects are deleted by prefix and the row is stamped, unless an open, escalated or still-appealable case about the game holds it (EG-639)`.

### Task 6: Encryption at rest is known, not assumed

No code unless the answer is "MinIO without encryption".

**Answered 2026-10-29 by the owner: production is the self-hosted MinIO route, on Google Cloud.** MinIO itself has no SSE configured (no KMS), but the volume sits on Compute Engine storage, which Google encrypts at rest by default with Google-managed keys. That makes "Encrypted" in the form's note true at rest; the front keeps the word. MinIO SSE with a KMS key is a possible hardening later, not a blocker. It also means Task 1's anonymous-download policy is live in production today — see the deploy note there.

- [x] **Step 1: Ask the owner which route production runs** — `COMPOSE_PROFILES=recordings` (AWS S3) or `recordings,minio` (self-hosted). The prod host is not in this repo.
- [ ] **Step 2a — AWS:** S3 encrypts new objects with SSE-S3 by default; confirm the bucket's default encryption in the console and note it in the ticket. Done.
- [ ] **Step 2b — MinIO:** `mc encrypt info local/pc2e-recordings`. If none, either configure a KMS key on the MinIO service and add `mc encrypt set sse-s3 local/pc2e-recordings` to `minio-init` (commit `fix(livekit): …`), or record in the ticket that the front's note must drop "Encrypted" (plan 3 reads this).

---

**Deploy:** back-first, all of it; nothing in the Flutter client reads the recording endpoints. Run Task 1's `minio-init` once on the MinIO route. State both in EG-639.
