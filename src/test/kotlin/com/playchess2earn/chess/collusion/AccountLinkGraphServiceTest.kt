package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.shared.anticheat.AntiCheatProperties
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.transaction.PlatformTransactionManager

/**
 * Fusing edges into links.
 *
 * The two rules under test are the ones that decide whether this is a detector
 * or a machine for accusing households: weak sources may not add up, and a
 * source that everybody innocent shares may never originate a link.
 */
class AccountLinkGraphServiceTest {
    private val properties = CollusionProperties()

    private val service =
        AccountLinkGraphService(
            sourceRepository = mock(AccountLinkSourceRepository::class.java),
            linkRepository = mock(AccountLinkRepository::class.java),
            addressRepository = mock(CollusionAddressRepository::class.java),
            clusterRepository = mock(AccountLinkClusterRepository::class.java),
            memberRepository = mock(AccountLinkClusterMemberRepository::class.java),
            infrastructureRepository = mock(AccountLinkInfrastructureRepository::class.java),
            properties = properties,
            antiCheat = AntiCheatProperties(),
            transactionManager = mock(PlatformTransactionManager::class.java),
        )

    private fun edge(
        source: AccountLinkSource,
        weight: Double,
        a: Long = 1L,
        b: Long = 2L,
        detail: String = "x",
    ) = AccountLink(
        userAId = a,
        userBId = b,
        source = source,
        detailValue = detail,
    ).also { it.weight = weight }

    private fun combined(vararg edges: AccountLink) = service.combine(edges.toList())

    @Test
    fun `a shared payout address links on its own`() {
        // Exchange deposit addresses are issued per customer, so this is about
        // as close to a shared bank account as the data gets.
        val links = combined(edge(AccountLinkSource.WITHDRAWAL_TO_ADDRESS, properties.link.weightWithdrawalToAddress))

        assertThat(links).hasSize(1)
        assertThat(links.single().weight).isGreaterThanOrEqualTo(properties.link.floor)
    }

    @Test
    fun `a shared funding address does not link on its own`() {
        // An exchange hot wallet is the sender for thousands of customers, so
        // this one is deliberately weighted below the floor.
        assertThat(combined(edge(AccountLinkSource.DEPOSIT_FROM_ADDRESS, properties.link.weightDepositFromAddress)))
            .isEmpty()
    }

    @Test
    fun `a funding address plus a shared browser does link`() {
        val links =
            combined(
                edge(AccountLinkSource.DEPOSIT_FROM_ADDRESS, properties.link.weightDepositFromAddress, detail = "addr"),
                edge(AccountLinkSource.SESSION_IP_UA, properties.link.weightSessionIpUa, detail = "ip|ua"),
            )

        assertThat(links).hasSize(1)
        // Noisy-OR: 1 − (1−0.55)(1−0.35) = 0.7075
        assertThat(links.single().weight).isCloseTo(0.7075, within(1e-6))
    }

    @Test
    fun `four shared network addresses still do not link`() {
        // THE test. A summed score would reach 0.60 here and link an entire
        // household, office or carrier-grade-NAT range; noisy-OR gives 0.478.
        val edges =
            (1..4).map {
                edge(AccountLinkSource.SESSION_IP, properties.link.weightSessionIp, detail = "ip$it")
            }

        assertThat(combined(*edges.toTypedArray())).isEmpty()

        val fused = 1.0 - Math.pow(1.0 - properties.link.weightSessionIp, 4.0)

        assertThat(fused).isLessThan(properties.link.floor)
    }

    @Test
    fun `a referral alone never links, however strong the pair looks`() {
        // Being someone's referral is exactly what the referral programme is for.
        assertThat(combined(edge(AccountLinkSource.REFERRAL, properties.link.weightReferral))).isEmpty()
    }

    @Test
    fun `corroborating sources amplify a real link rather than creating one`() {
        val withoutSupport =
            combined(edge(AccountLinkSource.DEPOSIT_FROM_ADDRESS, properties.link.weightDepositFromAddress))

        val withSupport =
            combined(
                edge(AccountLinkSource.DEPOSIT_FROM_ADDRESS, properties.link.weightDepositFromAddress, detail = "a"),
                edge(AccountLinkSource.SESSION_IP, properties.link.weightSessionIp, detail = "b"),
                edge(AccountLinkSource.REFERRAL, properties.link.weightReferral, detail = "c"),
            )

        assertThat(withoutSupport).isEmpty()
        assertThat(withSupport).hasSize(1)
        assertThat(withSupport.single().sources).contains(AccountLinkSource.DEPOSIT_FROM_ADDRESS)
    }

    @Test
    fun `each pair is fused separately`() {
        val links =
            combined(
                edge(AccountLinkSource.WITHDRAWAL_TO_ADDRESS, 0.80, a = 1L, b = 2L),
                edge(AccountLinkSource.WITHDRAWAL_TO_ADDRESS, 0.80, a = 3L, b = 4L),
                edge(AccountLinkSource.SESSION_IP, 0.15, a = 5L, b = 6L),
            )

        assertThat(links).hasSize(2)
        assertThat(links.map { it.userAId to it.userBId }).containsExactlyInAnyOrder(1L to 2L, 3L to 4L)
    }

    @Test
    fun `a fused weight never exceeds certainty`() {
        val links =
            combined(
                edge(AccountLinkSource.WITHDRAWAL_TO_ADDRESS, 0.80, detail = "a"),
                edge(AccountLinkSource.DEPOSIT_FROM_ADDRESS, 0.55, detail = "b"),
                edge(AccountLinkSource.SESSION_IP_UA, 0.35, detail = "c"),
                edge(AccountLinkSource.SESSION_IP, 0.15, detail = "d"),
            )

        assertThat(links.single().weight).isBetween(0.0, 1.0)
    }

    @Test
    fun `the weights and thresholds are what the design says`() {
        // These decide whether two real people get treated as one. A change
        // should mean editing a test that says so.
        assertThat(properties.link.weightWithdrawalToAddress).isGreaterThanOrEqualTo(properties.link.floor)
        assertThat(properties.link.weightDepositFromAddress).isLessThan(properties.link.floor)
        assertThat(properties.link.weightSessionIp).isLessThan(properties.link.floor)
        assertThat(properties.link.weightReferral).isLessThan(properties.link.floor)
        assertThat(properties.link.maxDegreeToAddress).isLessThan(properties.link.maxDegreeFromAddress)
        assertThat(properties.link.maxClusterSize).isEqualTo(25)
    }

    @Test
    fun `only the payout address is allowed to originate a link by itself`() {
        AccountLinkSource.entries
            .filter { !it.isCorroboratingOnly }
            .forEach { source ->
                assertThat(source)
                    .describedAs("originating sources must be deliberate")
                    .isIn(
                        AccountLinkSource.WITHDRAWAL_TO_ADDRESS,
                        AccountLinkSource.DEPOSIT_FROM_ADDRESS,
                        AccountLinkSource.SESSION_IP_UA,
                        AccountLinkSource.DEVICE_TOKEN,
                    )
            }

        assertThat(AccountLinkSource.SESSION_IP.isCorroboratingOnly).isTrue()
        assertThat(AccountLinkSource.REFERRAL.isCorroboratingOnly).isTrue()
    }
}
