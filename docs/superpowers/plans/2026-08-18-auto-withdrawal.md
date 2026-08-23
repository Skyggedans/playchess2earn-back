# Auto-withdrawal Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let a player store a standing instruction — "file a withdrawal whenever my balance rises above $X" — and have a scheduler act on it through the existing withdrawal pipeline.

**Architecture:** A new `crypto_auto_withdrawals` table holds one row per user. A ShedLock-guarded hourly job walks the enabled rows, computes `available − threshold`, and calls the existing `CryptoWithdrawalService.create()`. No money logic is added or duplicated: the daily limit, the minimum, the fund reservation and the fair-play payout hold are all the ones already in `create()`. The destination address is restricted to addresses the user has already completed a manual withdrawal to.

**Deviation from the spec:** the spec names a separate `CryptoAutoWithdrawalRunner`. This plan folds that one method into `CryptoAutoWithdrawalService` as `runFor(instruction)`. Same boundary, one fewer class: the runner would have held no state and no logic the service does not already own.

**Tech Stack:** Kotlin · Spring Boot · Spring Modulith · JPA/Hibernate · Flyway · ShedLock · JUnit 5 + Mockito + AssertJ + Testcontainers · Flutter · Riverpod · Retrofit · Freezed · auto_mappr · slang

**Spec:** `docs/superpowers/specs/2026-08-18-auto-withdrawal-design.md`

## Global Constraints

- Backend repo: `/home/skyggedans/Work/playchess2earn-back`. Frontend repo: `/home/skyggedans/Work/playchess2earn`. Every frontend path below is relative to the frontend repo.
- Migrations are the next free numbers: **V71** (table) and **V72** (notification CHECK). Do not renumber.
- Adding a `NotificationType` value REQUIRES widening `notifications_type_check` in the same change, recreated with the full current value set. Hibernate does not widen it; without the migration the notification silently fails to persist.
- Auto-withdrawal **files a request**. `crypto.withdrawal.auto-approve-threshold-usd` defaults to `0`, so every request still waits for an admin. All user-facing copy says "request", never "sent".
- The destination must be a `(network, token, toAddress)` triple that already appears in a `COMPLETED` withdrawal for that user.
- The filed amount is `availableAmount − thresholdUsd`. If that is below `CryptoWithdrawalService.minAmountUsd(config)`, file nothing.
- Threshold floor: `thresholdUsd >= CryptoWithdrawalService.minAmountUsd(config)`.
- No "last run at" column. `create()` reserves funds (available → pending), so the next tick reads a balance already under the threshold. The ledger is the idempotency key.
- Backend service tests are plain JUnit 5 with Mockito mocks and AssertJ — no Spring context. Migration tests use raw JDBC against a `PostgreSQLContainer("postgres:18-alpine")`.
- **Mockito matchers against non-nullable Kotlin parameters must be wrapped in `nn(...)`.** `any()`, `eq()` and `captor.capture()` all return `null`, and Kotlin inserts a call-site null-check that throws before the stub is even recorded. The codebase's established workaround — `private fun <T> nn(value: T?): T = value as T`, present in 59 test files — is declared in `CryptoAutoWithdrawalServiceTest` from Task 2 onward, so later tasks in that file just use it: `nn(any())`, `nn(any(Foo::class.java))`, `nn(eq(user))`, `nn(captor.capture())`.
- Frontend: run the `dart-style` skill before writing any `.dart` file. Regenerate translations with `dart run slang`, codegen with `dart run build_runner build --delete-conflicting-outputs`.
- Commit at the end of every task — the execution loop diffs task ranges, so a task that does not commit cannot be reviewed. Stage ONLY the paths that task's commit step names: both repos carry unrelated uncommitted work that is not yours to commit.
- Work on the current branch of each repo (`main` in the backend, `master` in the frontend). This project is trunk-based; do not create feature branches.

---

### Task 1: Persistence — entity, repository, migration

**Files:**
- Create: `src/main/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawal.kt`
- Create: `src/main/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalRepository.kt`
- Create: `src/main/resources/db/migration/V71__crypto_auto_withdrawals.sql`
- Test: `src/test/kotlin/com/playchess2earn/chess/migration/CryptoAutoWithdrawalMigrationTest.kt`

**Interfaces:**
- Consumes: `AbstractEntity` (supplies `createdAt`/`updatedAt`), `User`, `CryptoNetwork`, `CryptoToken`.
- Produces: `CryptoAutoWithdrawal(id, user, enabled, thresholdUsd, network, token, toAddress)`; `CryptoAutoWithdrawalRepository.findByUserId(userId: Long): CryptoAutoWithdrawal?` and `.findAllByEnabledTrue(): List<CryptoAutoWithdrawal>`.

- [ ] **Step 1: Write the failing migration test**

```kotlin
package com.playchess2earn.chess.migration

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.Connection
import java.sql.DriverManager

/**
 * V71, run against a real Postgres.
 *
 * The unique constraint on user_id is the reason this exists: it is what makes
 * "this user's standing instruction" have exactly one answer. Two rows for one
 * user would file two withdrawals per tick, and Hibernate's ddl-auto builds the
 * table without the constraint, so no @DataJpaTest can prove it.
 */
class CryptoAutoWithdrawalMigrationTest {
    private lateinit var connection: Connection

    @BeforeEach
    fun setUp() {
        connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        connection.autoCommit = true

        connection.createStatement().use { statement ->
            statement.execute("DROP TABLE IF EXISTS crypto_auto_withdrawals CASCADE")
            statement.execute("DROP TABLE IF EXISTS users CASCADE")
            statement.execute("DROP TABLE IF EXISTS flyway_schema_history CASCADE")
        }
    }

    private fun migrate() {
        connection.createStatement().use { statement ->
            statement.execute("CREATE TABLE users (id bigint PRIMARY KEY)")
            statement.execute("INSERT INTO users (id) VALUES (1), (2)")
        }

        Flyway
            .configure()
            .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .locations("classpath:db/migration")
            .baselineOnMigrate(true)
            .target("71")
            .load()
            .migrate()
    }

    private fun insert(userId: Long) {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                INSERT INTO crypto_auto_withdrawals
                    (user_id, enabled, threshold_usd, network, token, to_address)
                VALUES ($userId, true, 50.0000, 'ETH', 'USDT', '0xdest')
                """.trimIndent(),
            )
        }
    }

    @Test
    fun `one standing instruction per user`() {
        migrate()
        insert(1L)

        assertThat(runCatching { insert(1L) }.isFailure).isTrue()
        assertThat(runCatching { insert(2L) }.isSuccess).isTrue()
    }

    @Test
    fun `the network column refuses a chain we do not run`() {
        migrate()

        val failure =
            runCatching {
                connection.createStatement().use { statement ->
                    statement.execute(
                        """
                        INSERT INTO crypto_auto_withdrawals
                            (user_id, enabled, threshold_usd, network, token, to_address)
                        VALUES (1, true, 50.0000, 'SOL', 'USDT', 'dest')
                        """.trimIndent(),
                    )
                }
            }

        assertThat(failure.isFailure).isTrue()
    }

    companion object {
        private val postgres =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("autowithdrawalmigration")
                .withUsername("postgres")
                .withPassword("postgres")
                .apply { start() }
    }
}
```

- [ ] **Step 2: Run it and watch it fail**

Run: `./gradlew test --tests '*CryptoAutoWithdrawalMigrationTest'`
Expected: FAIL — the migration does not exist, so `crypto_auto_withdrawals` is missing and the insert throws.

- [ ] **Step 3: Write the migration**

`src/main/resources/db/migration/V71__crypto_auto_withdrawals.sql`:

```sql
-- A user's standing instruction to file a withdrawal once their balance rises
-- above a threshold.
--
-- One row per user: the UNIQUE on user_id is what makes the scheduler's "this
-- user's instruction" have exactly one answer. Without it two rows would file
-- two withdrawals on the same tick, against the same balance.
--
-- No "last run at" column by design: create() reserves the funds, so the next
-- tick reads an available balance already under the threshold.

CREATE TABLE crypto_auto_withdrawals (
    id            bigint         GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    user_id       bigint         NOT NULL,
    enabled       boolean        NOT NULL DEFAULT false,
    threshold_usd numeric(18, 4) NOT NULL,
    network       varchar(16)    NOT NULL,
    token         varchar(16)    NOT NULL,
    to_address    varchar(255)   NOT NULL,
    created_at    timestamp,
    updated_at    timestamp,

    CONSTRAINT uk_crypto_auto_withdrawals_user UNIQUE (user_id),
    CONSTRAINT fk_crypto_auto_withdrawals_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT crypto_auto_withdrawals_network_check CHECK (network IN ('ETH', 'TRX')),
    CONSTRAINT crypto_auto_withdrawals_token_check CHECK (token IN ('USDT', 'USDC')),
    CONSTRAINT crypto_auto_withdrawals_threshold_check CHECK (threshold_usd > 0)
);
```

- [ ] **Step 4: Write the entity**

`src/main/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawal.kt`:

```kotlin
package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.math.BigDecimal

/**
 * A user's standing instruction: once their available balance rises above
 * [thresholdUsd], file a withdrawal of the excess to [toAddress].
 *
 * The destination is not free-form. It is only ever written after the service
 * has confirmed the triple already carries a COMPLETED withdrawal for this
 * user, because the product has neither 2FA nor KYC — a stored free-form payout
 * address would let a stolen account drain itself to an address its owner never
 * chose, without a withdrawal form ever being seen.
 */
@Entity
@Table(
    name = "crypto_auto_withdrawals",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_crypto_auto_withdrawals_user", columnNames = ["user_id"]),
    ],
)
class CryptoAutoWithdrawal(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,
    @Column(nullable = false)
    val enabled: Boolean = false,
    @Column(name = "threshold_usd", nullable = false, precision = 18, scale = 4)
    val thresholdUsd: BigDecimal,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val network: CryptoNetwork,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val token: CryptoToken,
    @Column(name = "to_address", nullable = false)
    val toAddress: String,
) : AbstractEntity()
```

- [ ] **Step 5: Write the repository**

`src/main/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalRepository.kt`:

```kotlin
package com.playchess2earn.chess.crypto

import org.springframework.data.jpa.repository.JpaRepository

interface CryptoAutoWithdrawalRepository : JpaRepository<CryptoAutoWithdrawal, Long> {
    fun findByUserId(userId: Long): CryptoAutoWithdrawal?

    fun findAllByEnabledTrue(): List<CryptoAutoWithdrawal>
}
```

- [ ] **Step 6: Run the test again**

Run: `./gradlew test --tests '*CryptoAutoWithdrawalMigrationTest'`
Expected: PASS — both tests green.

- [ ] **Step 7: Commit** (only if the human asked for commits)

```bash
git add src/main/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawal.kt \
        src/main/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalRepository.kt \
        src/main/resources/db/migration/V71__crypto_auto_withdrawals.sql \
        src/test/kotlin/com/playchess2earn/chess/migration/CryptoAutoWithdrawalMigrationTest.kt
git commit -m "feat(crypto): store a user's standing auto-withdrawal instruction"
```

---

### Task 2: The payout-address whitelist

**Files:**
- Modify: `src/main/kotlin/com/playchess2earn/chess/crypto/CryptoWithdrawalRepository.kt`
- Create: `src/main/kotlin/com/playchess2earn/chess/crypto/CryptoPayoutAddress.kt`
- Create: `src/main/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalService.kt`
- Test: `src/test/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalServiceTest.kt`

**Interfaces:**
- Consumes: `CryptoAutoWithdrawalRepository` (Task 1), `CryptoWithdrawalRepository`, `CryptoWithdrawalStatus.COMPLETED`.
- Produces: `data class CryptoPayoutAddress(network, token, address)`; `CryptoAutoWithdrawalService.payoutAddresses(user: User): List<CryptoPayoutAddress>`.

- [ ] **Step 1: Write the failing test**

```kotlin
package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.context.ApplicationEventPublisher
import java.math.BigDecimal

class CryptoAutoWithdrawalServiceTest {
    private val autoWithdrawalRepository = mock(CryptoAutoWithdrawalRepository::class.java)
    private val withdrawalRepository = mock(CryptoWithdrawalRepository::class.java)
    private val withdrawalService = mock(CryptoWithdrawalService::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)

    // Networks default to disabled and every Withdrawal field has a default, so
    // a bare CryptoProperties() would refuse every save with "Network ETH is
    // not enabled". Turn ETH on for the fixture.
    private val cryptoProperties =
        CryptoProperties(
            networks = CryptoProperties.Networks(eth = CryptoProperties.Network(enabled = true)),
        )

    private val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))

    @BeforeEach
    fun setUp() {
        // minAmountUsd lives on the real withdrawal service so the floor cannot
        // drift between the form and the scheduler. Here it is a mock, and an
        // unstubbed BigDecimal comes back null — which would NPE the comparison
        // rather than fail an assertion.
        given(withdrawalService.minAmountUsd(any())).willReturn(BigDecimal("5"))
    }

    private val service =
        CryptoAutoWithdrawalService(
            cryptoProperties = cryptoProperties,
            cryptoAutoWithdrawalRepository = autoWithdrawalRepository,
            cryptoWithdrawalRepository = withdrawalRepository,
            cryptoWithdrawalService = withdrawalService,
            moneyService = moneyService,
            eventPublisher = eventPublisher,
        )

    private fun completed(address: String, token: CryptoToken = CryptoToken.USDT) =
        CryptoWithdrawal(
            id = 1L,
            user = user,
            network = CryptoNetwork.ETH,
            token = token,
            toAddress = address,
            amount = BigDecimal("100"),
            amountUsd = BigDecimal("100"),
            feeUsd = BigDecimal("1"),
            totalChargeUsd = BigDecimal("100"),
            netAmount = BigDecimal("99"),
            status = CryptoWithdrawalStatus.COMPLETED,
        )

    @Test
    fun `the whitelist is the distinct set of completed destinations`() {
        given(withdrawalRepository.findAllByUserIdAndStatus(1L, CryptoWithdrawalStatus.COMPLETED))
            .willReturn(listOf(completed("0xa"), completed("0xa"), completed("0xb", CryptoToken.USDC)))

        assertThat(service.payoutAddresses(user)).containsExactlyInAnyOrder(
            CryptoPayoutAddress(CryptoNetwork.ETH, CryptoToken.USDT, "0xa"),
            CryptoPayoutAddress(CryptoNetwork.ETH, CryptoToken.USDC, "0xb"),
        )
    }

    @Test
    fun `a user who has never withdrawn has no destination to offer`() {
        given(withdrawalRepository.findAllByUserIdAndStatus(1L, CryptoWithdrawalStatus.COMPLETED))
            .willReturn(emptyList())

        assertThat(service.payoutAddresses(user)).isEmpty()
    }
}
```

- [ ] **Step 2: Run it and watch it fail**

Run: `./gradlew test --tests '*CryptoAutoWithdrawalServiceTest'`
Expected: FAIL — compilation error, `CryptoAutoWithdrawalService` does not exist.

- [ ] **Step 3: Add the repository query**

Append to `CryptoWithdrawalRepository`:

```kotlin
    /** Every settled payout for a user — the source of the auto-withdrawal whitelist. */
    fun findAllByUserIdAndStatus(
        userId: Long,
        status: CryptoWithdrawalStatus,
    ): List<CryptoWithdrawal>
```

- [ ] **Step 4: Write the value type and the service**

`src/main/kotlin/com/playchess2earn/chess/crypto/CryptoPayoutAddress.kt`:

```kotlin
package com.playchess2earn.chess.crypto

/**
 * A destination a user has already been paid out to. Auto-withdrawal may only
 * target one of these, so a stolen account gains no new place to send money.
 */
data class CryptoPayoutAddress(
    val network: CryptoNetwork,
    val token: CryptoToken,
    val address: String,
)
```

`src/main/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalService.kt`:

```kotlin
package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.user.User
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Reads and writes a user's standing auto-withdrawal instruction, and decides
 * what a tick of the scheduler should file for them.
 *
 * It owns no money logic: filing goes through [CryptoWithdrawalService.create],
 * which is where the minimum, the rolling daily limit, the fund reservation and
 * the fair-play payout hold already live.
 */
@Service
class CryptoAutoWithdrawalService(
    private val cryptoProperties: CryptoProperties,
    private val cryptoAutoWithdrawalRepository: CryptoAutoWithdrawalRepository,
    private val cryptoWithdrawalRepository: CryptoWithdrawalRepository,
    private val cryptoWithdrawalService: CryptoWithdrawalService,
    private val moneyService: MoneyService,
    private val eventPublisher: ApplicationEventPublisher,
) {
    // The auto-withdrawal repository, the money service and the publisher are
    // not used until Tasks 3, 4 and 7. They are declared now so the test
    // fixture built in this task compiles unchanged for the rest of the plan.

    /** Destinations this user has already been paid out to, deduplicated. */
    @Transactional(readOnly = true)
    fun payoutAddresses(user: User): List<CryptoPayoutAddress> =
        cryptoWithdrawalRepository
            .findAllByUserIdAndStatus(user.id!!, CryptoWithdrawalStatus.COMPLETED)
            .map { CryptoPayoutAddress(it.network, it.token, it.toAddress) }
            .distinct()
}
```

- [ ] **Step 5: Run the test again**

Run: `./gradlew test --tests '*CryptoAutoWithdrawalServiceTest'`
Expected: PASS — both tests green.

- [ ] **Step 6: Commit** (only if the human asked for commits)

```bash
git add src/main/kotlin/com/playchess2earn/chess/crypto/ src/test/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalServiceTest.kt
git commit -m "feat(crypto): the payout-address whitelist is the user's settled destinations"
```

---

### Task 3: Reading and saving the instruction

**Files:**
- Modify: `src/main/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalService.kt`
- Test: `src/test/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalServiceTest.kt`

**Interfaces:**
- Consumes: `CryptoPayoutAddress` and `payoutAddresses()` (Task 2); `CryptoWithdrawalService.minAmountUsd(config)`; `CryptoProperties.network(network).enabled`; `ApiException(HttpStatus, String)`.
- Produces: `CryptoAutoWithdrawalService.find(user): CryptoAutoWithdrawal?` and `.save(user, enabled: Boolean, thresholdUsd: BigDecimal, network: CryptoNetwork, token: CryptoToken, toAddress: String): CryptoAutoWithdrawal`.

- [ ] **Step 1: Write the failing tests**

Add to `CryptoAutoWithdrawalServiceTest`:

```kotlin
    private fun save(
        threshold: String = "50",
        address: String = "0xa",
        enabled: Boolean = true,
    ) = service.save(
        user = user,
        enabled = enabled,
        thresholdUsd = BigDecimal(threshold),
        network = CryptoNetwork.ETH,
        token = CryptoToken.USDT,
        toAddress = address,
    )

    private fun whitelist(vararg addresses: String) {
        given(withdrawalRepository.findAllByUserIdAndStatus(1L, CryptoWithdrawalStatus.COMPLETED))
            .willReturn(addresses.map { completed(it) })
    }

    @Test
    fun `an address the user has never been paid out to is refused`() {
        whitelist("0xa")

        assertThatThrownBy { save(address = "0xattacker") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("already been paid out")

        verify(autoWithdrawalRepository, never()).save(nn(any()))
    }

    @Test
    fun `a threshold under the withdrawal minimum is refused`() {
        whitelist("0xa")

        assertThatThrownBy { save(threshold = "1") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Minimum threshold")
    }

    @Test
    fun `turning it off needs no destination check`() {
        whitelist()

        given(autoWithdrawalRepository.findByUserId(1L)).willReturn(null)
        given(autoWithdrawalRepository.save(nn(any(CryptoAutoWithdrawal::class.java))))
            .willAnswer { it.getArgument<CryptoAutoWithdrawal>(0) }

        assertThat(save(enabled = false).enabled).isFalse()
    }

    @Test
    fun `a valid instruction is stored`() {
        whitelist("0xa")

        given(autoWithdrawalRepository.findByUserId(1L)).willReturn(null)
        given(autoWithdrawalRepository.save(nn(any(CryptoAutoWithdrawal::class.java))))
            .willAnswer { it.getArgument<CryptoAutoWithdrawal>(0) }

        val saved = save()

        assertThat(saved.enabled).isTrue()
        assertThat(saved.thresholdUsd).isEqualByComparingTo(BigDecimal("50"))
        assertThat(saved.toAddress).isEqualTo("0xa")
    }
```

Add the imports these need: `org.assertj.core.api.Assertions.assertThatThrownBy`, `org.mockito.Mockito.never`, `org.mockito.Mockito.verify`, `com.playchess2earn.chess.shared.exception.ApiException`. `any` and the `nn` helper are already in the file from Task 2.

- [ ] **Step 2: Run and watch them fail**

Run: `./gradlew test --tests '*CryptoAutoWithdrawalServiceTest'`
Expected: FAIL — `save` is unresolved.

- [ ] **Step 3: Implement `find` and `save`**

Add to `CryptoAutoWithdrawalService` (and import `ApiException`, `HttpStatus`, `BigDecimal`):

```kotlin
    /** This user's instruction, or null if they have never set one. */
    @Transactional(readOnly = true)
    fun find(user: User): CryptoAutoWithdrawal? = cryptoAutoWithdrawalRepository.findByUserId(user.id!!)

    /** The lowest threshold that can be set — a smaller float than this is not reachable anyway. */
    fun minThresholdUsd(): BigDecimal = cryptoWithdrawalService.minAmountUsd(cryptoProperties.withdrawal)

    /**
     * Stores the instruction, replacing any existing one.
     *
     * A disabled instruction is stored without checking the destination: turning
     * the feature off must never be blocked by a destination that has since
     * stopped qualifying.
     */
    @Transactional
    fun save(
        user: User,
        enabled: Boolean,
        thresholdUsd: BigDecimal,
        network: CryptoNetwork,
        token: CryptoToken,
        toAddress: String,
    ): CryptoAutoWithdrawal {
        if (enabled) {
            val minimum = minThresholdUsd()

            if (thresholdUsd < minimum) {
                throw ApiException(HttpStatus.BAD_REQUEST, "Minimum threshold is $minimum")
            }

            if (!cryptoProperties.network(network).enabled) {
                throw ApiException(HttpStatus.BAD_REQUEST, "Network $network is not enabled")
            }

            val destination = CryptoPayoutAddress(network, token, toAddress)

            if (destination !in payoutAddresses(user)) {
                throw ApiException(
                    HttpStatus.BAD_REQUEST,
                    "Auto-withdrawal can only pay out to an address you have already been paid out to",
                )
            }
        }

        val existing = cryptoAutoWithdrawalRepository.findByUserId(user.id!!)

        return cryptoAutoWithdrawalRepository.save(
            CryptoAutoWithdrawal(
                id = existing?.id,
                user = user,
                enabled = enabled,
                thresholdUsd = thresholdUsd,
                network = network,
                token = token,
                toAddress = toAddress,
            ),
        )
    }
```

- [ ] **Step 4: Run the tests again**

Run: `./gradlew test --tests '*CryptoAutoWithdrawalServiceTest'`
Expected: PASS — six tests green.

- [ ] **Step 5: Commit** (only if the human asked for commits)

```bash
git add src/main/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalService.kt src/test/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalServiceTest.kt
git commit -m "feat(crypto): validate a standing auto-withdrawal against the whitelist"
```

---

### Task 4: What one tick files

**Files:**
- Modify: `src/main/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalService.kt`
- Test: `src/test/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalServiceTest.kt`

**Interfaces:**
- Consumes: `MoneyService.findBalance(user): UserBalance?` (`.availableAmount`), `CryptoWithdrawalService.create(user, CryptoWithdrawalRequestDto): CryptoWithdrawal`.
- Produces: `CryptoAutoWithdrawalService.runFor(instruction: CryptoAutoWithdrawal): CryptoWithdrawal?` — the filed withdrawal, or null when nothing was due.

- [ ] **Step 1: Write the failing tests**

Add to `CryptoAutoWithdrawalServiceTest`:

```kotlin
    private fun instruction(threshold: String = "50", enabled: Boolean = true) =
        CryptoAutoWithdrawal(
            id = 9L,
            user = user,
            enabled = enabled,
            thresholdUsd = BigDecimal(threshold),
            network = CryptoNetwork.ETH,
            token = CryptoToken.USDT,
            toAddress = "0xa",
        )

    private fun balance(available: String) {
        given(moneyService.findBalance(user))
            .willReturn(UserBalance(user = user, availableAmount = BigDecimal(available), pendingAmount = BigDecimal.ZERO))
    }

    @Test
    fun `the excess over the threshold is what gets filed`() {
        balance("180")
        given(withdrawalService.create(nn(eq(user)), nn(any()))).willReturn(completed("0xa"))

        service.runFor(instruction(threshold = "50"))

        val captor = ArgumentCaptor.forClass(CryptoWithdrawalRequestDto::class.java)

        verify(withdrawalService).create(nn(eq(user)), nn(captor.capture()))
        assertThat(captor.value.amount).isEqualByComparingTo(BigDecimal("130"))
        assertThat(captor.value.toAddress).isEqualTo("0xa")
    }

    @Test
    fun `an excess under the withdrawal minimum files nothing and waits`() {
        // The flat fee comes out of the amount, so a tiny excess would be eaten
        // by it. It accumulates until it clears the floor instead.
        balance("52")

        assertThat(service.runFor(instruction(threshold = "50"))).isNull()

        verify(withdrawalService, never()).create(nn(any()), nn(any()))
    }

    @Test
    fun `a balance at the threshold files nothing`() {
        balance("50")

        assertThat(service.runFor(instruction(threshold = "50"))).isNull()

        verify(withdrawalService, never()).create(nn(any()), nn(any()))
    }

    @Test
    fun `a disabled instruction is never acted on`() {
        assertThat(service.runFor(instruction(enabled = false))).isNull()

        verify(withdrawalService, never()).create(nn(any()), nn(any()))
    }

    @Test
    fun `a user with no ledger row files nothing`() {
        given(moneyService.findBalance(user)).willReturn(null)

        assertThat(service.runFor(instruction())).isNull()

        verify(withdrawalService, never()).create(nn(any()), nn(any()))
    }
```

Add imports: `com.playchess2earn.chess.crypto.dto.CryptoWithdrawalRequestDto`, `com.playchess2earn.chess.money.UserBalance`, `org.mockito.ArgumentCaptor`, `org.mockito.ArgumentMatchers.eq`.

- [ ] **Step 2: Run and watch them fail**

Run: `./gradlew test --tests '*CryptoAutoWithdrawalServiceTest'`
Expected: FAIL — `runFor` is unresolved.

- [ ] **Step 3: Implement `runFor`**

```kotlin
    /**
     * Files this instruction's withdrawal if one is due, or returns null.
     *
     * Every refusal beyond "nothing is due" belongs to [CryptoWithdrawalService.create]
     * — the daily limit, the fair-play hold, a disabled service or network, and
     * the funds themselves. None of them is re-implemented here, so the two
     * paths can never drift apart.
     */
    @Transactional
    fun runFor(instruction: CryptoAutoWithdrawal): CryptoWithdrawal? {
        if (!instruction.enabled) return null

        val available = moneyService.findBalance(instruction.user)?.availableAmount ?: return null
        val excess = available.subtract(instruction.thresholdUsd)

        if (excess < minThresholdUsd()) return null

        return cryptoWithdrawalService.create(
            instruction.user,
            CryptoWithdrawalRequestDto(
                network = instruction.network,
                token = instruction.token,
                toAddress = instruction.toAddress,
                amount = excess,
            ),
        )
    }
```

Add the import `com.playchess2earn.chess.crypto.dto.CryptoWithdrawalRequestDto`.

- [ ] **Step 4: Run the tests again**

Run: `./gradlew test --tests '*CryptoAutoWithdrawalServiceTest'`
Expected: PASS — eleven tests green.

- [ ] **Step 5: Commit** (only if the human asked for commits)

```bash
git add src/main/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalService.kt src/test/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalServiceTest.kt
git commit -m "feat(crypto): file the excess over the threshold, or wait"
```

---

### Task 5: The scheduler

**Files:**
- Modify: `src/main/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalRepository.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalService.kt`
- Create: `src/main/kotlin/com/playchess2earn/chess/crypto/schedulers/CryptoAutoWithdrawalSchedule.kt`
- Test: `src/test/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalScheduleTest.kt`

**Interfaces:**
- Consumes: `CryptoAutoWithdrawalService.runFor(instruction)` (Task 4).
- Produces: `CryptoAutoWithdrawalRepository.findAllEnabledIds(): List<Long>`;
  `CryptoAutoWithdrawalService.findAllEnabledIds(): List<Long>` and
  `.fileFor(id: Long): CryptoWithdrawal?`; `CryptoAutoWithdrawalSchedule.file()`.

**Why ids and not entities.** The batch must NOT carry `CryptoAutoWithdrawal`
entities from the listing call into the per-user call. `CryptoAutoWithdrawal.user`
is a `LAZY` `@ManyToOne`; a list loaded in one read-only transaction is detached
the moment that transaction commits, so dereferencing `instruction.user` in a
later transaction is at best fragile and at worst a `LazyInitializationException`
at runtime — which a Mockito-based test cannot catch, because it never touches
JPA at all. `ReferralPayoutSchedule` — the precedent this task follows — passes
ids for exactly this reason: `pendingPayoutIds(): List<Long>` then
`creditReferral(referralId: Long)`. Do the same.

- [ ] **Step 1: Write the failing test**

```kotlin
package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.schedulers.CryptoAutoWithdrawalSchedule
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.BDDMockito.willThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify

class CryptoAutoWithdrawalScheduleTest {
    private val service = mock(CryptoAutoWithdrawalService::class.java)
    private val schedule = CryptoAutoWithdrawalSchedule(service)

    @Test
    fun `one user's failure does not stop the batch`() {
        // A hold, a spent daily limit or a transport error must not cost every
        // other user their payout for the hour.
        given(service.findAllEnabledIds()).willReturn(listOf(1L, 2L))
        willThrow(RuntimeException("boom")).given(service).fileFor(1L)

        schedule.file()

        verify(service).fileFor(2L)
    }

    @Test
    fun `an empty batch files nothing and does not throw`() {
        given(service.findAllEnabledIds()).willReturn(emptyList())

        schedule.file()

        verify(service, org.mockito.Mockito.never()).fileFor(org.mockito.ArgumentMatchers.anyLong())
    }
}
```

- [ ] **Step 2: Run and watch it fail**

Run: `./gradlew test --tests '*CryptoAutoWithdrawalScheduleTest'`
Expected: FAIL — `CryptoAutoWithdrawalSchedule`, `findAllEnabledIds` and `fileFor` do not exist.

- [ ] **Step 3: Add the id projection to the repository**

```kotlin
    /** Ids only: the batch must not carry detached entities across transactions. */
    @Query("select a.id from CryptoAutoWithdrawal a where a.enabled = true")
    fun findAllEnabledIds(): List<Long>
```

Add `import org.springframework.data.jpa.repository.Query`. Keep the existing
`findAllByEnabledTrue()` — later tasks and tests may still use it.

- [ ] **Step 4: Add the two service methods**

```kotlin
    /** Ids of every standing instruction currently switched on. */
    @Transactional(readOnly = true)
    fun findAllEnabledIds(): List<Long> = cryptoAutoWithdrawalRepository.findAllEnabledIds()

    /**
     * Files what [id]'s instruction is due, in its own transaction.
     *
     * The scheduler hands ids rather than entities so the row — and its LAZY
     * user association — is loaded inside the transaction that uses it. An
     * instruction deleted between the listing and this call is simply skipped.
     */
    @Transactional
    fun fileFor(id: Long): CryptoWithdrawal? =
        cryptoAutoWithdrawalRepository.findById(id).orElse(null)?.let { runFor(it) }
```

- [ ] **Step 5: Write the schedule**

```kotlin
package com.playchess2earn.chess.crypto.schedulers

import com.playchess2earn.chess.crypto.CryptoAutoWithdrawalService
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Files the withdrawals that standing instructions are due. Single instance
 * cluster-wide via @SchedulerLock; each user runs in its own transaction so one
 * refusal — a payout hold, a spent daily limit — doesn't cost the rest of the
 * batch its hour.
 */
@Component
class CryptoAutoWithdrawalSchedule(
    private val cryptoAutoWithdrawalService: CryptoAutoWithdrawalService,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${crypto.auto-withdrawal.check-rate-ms:3600000}")
    @SchedulerLock(name = "cryptoAutoWithdrawal", lockAtLeastFor = "PT30S", lockAtMostFor = "PT10M")
    fun file() {
        cryptoAutoWithdrawalService.findAllEnabledIds().forEach { id ->
            try {
                cryptoAutoWithdrawalService.fileFor(id)
            } catch (e: Exception) {
                log.warn("Auto-withdrawal {} skipped: {}", id, e.message)
            }
        }
    }
}
```

Call `fileFor` through the injected bean, never as a self-invocation from inside
the service — a self-call bypasses the Spring proxy and with it the per-user
`@Transactional` boundary this design depends on.

- [ ] **Step 6: Run the test again**

Run: `./gradlew test --tests '*CryptoAutoWithdrawalScheduleTest'`
Expected: PASS. Then run the full suite.

- [ ] **Step 7: Commit**

```bash
git add src/main/kotlin/com/playchess2earn/chess/crypto/ src/test/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalScheduleTest.kt
git commit -m "feat(crypto): run standing auto-withdrawals hourly"
```

---

### Task 6: The API

**Files:**
- Create: `src/main/kotlin/com/playchess2earn/chess/crypto/dto/CryptoAutoWithdrawalDtos.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/crypto/CryptoWalletController.kt`

**Interfaces:**
- Consumes: `CryptoAutoWithdrawalService.find/save/payoutAddresses/minThresholdUsd` (Tasks 2–3), `userService.getAuthenticatedUser(authentication)`.
- Produces: `GET /wallet/auto-withdrawal` → `CryptoAutoWithdrawalDto`; `PUT /wallet/auto-withdrawal` ← `CryptoAutoWithdrawalRequestDto` → `CryptoAutoWithdrawalDto`.

- [ ] **Step 1: Write the DTOs**

```kotlin
package com.playchess2earn.chess.crypto.dto

import com.playchess2earn.chess.crypto.CryptoNetwork
import com.playchess2earn.chess.crypto.CryptoPayoutAddress
import com.playchess2earn.chess.crypto.CryptoToken
import jakarta.validation.constraints.NotBlank
import java.math.BigDecimal

data class CryptoPayoutAddressDto(
    val network: CryptoNetwork,
    val token: CryptoToken,
    val address: String,
)

fun CryptoPayoutAddress.toDto(): CryptoPayoutAddressDto =
    CryptoPayoutAddressDto(network = network, token = token, address = address)

data class CryptoAutoWithdrawalRequestDto(
    val enabled: Boolean,
    val thresholdUsd: BigDecimal,
    val network: CryptoNetwork,
    val token: CryptoToken,
    @field:NotBlank
    val toAddress: String,
)

/**
 * The stored instruction plus everything the form needs to draw itself without
 * a second round trip: the floor it must clear, and the only destinations the
 * server would accept.
 */
data class CryptoAutoWithdrawalDto(
    val enabled: Boolean,
    val thresholdUsd: BigDecimal?,
    val network: CryptoNetwork?,
    val token: CryptoToken?,
    val toAddress: String?,
    val minThresholdUsd: BigDecimal,
    val availableAddresses: List<CryptoPayoutAddressDto>,
)
```

- [ ] **Step 2: Add the endpoints**

Add to `CryptoWalletController` (inject `private val cryptoAutoWithdrawalService: CryptoAutoWithdrawalService`, and import `PutMapping` plus the new DTOs):

```kotlin
    /** The caller's standing auto-withdrawal instruction, with what the form needs to draw. */
    @GetMapping("/auto-withdrawal")
    fun autoWithdrawal(authentication: Authentication): CryptoAutoWithdrawalDto {
        val user = userService.getAuthenticatedUser(authentication)
        val instruction = cryptoAutoWithdrawalService.find(user)

        return CryptoAutoWithdrawalDto(
            enabled = instruction?.enabled ?: false,
            thresholdUsd = instruction?.thresholdUsd,
            network = instruction?.network,
            token = instruction?.token,
            toAddress = instruction?.toAddress,
            minThresholdUsd = cryptoAutoWithdrawalService.minThresholdUsd(),
            availableAddresses = cryptoAutoWithdrawalService.payoutAddresses(user).map { it.toDto() },
        )
    }

    /** Replaces the caller's standing instruction. */
    @PutMapping("/auto-withdrawal")
    fun saveAutoWithdrawal(
        authentication: Authentication,
        @Valid @RequestBody dto: CryptoAutoWithdrawalRequestDto,
    ): CryptoAutoWithdrawalDto {
        val user = userService.getAuthenticatedUser(authentication)

        cryptoAutoWithdrawalService.save(
            user = user,
            enabled = dto.enabled,
            thresholdUsd = dto.thresholdUsd,
            network = dto.network,
            token = dto.token,
            toAddress = dto.toAddress,
        )

        return autoWithdrawal(authentication)
    }
```

- [ ] **Step 3: Compile and run the whole backend suite**

Run: `./gradlew test`
Expected: PASS, including `ModularityTests` — no new module dependency was introduced (`crypto` already depends on `user` and `money`).

- [ ] **Step 4: Commit** (only if the human asked for commits)

```bash
git add src/main/kotlin/com/playchess2earn/chess/crypto/
git commit -m "feat(crypto): read and write the standing auto-withdrawal over the wallet API"
```

---

### Task 7: Telling the owner

**Files:**
- Modify: `src/main/kotlin/com/playchess2earn/chess/shared/event/AfterCommitEvents.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/notification/NotificationType.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/notification/NotificationCategory.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/notification/NotificationService.kt`
- Modify: `src/main/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalService.kt`
- Create: `src/main/resources/db/migration/V72__notifications_type_check_auto_withdrawal.sql`
- Test: `src/test/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalServiceTest.kt`

**Interfaces:**
- Consumes: `ApplicationEventPublisher`, `runFor` (Task 4).
- Produces: `AutoWithdrawalFiledEvent(userId: Long, amountUsd: BigDecimal)`; `NotificationType.AUTO_WITHDRAWAL_FILED`.

- [ ] **Step 1: Write the failing test**

Add to `CryptoAutoWithdrawalServiceTest` (the `eventPublisher` mock is already in the fixture from Task 2):

```kotlin
    @Test
    fun `money that moves says so`() {
        // A payout the owner never hears about is the failure this prevents.
        balance("180")
        given(withdrawalService.create(nn(eq(user)), nn(any()))).willReturn(completed("0xa"))

        service.runFor(instruction(threshold = "50"))

        verify(eventPublisher).publishEvent(AutoWithdrawalFiledEvent(userId = 1L, amountUsd = BigDecimal("130")))
    }

    @Test
    fun `nothing filed means nothing announced`() {
        balance("52")

        service.runFor(instruction(threshold = "50"))

        verify(eventPublisher, never()).publishEvent(nn(any(AutoWithdrawalFiledEvent::class.java)))
    }
```

Add the import `com.playchess2earn.chess.shared.event.AutoWithdrawalFiledEvent`.

- [ ] **Step 2: Run and watch it fail**

Run: `./gradlew test --tests '*CryptoAutoWithdrawalServiceTest'`
Expected: FAIL — `AutoWithdrawalFiledEvent` does not exist.

- [ ] **Step 3: Declare the event**

Append to `AfterCommitEvents.kt`:

```kotlin
/** A standing instruction filed a withdrawal of [amountUsd] for [userId]. */
data class AutoWithdrawalFiledEvent(
    val userId: Long,
    val amountUsd: BigDecimal,
)
```

(add `import java.math.BigDecimal` if the file does not already have it)

- [ ] **Step 4: Publish it**

In `CryptoAutoWithdrawalService`, add `private val eventPublisher: ApplicationEventPublisher` to the constructor and replace the tail of `runFor`:

```kotlin
        val withdrawal =
            cryptoWithdrawalService.create(
                instruction.user,
                CryptoWithdrawalRequestDto(
                    network = instruction.network,
                    token = instruction.token,
                    toAddress = instruction.toAddress,
                    amount = excess,
                ),
            )

        // The CLAMPED amount, never the raw excess: when the daily cap binds
        // these differ, and announcing the excess tells the owner a larger
        // figure than the row actually filed.
        eventPublisher.publishEvent(
            AutoWithdrawalFiledEvent(userId = instruction.user.id!!, amountUsd = amount),
        )

        return withdrawal
```

- [ ] **Step 5: Add the notification type, category and listener**

In `NotificationType.kt`, add `AUTO_WITHDRAWAL_FILED` with a doc comment:

```kotlin
    /**
     * A standing auto-withdrawal instruction filed a request. Money leaving on a
     * schedule that nobody announced is money the owner learns about from the
     * chain, which is too late to object.
     */
    AUTO_WITHDRAWAL_FILED,
```

In `NotificationCategory.kt`, map it to the category that exists for exactly
this — money entering or leaving the account, not a per-game settlement:

```kotlin
        NotificationType.AUTO_WITHDRAWAL_FILED -> NotificationCategory.DEPOSITS_WITHDRAWALS
```

`STAKE_SETTLED` would be wrong and quietly harmful: it is the noisy per-game
category, and `deliverInApp` returns before persisting when a category's push is
off — so a user who muted per-game noise would get no push, no STOMP, and no
in-app row at all for money leaving their account.

In `NotificationService.kt`, add the listener next to `onTournamentPrizeWon`:

```kotlin
    @ApplicationModuleListener
    fun onAutoWithdrawalFiled(event: AutoWithdrawalFiledEvent) {
        val user = userRepository.findById(event.userId).orElse(null) ?: return

        self.deliverAutoWithdrawalFiled(user, event.amountUsd)
    }

    @Transactional
    fun deliverAutoWithdrawalFiled(
        user: User,
        amountUsd: BigDecimal,
    ) {
        deliverInApp(
            Notification(
                type = NotificationType.AUTO_WITHDRAWAL_FILED,
                toUser = user,
                // Escaped so the literal dollar sign survives the template.
                message = "${'$'}$amountUsd",
            ),
        )
    }
```

Follow the file's existing `messageFor`/`NotificationEmail` `when` blocks: add an `AUTO_WITHDRAWAL_FILED` arm to each exhaustive `when (type)` the compiler flags. The copy is "Auto-withdrawal requested" — a request awaiting review, never "sent".

- [ ] **Step 6: Write the CHECK migration**

`src/main/resources/db/migration/V72__notifications_type_check_auto_withdrawal.sql`:

```sql
-- Widen the notifications.type CHECK for AUTO_WITHDRAWAL_FILED.
--
-- Hibernate does not widen the constraint when an enum gains a value, so
-- without this the insert fails with a check-constraint violation and the
-- notification is silently never persisted — which here means a withdrawal
-- filed on a schedule that its owner is never told about. Seventh widening of
-- this constraint (V13/V14/V15/V20/V21/V29/V50).
--
-- Recreated with the full current value set; idempotent.

ALTER TABLE notifications DROP CONSTRAINT IF EXISTS notifications_type_check;

ALTER TABLE notifications ADD CONSTRAINT notifications_type_check
    CHECK (type IN (
        'INVITE_TO_GAME',
        'GAME_ACCEPTED',
        'GAME_DECLINED',
        'FRIENDSHIP_REQUESTED',
        'FRIENDSHIP_ACCEPTED',
        'FRIENDSHIP_REMOVED',
        'FRIENDSHIP_DECLINED',
        'FOLLOWED',
        'TRIBUNAL_VERDICT',
        'TRIBUNAL_CASE_OPENED',
        'TOURNAMENT_GAME_READY',
        'TOURNAMENT_PRIZE_WON',
        'AUTO_WITHDRAWAL_FILED'
    ));
```

- [ ] **Step 7: Run the whole backend suite**

Run: `./gradlew test`
Expected: PASS. If `ModularityTests` fails, the listener is importing a `crypto` type — the event lives in `shared/event` precisely so it does not; move any leaked import.

- [ ] **Step 8: Commit** (only if the human asked for commits)

```bash
git add src/main/kotlin src/main/resources/db/migration/V72__notifications_type_check_auto_withdrawal.sql src/test/kotlin
git commit -m "feat(crypto): tell the owner when a standing instruction files a withdrawal"
```

---

### Task 8: Frontend data layer

**Files (frontend repo):**
- Modify: `lib/src/features/wallet/data/models/wallet.dart`
- Modify: `lib/src/features/wallet/data/api/wallet_api.dart`
- Modify: `lib/src/features/wallet/data/mappers/wallet_mapper.dart`
- Modify: `lib/src/features/wallet/domain/entities/wallet.dart`
- Modify: `lib/src/features/wallet/domain/repositories/wallet_repository.dart`
- Modify: `lib/src/features/wallet/data/repositories/wallet_repository_impl.dart`
- Create: `lib/src/features/wallet/domain/usecases/get_wallet_auto_withdrawal_use_case.dart`
- Create: `lib/src/features/wallet/domain/usecases/save_wallet_auto_withdrawal_use_case.dart`
- Test: `test/features/wallet/wallet_mapper_test.dart`

**Interfaces:**
- Consumes: `GET/PUT /wallet/auto-withdrawal` (Task 6); existing `WalletModelNetwork`/`WalletModelToken` wire enums and their `decode*`/`encode*` converters.
- Produces: entities `WalletPayoutAddress(network, token, address)` and `WalletAutoWithdrawal(isEnabled, thresholdUsd, network, token, toAddress, minThresholdUsd, availableAddresses)`; `WalletRepository.getAutoWithdrawal()` and `.saveAutoWithdrawal({required bool isEnabled, required double thresholdUsd, required WalletNetwork network, required WalletToken token, required String toAddress})`; use cases `GetWalletAutoWithdrawalUseCase`, `SaveWalletAutoWithdrawalUseCase`.

- [ ] **Step 1: Invoke the dart-style skill**

Every `.dart` file below follows it: blank line before `return`, dot-shorthand enums, `is`-prefixed booleans, `this._field` initializing formals, sorted imports.

- [ ] **Step 2: Add the models**

In `data/models/wallet.dart`, alongside the existing models. Note the
annotation: every wire model in this file uses `@Freezed(copyWith: false,
equal: false)` — nothing compares or copies a DTO, so the generated code for
both would be dead weight. Match the file, and give each model a doc comment
naming its endpoint, as its siblings do:

```dart
@Freezed(copyWith: false, equal: false)
abstract class WalletPayoutAddressModel with _$WalletPayoutAddressModel {
  const factory WalletPayoutAddressModel({
    required WalletModelNetwork network,
    required WalletModelToken token,
    required String address,
  }) = _WalletPayoutAddressModel;

  factory WalletPayoutAddressModel.fromJson(Map<String, dynamic> json) =>
      _$WalletPayoutAddressModelFromJson(json);
}

@Freezed(copyWith: false, equal: false)
abstract class WalletAutoWithdrawalModel with _$WalletAutoWithdrawalModel {
  const factory WalletAutoWithdrawalModel({
    required bool enabled,
    required double minThresholdUsd,
    required List<WalletPayoutAddressModel> availableAddresses,
    double? thresholdUsd,
    WalletModelNetwork? network,
    WalletModelToken? token,
    String? toAddress,
  }) = _WalletAutoWithdrawalModel;

  factory WalletAutoWithdrawalModel.fromJson(Map<String, dynamic> json) =>
      _$WalletAutoWithdrawalModelFromJson(json);
}

@Freezed(copyWith: false, equal: false)
abstract class WalletAutoWithdrawalRequestModel
    with _$WalletAutoWithdrawalRequestModel {
  const factory WalletAutoWithdrawalRequestModel({
    required bool enabled,
    required double thresholdUsd,
    required WalletModelNetwork network,
    required WalletModelToken token,
    required String toAddress,
  }) = _WalletAutoWithdrawalRequestModel;

  factory WalletAutoWithdrawalRequestModel.fromJson(Map<String, dynamic> json) =>
      _$WalletAutoWithdrawalRequestModelFromJson(json);
}
```

- [ ] **Step 3: Add the entities**

In `domain/entities/wallet.dart`:

```dart
/// A destination this user has already been paid out to — the only kind
/// auto-withdrawal is allowed to target.
@Freezed(fromJson: false, toJson: false)
abstract class WalletPayoutAddress with _$WalletPayoutAddress {
  const factory WalletPayoutAddress({
    required WalletNetwork network,
    required WalletToken token,
    required String address,
  }) = _WalletPayoutAddress;
}

/// The standing instruction, plus what the form needs to draw itself:
/// [minThresholdUsd] is the floor the server enforces and
/// [availableAddresses] is the only set of destinations it will accept.
@Freezed(fromJson: false, toJson: false)
abstract class WalletAutoWithdrawal with _$WalletAutoWithdrawal {
  const factory WalletAutoWithdrawal({
    required bool isEnabled,
    required double minThresholdUsd,
    required List<WalletPayoutAddress> availableAddresses,
    double? thresholdUsd,
    WalletNetwork? network,
    WalletToken? token,
    String? toAddress,
  }) = _WalletAutoWithdrawal;
}
```

- [ ] **Step 4: Add the API calls**

In `data/api/wallet_api.dart`:

```dart
  @GET('/wallet/auto-withdrawal')
  Future<WalletAutoWithdrawalModel> getAutoWithdrawal({
    @CancelRequest() CancelToken? cancelToken,
  });

  @PUT('/wallet/auto-withdrawal')
  Future<WalletAutoWithdrawalModel> saveAutoWithdrawal({
    @Body() required WalletAutoWithdrawalRequestModel request,
    @CancelRequest() CancelToken? cancelToken,
  });
```

- [ ] **Step 5: Map model → entity**

In `data/mappers/wallet_mapper.dart`, add to the `@AutoMappr` list:

```dart
  MapType<WalletPayoutAddressModel, WalletPayoutAddress>(),
  MapType<WalletAutoWithdrawalModel, WalletAutoWithdrawal>(
    fields: [Field('isEnabled', from: 'enabled')],
  ),
```

and the top-level convenience function next to the others:

```dart
WalletAutoWithdrawal walletAutoWithdrawalModelToEntity(
  WalletAutoWithdrawalModel source,
) => WalletMapper().convert<WalletAutoWithdrawalModel, WalletAutoWithdrawal>(
  source,
);
```

- [ ] **Step 6: Extend the repository**

Interface (`domain/repositories/wallet_repository.dart`):

```dart
  Future<WalletAutoWithdrawal> getAutoWithdrawal();

  Future<WalletAutoWithdrawal> saveAutoWithdrawal({
    required bool isEnabled,
    required double thresholdUsd,
    required WalletNetwork network,
    required WalletToken token,
    required String toAddress,
  });
```

Implementation (`data/repositories/wallet_repository_impl.dart`), following the shape of the existing methods:

```dart
  @override
  Future<WalletAutoWithdrawal> getAutoWithdrawal() async =>
      walletAutoWithdrawalModelToEntity(await _api.getAutoWithdrawal());

  @override
  Future<WalletAutoWithdrawal> saveAutoWithdrawal({
    required bool isEnabled,
    required double thresholdUsd,
    required WalletNetwork network,
    required WalletToken token,
    required String toAddress,
  }) async => walletAutoWithdrawalModelToEntity(
    await _api.saveAutoWithdrawal(
      request: WalletAutoWithdrawalRequestModel(
        enabled: isEnabled,
        thresholdUsd: thresholdUsd,
        network: encodeWalletNetwork(network),
        token: encodeWalletToken(token),
        toAddress: toAddress,
      ),
    ),
  );
```

- [ ] **Step 7: Add the use cases**

`domain/usecases/get_wallet_auto_withdrawal_use_case.dart`:

```dart
import 'package:playchess2earn/src/features/wallet/domain/entities/wallet.dart';
import 'package:playchess2earn/src/features/wallet/domain/repositories/wallet_repository.dart';

class GetWalletAutoWithdrawalUseCase {
  const GetWalletAutoWithdrawalUseCase({required this._repository});

  final WalletRepository _repository;

  Future<WalletAutoWithdrawal> call() => _repository.getAutoWithdrawal();
}
```

`domain/usecases/save_wallet_auto_withdrawal_use_case.dart`:

```dart
import 'package:playchess2earn/src/features/wallet/domain/entities/wallet.dart';
import 'package:playchess2earn/src/features/wallet/domain/repositories/wallet_repository.dart';

class SaveWalletAutoWithdrawalUseCase {
  const SaveWalletAutoWithdrawalUseCase({required this._repository});

  final WalletRepository _repository;

  Future<WalletAutoWithdrawal> call({
    required bool isEnabled,
    required double thresholdUsd,
    required WalletNetwork network,
    required WalletToken token,
    required String toAddress,
  }) => _repository.saveAutoWithdrawal(
    isEnabled: isEnabled,
    thresholdUsd: thresholdUsd,
    network: network,
    token: token,
    toAddress: toAddress,
  );
}
```

- [ ] **Step 8: Run codegen**

Run: `rtk err -- dart run build_runner build --delete-conflicting-outputs`
Expected: no errors; `wallet.freezed.dart`, `wallet.g.dart`, `wallet_api.g.dart`, `wallet_mapper.auto_mappr.dart` regenerate.

- [ ] **Step 9: Add a mapper test**

Append to `test/features/wallet/wallet_mapper_test.dart`:

```dart
  test('the wire enabled flag becomes the entity isEnabled flag', () {
    final entity = walletAutoWithdrawalModelToEntity(
      const WalletAutoWithdrawalModel(
        enabled: true,
        minThresholdUsd: 5,
        availableAddresses: [
          WalletPayoutAddressModel(
            network: .ETH,
            token: .USDT,
            address: '0xa',
          ),
        ],
        thresholdUsd: 50,
        network: .ETH,
        token: .USDT,
        toAddress: '0xa',
      ),
    );

    expect(entity.isEnabled, isTrue);
    expect(entity.thresholdUsd, 50);
    expect(entity.availableAddresses.single.address, '0xa');
    expect(entity.availableAddresses.single.network, WalletNetwork.eth);
  });
```

- [ ] **Step 10: Run the tests**

Run: `rtk err -- flutter analyze` then `rtk test -- flutter test test/features/wallet/`
Expected: analyze clean; wallet tests pass.

- [ ] **Step 11: Commit** (only if the human asked for commits)

```bash
git add lib/src/features/wallet test/features/wallet
git commit -m "feat(wallet): read and write the standing auto-withdrawal"
```

---

### Task 9: Providers

**Files (frontend repo):**
- Modify: `lib/src/features/wallet/application/wallet_provider.dart`

**Interfaces:**
- Consumes: `GetWalletAutoWithdrawalUseCase`, `SaveWalletAutoWithdrawalUseCase` (Task 8).
- Produces: `walletAutoWithdrawalProvider` (a `Future<WalletAutoWithdrawal>` provider) and `WalletActions.saveAutoWithdrawal(...)`.

- [ ] **Step 1: Add the use-case providers**

```dart
@riverpod
GetWalletAutoWithdrawalUseCase getWalletAutoWithdrawalUseCase(Ref ref) =>
    GetWalletAutoWithdrawalUseCase(
      repository: ref.read(walletRepositoryProvider),
    );

@riverpod
SaveWalletAutoWithdrawalUseCase saveWalletAutoWithdrawalUseCase(Ref ref) =>
    SaveWalletAutoWithdrawalUseCase(
      repository: ref.read(walletRepositoryProvider),
    );
```

- [ ] **Step 2: Add the read provider**

```dart
/// The caller's standing auto-withdrawal instruction, with the floor the server
/// enforces and the destinations it will accept.
@riverpod
Future<WalletAutoWithdrawal> walletAutoWithdrawal(Ref ref) =>
    ref.read(getWalletAutoWithdrawalUseCaseProvider).call();
```

- [ ] **Step 3: Add the mutation**

Inside `WalletActions`:

```dart
  Future<WalletAutoWithdrawal> saveAutoWithdrawal({
    required bool isEnabled,
    required double thresholdUsd,
    required WalletNetwork network,
    required WalletToken token,
    required String toAddress,
  }) async {
    final saved = await ref
        .read(saveWalletAutoWithdrawalUseCaseProvider)
        .call(
          isEnabled: isEnabled,
          thresholdUsd: thresholdUsd,
          network: network,
          token: token,
          toAddress: toAddress,
        );

    ref.invalidate(walletAutoWithdrawalProvider);

    return saved;
  }
```

- [ ] **Step 4: Regenerate and analyze**

Run: `rtk err -- dart run build_runner build --delete-conflicting-outputs` then `rtk err -- flutter analyze`
Expected: clean. Note the generator strips the `Notifier` suffix — the actions provider stays `walletActionsProvider`.

- [ ] **Step 5: Commit** (only if the human asked for commits)

```bash
git add lib/src/features/wallet/application
git commit -m "feat(wallet): expose the standing auto-withdrawal to the UI"
```

---

### Task 10: The Payments section stops pretending

**Files (frontend repo):**
- Modify: `lib/src/features/settings/presentation/widgets/sections/payments_section.dart`
- Modify: `lib/src/features/settings/i18n/settings_en.i18n.json`
- Test: `test/features/settings/auto_withdrawal_section_test.dart`

**Interfaces:**
- Consumes: `walletAutoWithdrawalProvider`, `walletActionsProvider` (Task 9).
- Produces: nothing downstream.

- [ ] **Step 1: Write the failing widget test**

`test/features/settings/auto_withdrawal_section_test.dart`:

```dart
import 'package:flutter/material.dart';
import 'package:flutter_localizations/flutter_localizations.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:hooks_riverpod/hooks_riverpod.dart';
import 'package:playchess2earn/i18n/translations.g.dart';
import 'package:playchess2earn/src/core/theme/dark_theme.dart';
import 'package:playchess2earn/src/features/settings/presentation/widgets/sections/payments_section.dart';
import 'package:playchess2earn/src/features/settings/presentation/widgets/settings_toggle.dart';
import 'package:playchess2earn/src/features/wallet/application/wallet_provider.dart';
import 'package:playchess2earn/src/features/wallet/domain/entities/wallet.dart';

const _withHistory = WalletAutoWithdrawal(
  isEnabled: true,
  minThresholdUsd: 5,
  availableAddresses: [
    WalletPayoutAddress(network: .eth, token: .usdt, address: '0xa'),
  ],
  thresholdUsd: 100,
  network: .eth,
  token: .usdt,
  toAddress: '0xa',
);

const _noHistory = WalletAutoWithdrawal(
  isEnabled: false,
  minThresholdUsd: 5,
  availableAddresses: [],
);

Future<void> _pump(WidgetTester tester, WalletAutoWithdrawal config) async {
  await tester.binding.setSurfaceSize(const Size(900, 1400));
  addTearDown(() => tester.binding.setSurfaceSize(null));

  await tester.pumpWidget(
    ProviderScope(
      overrides: [
        walletAutoWithdrawalProvider.overrideWith((ref) async => config),
      ],
      child: TranslationProvider(
        child: MaterialApp(
          theme: darkTheme,
          localizationsDelegates: GlobalMaterialLocalizations.delegates,
          supportedLocales: AppLocaleUtils.supportedLocales,
          home: Scaffold(
            body: SingleChildScrollView(
              child: PaymentsSection(onOpenResponsiblePlay: () {}),
            ),
          ),
        ),
      ),
    ),
  );

  await tester.pumpAndSettle();
}

void main() {
  testWidgets('the saved instruction is what the section shows', (
    tester,
  ) async {
    // It used to be useState: whatever you set was forgotten on rebuild.
    await _pump(tester, _withHistory);

    expect(find.text('100'), findsOneWidget);
    expect(find.textContaining('0xa'), findsWidgets);
  });

  testWidgets('without a settled withdrawal the switch cannot be turned on', (
    tester,
  ) async {
    await _pump(tester, _noHistory);

    final toggle = tester.widget<SettingsToggle>(
      find.byType(SettingsToggle).first,
    );

    expect(toggle.onChanged, isNull);
    expect(find.textContaining('first completed withdrawal'), findsOneWidget);
  });

  testWidgets('the copy promises a request, not a transfer', (tester) async {
    // auto-approve-threshold-usd is 0: every request still waits for a human.
    await _pump(tester, _withHistory);

    expect(find.textContaining('request'), findsWidgets);
    expect(find.textContaining('automatically sent'), findsNothing);
  });
}
```

- [ ] **Step 2: Run it and watch it fail**

Run: `flutter test test/features/settings/auto_withdrawal_section_test.dart`
Expected: FAIL — `PaymentsSection` still holds local state and never reads the provider.

- [ ] **Step 3: Add the copy**

In `lib/src/features/settings/i18n/settings_en.i18n.json`, under `payments`, replace `autoWithdrawDesc` and add the rest:

```json
    "autoWithdrawDesc": "Files a withdrawal request whenever your balance rises above ${threshold}. Requests are reviewed before they are sent.",
    "autoWithdrawNeedsHistory": "Available after your first completed withdrawal — auto-withdraw can only pay out to an address you have already used.",
    "destination": "Destination",
    "thresholdMin": "Minimum threshold is ${amount}.",
    "autoWithdrawSaveFailed": "Couldn't save auto-withdraw",
```

Run: `dart run slang`

- [ ] **Step 4: Rewrite the section**

Delete `_methods` and every `useState` it fed. Replace the first card with the
code below; the limits card underneath is untouched. Imports to add:
`hooks_riverpod`, `wallet_provider.dart`, `wallet.dart` (entities),
`pf_bits.dart` for `PfMuted`/`PfSpinner` — then re-sort the whole import block.

```dart
/// Settings → Payments: the standing auto-withdrawal instruction, read from and
/// written to the server. Nothing here is local state — the switch used to flip
/// a `useState` and forget it, which promised a payout the platform never made.
class PaymentsSection extends ConsumerWidget {
  const PaymentsSection({super.key, required this.onOpenResponsiblePlay});

  final VoidCallback onOpenResponsiblePlay;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final t = context.t.settings.payments;
    final configAsync = ref.watch(walletAutoWithdrawalProvider);

    return Column(
      crossAxisAlignment: .stretch,
      children: [
        SettingsCard(
          title: t.title,
          children: [
            configAsync.when(
              data: (config) => _AutoWithdraw(config: config),
              loading: () => const Padding(
                padding: EdgeInsets.symmetric(vertical: 24),
                child: Center(child: PfSpinner()),
              ),
              error: (_, _) => Padding(
                padding: const EdgeInsets.symmetric(vertical: 14),
                child: PfMuted(context.t.settings.loadFailed),
              ),
            ),
          ],
        ),
        const SizedBox(height: 22),
        SettingsCard(
          title: t.limitsTitle,
          trailing: Text(
            t.limitsHint,
            style: AppText.caption.copyWith(color: Palette.inkFaint),
          ),
          children: [
            SettingsRow(
              label: t.limits,
              description: t.limitsDesc,
              hasDivider: false,
              control: GhostButton(
                onPressed: onOpenResponsiblePlay,
                padding: const EdgeInsets.symmetric(
                  horizontal: 14,
                  vertical: 9,
                ),
                child: Text(
                  t.openResponsiblePlay,
                  style: AppText.captionStrong,
                ),
              ),
            ),
          ],
        ),
      ],
    );
  }
}

/// The switch, its threshold and its destination.
///
/// The destination is a choice among addresses the server has already paid this
/// user at, never a free-form field: with no 2FA on the account, a typed payout
/// address would let a stolen session redirect the balance. With no such address
/// yet, the switch cannot be turned on at all.
class _AutoWithdraw extends HookConsumerWidget {
  const _AutoWithdraw({required this._config});

  final WalletAutoWithdrawal _config;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final t = context.t.settings.payments;

    final addresses = _config.availableAddresses;
    final hasDestination = addresses.isNotEmpty;

    final isOn = useState(_config.isEnabled);
    final destination = useState(
      _config.toAddress ?? (hasDestination ? addresses.first.address : null),
    );

    final thresholdController = useTextEditingController(
      text: (_config.thresholdUsd ?? _config.minThresholdUsd).toStringAsFixed(
        0,
      ),
    );

    final error = useState<String?>(null);

    useListenable(thresholdController);

    final threshold = double.tryParse(thresholdController.text.trim()) ?? 0;
    final isBelowMinimum = threshold < _config.minThresholdUsd;

    Future<void> save() async {
      final address = destination.value;

      if (address == null) return;

      final picked = addresses.firstWhere((a) => a.address == address);

      try {
        await ref
            .read(walletActionsProvider.notifier)
            .saveAutoWithdrawal(
              isEnabled: isOn.value,
              thresholdUsd: threshold,
              network: picked.network,
              token: picked.token,
              toAddress: picked.address,
            );

        error.value = null;
      } catch (_) {
        error.value = t.autoWithdrawSaveFailed;
      }
    }

    return Column(
      crossAxisAlignment: .stretch,
      children: [
        SettingsRow(
          label: t.autoWithdraw,
          description: t.autoWithdrawDesc(
            threshold: thresholdController.text,
          ),
          hasDivider: isOn.value && hasDestination,
          control: SettingsToggle(
            isOn: isOn.value && hasDestination,
            onChanged: hasDestination
                ? (v) {
                    isOn.value = v;
                    save();
                  }
                : null,
          ),
        ),
        if (!hasDestination)
          Padding(
            padding: const EdgeInsets.only(top: 4, bottom: 10),
            child: PfMuted(t.autoWithdrawNeedsHistory),
          ),
        if (isOn.value && hasDestination) ...[
          const SizedBox(height: 12),
          SettingsFieldLabel(text: t.destination),
          SettingsSelect(
            options: [
              for (final a in addresses) (a.address, _addressLabel(context, a)),
            ],
            selected: destination.value!,
            onSelect: (v) {
              destination.value = v;
              save();
            },
          ),
          const SizedBox(height: 12),
          SettingsFieldLabel(text: t.threshold),
          SettingsTextField(
            controller: thresholdController,
            keyboardType: TextInputType.number,
            onSubmitted: (_) => save(),
          ),
          Padding(
            padding: const EdgeInsets.only(top: 6),
            child: Text(
              t.thresholdMin(
                amount: _config.minThresholdUsd.toStringAsFixed(2),
              ),
              style: AppText.caption.copyWith(
                color: isBelowMinimum ? Palette.red : Palette.inkFaint,
              ),
            ),
          ),
        ],
        if (error.value != null)
          Padding(
            padding: const EdgeInsets.only(top: 10),
            child: Text(
              error.value!,
              style: AppText.caption.copyWith(color: Palette.red),
            ),
          ),
      ],
    );
  }
}

String _addressLabel(BuildContext context, WalletPayoutAddress address) {
  final w = context.t.wallet;

  final network = switch (address.network) {
    .eth => w.network.eth,
    .trx => w.network.trx,
  };

  final token = switch (address.token) {
    .usdt => w.token.usdt,
    .usdc => w.token.usdc,
  };

  return '$network · $token · ${address.address}';
}
```

If `SettingsTextField` has no `onSubmitted` parameter, add one that forwards to
the underlying `TextField` — the threshold must save on commit, not on every
keystroke, or each digit typed files a `PUT`.

- [ ] **Step 5: Repair the existing settings test**

`test/features/settings/unbuilt_controls_test.dart` pumps `PaymentsSection`
directly. It is now a `ConsumerWidget` reading `walletAutoWithdrawalProvider`,
which that test does not override — it would reach for a real authorized Dio and
fail. Add the override to its `_pump`:

```dart
      overrides: [
        activeSessionsProvider.overrideWith((ref) async => <ActiveSession>[]),
        walletAutoWithdrawalProvider.overrideWith(
          (ref) async => const WalletAutoWithdrawal(
            isEnabled: false,
            minThresholdUsd: 5,
            availableAddresses: [],
          ),
        ),
      ],
```

Its two assertions — no `SettingsChip`, no `KYC` text — must still hold; do not
weaken them.

- [ ] **Step 6: Run the tests**

Run: `rtk err -- flutter analyze` then `rtk test -- flutter test`
Expected: analyze clean; the whole suite passes.

- [ ] **Step 7: Commit**

```bash
git add lib/src/features/settings test/features/settings
git commit -m "feat(settings): auto-withdraw is a real standing instruction now"
```

---

---

### Task 11: Prove the whitelist's status filter against a real database

**Files (backend repo):**
- Test: `src/test/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalRepositoryTest.kt`

**Interfaces:**
- Consumes: `CryptoWithdrawalRepository.findAllByUserIdAndStatus` (Task 2).
- Produces: nothing.

**Why this task exists.** `payoutAddresses` is the whole security boundary of
auto-withdrawal, and the COMPLETED filter that makes it a boundary is enforced
only by a Spring Data *derived query name*. Every existing test stubs that
repository on a Mockito mock, so the query is never executed. Spring Data
validates the property path at bootstrap, which catches a malformed name — but
a well-formed wrong name (`findAllByUserIdAndStatusNot`, or a name resolving to
a different property) passes bootstrap and silently changes which addresses are
whitelisted. Nothing in the suite would notice.

- [ ] **Step 1: Find the established harness**

Read `src/test/kotlin/.../PostgresRepositoryTest.kt` (grep for it — this repo
maintains it for exactly this class of gap) and follow it exactly: same base
class or container setup, same transaction handling, same teardown. Do not
invent a new harness.

- [ ] **Step 2: Write the test**

Persist, for one user, withdrawals covering **every** `CryptoWithdrawalStatus`
value — REQUESTED, APPROVED, PROCESSING, COMPLETED, REJECTED, FAILED — each to a
distinguishable address, plus one COMPLETED withdrawal belonging to a *different*
user. Then assert `findAllByUserIdAndStatus(user.id, COMPLETED)` returns exactly
the one COMPLETED row for that user: not the other five statuses, and not the
other user's.

Enumerate the statuses from the enum rather than listing them literally, so a
future status value fails this test instead of silently joining the whitelist.

- [ ] **Step 3: Run it**

Run: `./gradlew test --tests '*CryptoAutoWithdrawalRepositoryTest'`
Expected: PASS. Then mutate the query name to `findAllByUserIdAndStatusNot`,
re-run, and confirm the test FAILS — that mutation is the whole point of the
task. Restore the correct name.

- [ ] **Step 4: Commit**

```bash
git add src/test/kotlin/com/playchess2earn/chess/crypto/CryptoAutoWithdrawalRepositoryTest.kt
git commit -m "test(crypto): prove the whitelist admits only settled payouts"
```


## Verification

End to end, against a running stack:

1. Backend: `./gradlew test` — all green, `ModularityTests` included.
2. Migrate a dev database and confirm `crypto_auto_withdrawals` exists with its unique constraint, and that `notifications_type_check` lists `AUTO_WITHDRAWAL_FILED`.
3. With a user who has **no** completed withdrawal: `GET /wallet/auto-withdrawal` returns `availableAddresses: []`; the settings section disables the switch and explains why.
4. Complete one manual withdrawal for that user, then reload: the address appears in `availableAddresses` and can be selected and saved.
5. `PUT /wallet/auto-withdrawal` with an address outside the list → 400 carrying the whitelist message.
6. Set threshold `$50`, credit the balance to `$180`, and set `crypto.auto-withdrawal.check-rate-ms` low. One withdrawal for `$130` appears in `/wallet/withdrawals` in `REQUESTED`, the balance shows `$50` available with `$130` pending, and the notification arrives.
7. Let the scheduler run again with no balance change: no second withdrawal is filed.
