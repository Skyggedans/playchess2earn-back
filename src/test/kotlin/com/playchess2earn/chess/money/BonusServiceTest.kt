package com.playchess2earn.chess.money

import com.playchess2earn.chess.MutableClock
import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.shared.event.GameStakeSettledEvent
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/**
 * The bonus balance (EG-815): a promotion prize held until the player has
 * staked a multiple of it, then credited to available once.
 */
class BonusServiceTest : PostgresRepositoryTest() {
    @Autowired private lateinit var grants: BonusGrantRepository

    @Autowired private lateinit var wagers: BonusWagerRepository

    @Autowired private lateinit var balances: UserBalanceRepository

    @Autowired private lateinit var ledger: BalanceTransactionRepository

    @Autowired private lateinit var users: UserRepository

    private val clock = MutableClock(Instant.parse("2026-11-20T12:00:00Z"))

    private lateinit var player: User
    private lateinit var service: BonusService

    @BeforeEach
    fun setUp() {
        player = users.save(User(email = "bonus@example.com", nickname = "bonus", roles = listOf(UserRole.USER)))
        service = BonusService(grants, wagers, MoneyService(balances, ledger, MoneyProperties(enforce = true)), users, clock)
    }

    private fun available(): BigDecimal = balances.findByUserIdAndCurrency(player.id!!, "USD")?.availableAmount ?: BigDecimal.ZERO

    private fun promoRows() = ledger.findAll().filter { it.type == BalanceTxType.PROMO_BONUS }

    @Test
    fun `a granted bonus is held and moves no available money`() {
        val grant = service.grant(player, BigDecimal("10.00"), 5, "PromotionPrize", "1")

        assertThat(grant.status).isEqualTo(BonusGrantStatus.ACTIVE)
        assertThat(grant.wageringRequired).isEqualByComparingTo("50.00")
        assertThat(available()).isEqualByComparingTo("0")
        assertThat(promoRows()).isEmpty()
    }

    @Test
    fun `stakes count toward wagering and the bonus converts to withdrawable once it is met`() {
        val grant = service.grant(player, BigDecimal("10.00"), 3, "PromotionPrize", "1")

        service.recordWager(player.id!!, BigDecimal("20.00"), "LobbyGame:g1#1")

        assertThat(grants.findById(grant.id!!).get().wagered).isEqualByComparingTo("20.00")
        assertThat(promoRows()).isEmpty()

        service.recordWager(player.id!!, BigDecimal("15.00"), "LobbyGame:g2#1")

        val converted = grants.findById(grant.id!!).get()

        assertThat(converted.status).isEqualTo(BonusGrantStatus.CONVERTED)
        assertThat(converted.convertedAt).isEqualTo(clock.now)
        assertThat(converted.wagered).isEqualByComparingTo("30.00")
        assertThat(available()).isEqualByComparingTo("10.00")
        assertThat(promoRows().single().referenceType).isEqualTo(BonusService.REF_BONUS_GRANT)
        assertThat(promoRows().single().referenceId).isEqualTo(grant.id.toString())
    }

    @Test
    fun `a redelivered settlement counts its stake once`() {
        val grant = service.grant(player, BigDecimal("10.00"), 2, "PromotionPrize", "1")

        service.recordWager(player.id!!, BigDecimal("15.00"), "LobbyGame:g1#1")
        service.recordWager(player.id!!, BigDecimal("15.00"), "LobbyGame:g1#1")

        assertThat(grants.findById(grant.id!!).get().wagered).isEqualByComparingTo("15.00")
        assertThat(grants.findById(grant.id!!).get().status).isEqualTo(BonusGrantStatus.ACTIVE)
    }

    @Test
    fun `wagering works off the oldest grant first and carries over to the next`() {
        val first = service.grant(player, BigDecimal("5.00"), 2, "PromotionPrize", "1")
        clock.advance(Duration.ofMinutes(1))
        val second = service.grant(player, BigDecimal("5.00"), 2, "PromotionPrize", "2")

        service.recordWager(player.id!!, BigDecimal("14.00"), "LobbyGame:g1#1")

        assertThat(grants.findById(first.id!!).get().status).isEqualTo(BonusGrantStatus.CONVERTED)
        assertThat(grants.findById(second.id!!).get().wagered).isEqualByComparingTo("4.00")
        assertThat(available()).isEqualByComparingTo("5.00")
    }

    @Test
    fun `a bonus asking for no wagering is withdrawable at once`() {
        val grant = service.grant(player, BigDecimal("2.50"), 0, "PromotionPrize", "1")

        assertThat(grant.status).isEqualTo(BonusGrantStatus.CONVERTED)
        assertThat(available()).isEqualByComparingTo("2.50")
        assertThat(promoRows()).hasSize(1)
    }

    @Test
    fun `granting the same prize twice hands back the first grant and pays once`() {
        val first = service.grant(player, BigDecimal("2.50"), 0, "PromotionPrize", "7")
        val second = service.grant(player, BigDecimal("2.50"), 0, "PromotionPrize", "7")

        assertThat(second.id).isEqualTo(first.id)
        assertThat(promoRows()).hasSize(1)
    }

    @Test
    fun `a bonus still held at its expiry is voided by the sweep and writes nothing to the ledger`() {
        val expiring = service.grant(player, BigDecimal("10.00"), 5, "PromotionPrize", "1", expiresAt = clock.now.plus(Duration.ofDays(30)))
        val lasting = service.grant(player, BigDecimal("10.00"), 5, "PromotionPrize", "2", expiresAt = clock.now.plus(Duration.ofDays(60)))

        assertThat(service.expireDue()).isZero()

        clock.advance(Duration.ofDays(30))

        assertThat(service.expireDue()).isEqualTo(1)
        assertThat(grants.findById(expiring.id!!).get().status).isEqualTo(BonusGrantStatus.EXPIRED)
        assertThat(grants.findById(lasting.id!!).get().status).isEqualTo(BonusGrantStatus.ACTIVE)
        assertThat(ledger.findAll()).isEmpty()
        assertThat(available()).isEqualByComparingTo("0")
        assertThat(service.expireDue()).isZero()
    }

    @Test
    fun `a stake after the expiry converts nothing, even before the sweep has run`() {
        val grant = service.grant(player, BigDecimal("10.00"), 1, "PromotionPrize", "1", expiresAt = clock.now.plus(Duration.ofDays(1)))

        clock.advance(Duration.ofDays(2))
        service.recordWager(player.id!!, BigDecimal("50.00"), "LobbyGame:g1#1")

        assertThat(grants.findById(grant.id!!).get().status).isEqualTo(BonusGrantStatus.EXPIRED)
        assertThat(promoRows()).isEmpty()
    }

    @Test
    fun `a bonus converted before its expiry stays converted`() {
        val grant = service.grant(player, BigDecimal("10.00"), 1, "PromotionPrize", "1", expiresAt = clock.now.plus(Duration.ofDays(1)))

        service.recordWager(player.id!!, BigDecimal("10.00"), "LobbyGame:g1#1")
        clock.advance(Duration.ofDays(2))

        assertThat(service.expireDue()).isZero()
        assertThat(grants.findById(grant.id!!).get().status).isEqualTo(BonusGrantStatus.CONVERTED)
        assertThat(available()).isEqualByComparingTo("10.00")
    }

    @Test
    fun `the schedule runs the sweep`() {
        service.grant(player, BigDecimal("1.00"), 5, "PromotionPrize", "1", expiresAt = clock.now)

        BonusExpirySchedule(service).expire()

        assertThat(grants.findAll().single().status).isEqualTo(BonusGrantStatus.EXPIRED)
    }

    @Test
    fun `a stake with no bonus held records nothing`() {
        service.recordWager(player.id!!, BigDecimal("15.00"), "LobbyGame:g1#1")

        assertThat(wagers.count()).isZero()
    }

    @Test
    fun `a bonus of a fraction of a cent is refused`() {
        assertThatThrownBy { service.grant(player, BigDecimal("1.005"), 1, "PromotionPrize", "1") }
            .hasMessageContaining("Amounts are in whole cents")
    }

    @Test
    fun `the listener counts both seats of a settled staked round, and nothing while money is not enforced`() {
        val opponent = users.save(User(email = "opp@example.com", nickname = "opp", roles = listOf(UserRole.USER)))
        val mine = service.grant(player, BigDecimal("10.00"), 5, "PromotionPrize", "1")
        val theirs = service.grant(opponent, BigDecimal("10.00"), 5, "PromotionPrize", "2")
        val event =
            GameStakeSettledEvent(
                lobbyGameId = "g1",
                winnerUserId = player.id,
                loserUserId = opponent.id,
                whiteUserId = player.id!!,
                blackUserId = opponent.id!!,
                stake = BigDecimal("4.00"),
                rake = BigDecimal("0.40"),
                isDraw = false,
                roundNumber = 2,
            )

        BonusWagerListener(service, MoneyProperties(enforce = false)).onStakeSettled(event)

        assertThat(grants.findById(mine.id!!).get().wagered).isEqualByComparingTo("0")

        BonusWagerListener(service, MoneyProperties(enforce = true)).onStakeSettled(event)
        BonusWagerListener(service, MoneyProperties(enforce = true)).onStakeSettled(event)

        assertThat(grants.findById(mine.id!!).get().wagered).isEqualByComparingTo("4.00")
        assertThat(grants.findById(theirs.id!!).get().wagered).isEqualByComparingTo("4.00")
    }
}
