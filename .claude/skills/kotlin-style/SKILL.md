---
name: kotlin-style
description: Formatting and structure rules for generated Kotlin code in this project. Apply whenever writing or editing .kt files — parameter lists (two or more parameters go one per line with a trailing comma, and a constructor always wraps), expression bodies and call chains, imports with no wildcards and java/kotlin last, 140-column code against 80-column prose, blank-line discipline, settled class-name suffixes and SCREAMING_SNAKE companion constants, the annotation positions bean validation and Jackson actually require (@Valid @RequestBody, @field:, @param:), the unused-return-value checker that compiles main with errors, entity/refusal/logging idioms, backticked test names with @GameRule, and the module-boundary shapes the ArchUnit suite enforces.
---

# Kotlin Style — Shape and Idiom

Apply these to **every** `.kt` file you write or edit in this project.

Rules 1–6 are the shape `ktlint --format` produces at code style
`ktlint_official` with no configuration. The Gradle build declares **no**
formatter and the other developer may have no ktlint binary at all, so write
this shape **by hand** — it is the only thing keeping two machines' diffs
comparable. Rules 7–15 are what a formatter cannot see; most of them are rules
because getting them wrong has already cost this project a bug.

## Rules

### 1. Two or more parameters: one per line, trailing comma

A function with **two or more** parameters wraps, one per line, with a trailing
comma. One parameter stays on the signature line.

```kotlin
// BAD
private fun counter(kind: String, outcome: String): Counter = counters.getValue(kind to outcome)

// GOOD
private fun counter(
    kind: String,
    outcome: String,
): Counter = counters.getValue(kind to outcome)

// GOOD — one parameter, no wrap
fun parse(body: String): ClientErrorBatchDto? = mapper.read(body)
```

A **constructor parameter list always wraps**, even for a single parameter —
classes, `data class` DTOs, `@Entity` classes, Spring components alike:

```kotlin
// BAD
class ClientErrorRetentionSchedule(private val service: ClientErrorService) {

// GOOD
class ClientErrorRetentionSchedule(
    private val service: ClientErrorService,
) {
```

A wrapped argument list at a call site takes the trailing comma too
(3889 wrapped lists in the repo carry one; 163 do not).

### 2. Expression bodies and call chains

A single-line expression body stays after `=`. A **multiline** one starts on the
next line, indented — never hanging off the `=`.

```kotlin
// BAD
fun parse(body: String): ClientErrorBatchDto? = runCatching { mapper.readValue(body, Dto::class.java) }.getOrNull()?.takeIf { validator.validate(it).isEmpty() }

// GOOD
fun parse(body: String): ClientErrorBatchDto? =
    runCatching { mapper.readValue(body, ClientErrorBatchDto::class.java) }
        .getOrNull()
        ?.takeIf { validator.validate(it).isEmpty() }
```

A chain that does not fit on one line puts the **receiver alone** on its own
line and every `.call` on its own line after it:

```kotlin
// GOOD
private val desyncs: Counter =
    Counter
        .builder(DESYNC_METER)
        .description("Client boards found out of step with the server's frame")
        .register(registry)
```

The same for a `when` used as an expression body: `=` then the `when` on the
next line.

### 3. Imports: no wildcards, java and kotlin last

One block, alphabetical, then `java.*`, then `javax.*`, then `kotlin.*`. Exactly
one blank line after the block. Note `jakarta.*` sorts inside the **main** block
— only `java`/`javax`/`kotlin` move to the end.

```kotlin
// BAD
import java.util.*
import jakarta.persistence.*
import org.springframework.stereotype.Service


@Service

// GOOD
import jakarta.persistence.Column
import jakarta.persistence.Entity
import org.springframework.stereotype.Service
import java.util.Date

@Service
```

**No wildcard imports.** The 60 files that still have one (`java.util.*`,
`jakarta.persistence.*`, `org.springframework.web.bind.annotation.*`) are
IntelliJ's auto-collapse threshold, not a decision: do not add more, and expand
the ones in a file you are substantially rewriting.

Re-sort the whole block whenever you add or remove an import — do not append.

### 4. 140 columns for code, 80 for prose

Code wraps at **140**. KDoc and `//` comments wrap at **80** — that is the
measured p90 of every comment line in the repo, and this codebase comments
heavily, so letting prose run to the code width is immediately visible.

### 5. Blank lines

- Exactly **one** blank line between declarations; **never two**, anywhere.
- **None inside a parameter or argument list** — not even between entity columns
  that each carry their own KDoc. The oldest entities separate their columns;
  the newest (`ClientError`) does not, and that is the direction.
- Every file ends with a newline.

```kotlin
// BAD
class SponsorCampaign(
    @Column(nullable = false, length = 120)
    val name: String,

    /** The service fee held alongside it. */
    @Column(name = "fee_amount", nullable = false, precision = 19, scale = 2)
    val feeAmount: BigDecimal = BigDecimal.ZERO,
) : AbstractEntity()

// GOOD
class SponsorCampaign(
    @Column(nullable = false, length = 120)
    val name: String,
    /** The service fee held alongside it. */
    @Column(name = "fee_amount", nullable = false, precision = 19, scale = 2)
    val feeAmount: BigDecimal = BigDecimal.ZERO,
) : AbstractEntity()
```

### 6. `when`: do not mix braced and unbraced arms

All arms take a block or none do. When the arms are blocks, separate them with a
blank line.

```kotlin
// BAD
when (x) {
    1 -> "one"
    2 -> { "two" }
    else -> "many"
}

// GOOD
when (x) {
    1 -> "one"
    2 -> "two"
    else -> "many"
}
```

### 7. Names

- A file holding **one** class is named after it. A file may hold a group of
  closely related declarations (`PuzzleDtos.kt`, `SponsorFakes.kt`,
  `ClientError.kt` + its `copy` extension); then name it for the group.
- The suffixes are settled, and a reader uses them to know what a class is:
  `…Service`, `…Controller`, `…Repository`, `…Mapper`, `…Properties`
  (`@ConfigurationProperties`), `…Config`, `…Listener`, `…Schedule` (a class
  whose only job is `@Scheduled`), `…Port` / `…Adapter`, `…RowLock` with its
  `…RowLockImpl`, `…Dto` / `…Dtos`, `…Guard`, `…Filter`, `…Provider`.
  DTOs live in the module's `dto` sub-package; everything else sits flat in
  `com.playchess2earn.chess.<module>`.
- `const val` is **SCREAMING_SNAKE**, always (442 of 442), and lives in a
  `companion object` — `private companion object` when nothing outside the class
  reads it.

```kotlin
// BAD
class ClientErrorController(...) {
    val maxUserAgent = 255
}

// GOOD
class ClientErrorController(...) {
    private companion object {
        /** The column is `VARCHAR(255)` — see the entity on why the width is spelled out. */
        const val MAX_USER_AGENT = 255
    }
}
```

### 8. Annotation position decides whether validation runs at all

Wrong placement **compiles cleanly and silently validates nothing**. This is how
`LobbyCommissionDto`'s `@DecimalMin("0.01")` — added to stop a negative boost
paying the caller — never ran.

- `@Valid` must be in **parameter** position: `@Valid @RequestBody dto: T`.
  Written as `@RequestBody dto: @Valid T` it becomes a type-use annotation that
  Spring's `MethodParameter.getParameterAnnotations()` never sees.
- Constraints must be **`@field:`**. In type position *or* as `@param:`,
  Hibernate Validator reports **zero** violations.
- Jackson wire names are the other way round: **`@param:JsonProperty`** (858 of
  858 in the repo).

```kotlin
// BAD
data class ClientErrorBatchDto(
    @JsonProperty("reports")
    val reports: List<ClientErrorReportDto>,
    val buildId: @Size(max = 64) String? = null,
)

fun report(@RequestBody body: @Valid ClientErrorBatchDto) { }

// GOOD
data class ClientErrorBatchDto(
    @param:JsonProperty("reports")
    @field:Size(max = 20, message = "length")
    @field:Valid
    val reports: List<ClientErrorReportDto>,
    @param:JsonProperty("buildId")
    @field:Size(max = 64, message = "length")
    val buildId: String? = null,
)

fun report(
    @Valid @RequestBody body: ClientErrorBatchDto,
) { }
```

A new validated DTO gets a unit test that runs
`Validation.buildDefaultValidatorFactory().validator.validate(dto)` directly —
there is no MockMvc here, so nothing else catches a wrong position. Settle a
doubtful case with
`javap -v <class> | grep -A6 RuntimeVisibleParameterAnnotations`.

### 9. Never drop a computed value

`compileKotlin` runs Kotlin's unused-return-value checker in `full` mode with
`RETURN_VALUE_NOT_USED` and `RETURN_VALUE_NOT_USED_COERCION` promoted to
**errors** (see the block in `build.gradle.kts`). `compileTestKotlin` is not
under it. Resolve a new "Unused return value of 'x'" in this order:

1. `@IgnorableReturnValue` (in `kotlin`, no import) on the **callee**, only when
   the result is inherently a by-product: the rows-affected `Int` of a
   Kotlin-declared repository method, a `@CachePut` payload.
2. `val _ = call()` at the **call site** when the result matters to other
   callers — `MoneyService.cancelReserve`, `SponsorGuard.require`, every
   `UserService` command that returns a `User`. Never annotate those: a later
   write has to chain on that `User`, which is exactly how one bug was lost.
3. Rewrite when the underscore reads wrong — an elvis used as a guard in
   statement position becomes `if (x == null) return` / `throw`.

Never annotate anything in `Game.kt`, `incrementScoreForWinner`, `settleRating`
or `saveGame`.

```kotlin
// BAD — the copy is computed and thrown away; the series score was lost this way
game.also { incrementScoreForWinner(it, side) }

// GOOD
val updated = incrementScoreForWinner(game, side)
```

Verify with `./gradlew compileKotlin --offline` (~30 s), then `./gradlew --stop`.
A test that implements an interface **by delegation** (`object : Repo by fake`)
is not always recompiled after that interface gains a method — an
`AbstractMethodError` at run time means `./gradlew compileTestKotlin --rerun`,
not a debugging session.

### 10. Entities: plain `class`, explicit columns, hand-written `copy`

An `@Entity` is a plain `class`, never a `data class` (69 of 70): `val`
throughout, `id: Long? = null`, `@Enumerated(EnumType.STRING)` on every enum
column, snake_case `@Column(name = …)`, and **every string width spelled out** —
`ddl-auto=update` rewrites a column to whatever the entity says, so an unsized
`String` quietly narrows a migration's `TEXT` to `varchar(255)`. A `copy` is
written by hand as an extension beneath the class, carrying the fields a caller
may not change as `this.x`.

```kotlin
// GOOD
@Entity
@Table(name = "client_errors")
class ClientError(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    /** One of the whitelisted kinds, or `OTHER` for anything the client invents. */
    @Column(nullable = false, length = 32)
    val kind: String,
    @Column(nullable = false, columnDefinition = "TEXT")
    val message: String,
) : AbstractEntity()

fun ClientError.copy(
    kind: String = this.kind,
    message: String = this.message,
    createdAt: Date? = this.createdAt,
): ClientError =
    ClientError(
        id = this.id,
        kind = kind,
        message = message,
    ).apply {
        this.createdAt = createdAt
    }
```

A row read for a decision that another request may be writing is read through
the module's `…RowLock.findByIdForUpdate` — locked first, read after.

### 11. Refusing a request

`throw ApiException(HttpStatus.X, "…")`, the message a plain human sentence with
**no trailing full stop** (`"Complaint not found"`, `"Bet cannot be negative"`,
`"Only the creator can boost this game"`). When the client has to **branch** on
the reason rather than display it, throw `CodedApiException` and add an
`ApiErrorCode` entry with a KDoc saying when it is sent — two refusals sharing a
status are two different screens.

```kotlin
// BAD
throw IllegalStateException("no campaign $id")

// GOOD
throw ApiException(HttpStatus.NOT_FOUND, "No such campaign")
throw CodedApiException(HttpStatus.FORBIDDEN, ApiErrorCode.ACCOUNT_DISABLED, "This account has been closed")
```

### 12. Logging

One idiom, 106 files deep: a property named **`log`**, from
`LoggerFactory.getLogger(Foo::class.java)` — in the `companion object` when the
class already has one (next to its constants), otherwise a class property.
Always `{}` placeholders, never string interpolation: 189 call sites use `{}`
and 2 do not.

```kotlin
// BAD
private val logger = LoggerFactory.getLogger(this::class.java)
logger.warn("batch of ${batch.size} from $key dropped")

// GOOD
private val log = LoggerFactory.getLogger(ClientErrorService::class.java)
log.warn("Client error batch of {} from {} dropped: over budget", batch.size, key)
```

Any client-supplied string on a log line goes through the one-line/truncate
helper first — a newline in a field is otherwise a forged log line.

### 13. Nullability: guards before `!!`

Reach for `?: throw` (142 sites), `?: return` (339) and `?.let` (312) before
`!!`. `!!` is for an id the database has just assigned (`saved.id!!`), not for
convincing the compiler.

```kotlin
// BAD
val campaign = campaignRepository.findById(id).orElse(null)!!

// GOOD
val campaign =
    campaignRepository.findByIdForUpdate(id)
        ?: throw ApiException(HttpStatus.NOT_FOUND, "No such campaign")
```

Production classes take their collaborators through the **constructor** —
`lateinit var` appears exactly once in `src/main`. (In tests, `lateinit var` plus
`@BeforeEach` is the norm.)

### 14. Tests: a backticked sentence saying what must be true

- `<Subject>Test.kt` next to the subject's package; a test about one behaviour
  across several classes is named for the behaviour
  (`MissionClaimCloseRaceTest`, `TournamentLeaveCancelRaceTest`).
- Method names are **backticked sentences** — 3670 of them. Present tense,
  lowercase start, stating the behaviour, not `should…` and not `testX`. The
  camelCase names that remain are the oldest files only.
- AssertJ (`assertThat`, `assertThatThrownBy`) and Mockito BDD
  (`given(...).willReturn(...)`, `verify`), plus hand-written fakes collected in
  `<Module>Fakes.kt` as `FakeXRepository`.
- A test that pins a rule of `docs/game-rules.md` carries `@GameRule("GR-AREA-nn")`
  beside `@Test`; `GameRulesContractTest` fails the build if the document and the
  annotation drift apart.

```kotlin
// BAD
@Test
fun testClaimTwice() { }

// GOOD
@Test
fun `a second claim of the same mission pays nothing`() { }

@Test
@GameRule("GR-CLOCK-09")
fun `a flag against a side with no mating material is a draw`() { }
```

### 15. Module boundaries

- Reach another module only through its root package. Invert a cycle with a
  `XPort` **interface in the module that needs the call** and an `XAdapter` in
  the module that provides it (`complaint/TribunalPort.kt` ←
  `tribunal`; `tournament/SponsorPort.kt` ← `sponsor/SponsorTournamentAdapter.kt`).
- `@ApplicationModuleListener` already implies `REQUIRES_NEW`. Adding
  `@Transactional` to it stops the application context from starting;
  `ModuleListenerAnnotationTest` fails the build first.

These are enforced by ArchUnit/Modulith tests, not by any formatter —
`ModularityTests`, `GameAggregateWriteBoundaryTest`, `StompPushBoundaryTest`,
`ModuleListenerAnnotationTest`, `NoSecondLevelCacheTest`,
`PuzzleTransactionBoundaryTest`, `ScheduledJobPlacementTest`,
`ScheduledJobLockWindowTest`, `RepositoryIdOrderTest`. If a change touches wiring,
expect one of them to speak.

## Combined example

```kotlin
@Service
class MissionService(
    private val missionRepository: SponsorMissionRepository,
    private val claimRepository: SponsorMissionClaimRepository,
    private val guard: SponsorGuard,
) {
    @Transactional
    fun claim(
        slug: String,
        missionId: Long,
        userId: Long,
        period: LocalDate,
    ): MissionClaimDto {
        val _ = guard.require(slug, userId, SponsorCapability.VIEW)

        val mission =
            missionRepository.findByIdForUpdate(missionId)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "No such mission")

        if (mission.status != SponsorMissionStatus.LIVE) {
            throw CodedApiException(HttpStatus.CONFLICT, ApiErrorCode.SPONSOR_CAMPAIGN_NOT_LIVE, "This campaign is not live")
        }

        val claim =
            claimRepository.findByMissionIdAndUserIdAndPeriod(missionId, userId, period)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "Nothing to collect")

        log.info("Mission {} paid {} to {}", missionId, claim.reward, userId)

        return claim.toDto()
    }

    private companion object {
        private val log = LoggerFactory.getLogger(MissionService::class.java)
    }
}
```

## Notes

- `ktlint --format` at code style `ktlint_official` (its default, no config file
  needed) produces rules 1–6 exactly. If you have the binary, run it **on the
  file you touched and nothing else**: only part of the repo is formatted, and a
  wider run would bury your change under hundreds of unrelated lines. Run it from
  inside `src/` — from the repo root ktlint walks `data/` and dies on the
  Postgres cluster's permissions.
- Apply the rules to the lines you touch. Do not reformat regions of a file you
  did not change unless asked.
- Never produce two consecutive blank lines.
- These rules describe the *minimum*; existing code that already groups more
  generously in the same spirit is fine.
