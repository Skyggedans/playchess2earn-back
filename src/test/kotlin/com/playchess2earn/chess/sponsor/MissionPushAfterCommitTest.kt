package com.playchess2earn.chess.sponsor

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.playchess2earn.chess.email.EmailService
import com.playchess2earn.chess.livekit.LiveKitService
import com.playchess2earn.chess.livekit.RecordingService
import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.event.AfterCommitListener
import com.playchess2earn.chess.shared.event.InMemoryOutbox
import com.playchess2earn.chess.shared.event.NoTransactions
import com.playchess2earn.chess.shared.web.StompPushes
import com.playchess2earn.chess.sponsor.dto.MissionPushDto
import com.playchess2earn.chess.sponsor.dto.MissionPushKind
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.modulith.events.config.EnablePersistentDomainEvents
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.EnableTransactionManagement
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date

/**
 * A mission frame leaves only with the commit that made it true (EG-597).
 *
 * [MissionService] publishes its frames inside the transaction that records
 * progress, pays or closes, as the last thing it does there, and they go out
 * through [AfterCommitListener.onStompSendToUser] once that transaction
 * commits. A transaction that rolls back after a mission moved -- another
 * write failing the commit, the caller's own rollback -- must send nothing,
 * or a player is told about a claim the database never kept.
 *
 * Checked with Spring's and Modulith's own machinery, as
 * StompPushPublicationTest does: the multicaster, the outbox in memory and a
 * transaction manager with nothing behind it, around the real listener and the
 * service over the in-memory repositories. [StompPushes] is a mock that
 * records what reached it.
 *
 * The service runs inside its caller's transaction, as `record` joins the
 * module listener's that calls it. Not behind its own transaction proxy:
 * NoTransactions never reports a transaction as already running, so the proxy
 * would open and commit a second one inside the first, where
 * JpaTransactionManager joins the two.
 */
class MissionPushAfterCommitTest {
    private val pushes = mock(StompPushes::class.java)

    private val runner =
        ApplicationContextRunner()
            .withUserConfiguration(Outbox::class.java)
            .withBean(AfterCommitListener::class.java, {
                AfterCommitListener(
                    mock(EmailService::class.java),
                    mock(LiveKitService::class.java),
                    mock(RecordingService::class.java),
                    pushes,
                )
            })

    @Test
    fun `a mission frame reaches the player's own topic once its transaction commits`() {
        runner.run { context ->
            val service = missions(context)

            TransactionTemplate(context.getBean(PlatformTransactionManager::class.java)).executeWithoutResult {
                service.record(finished())

                assertThat(delivered()).`as`("frames that reached StompPushes before the commit").isEmpty()
            }

            val (destination, payload) = delivered().single()

            assertThat(destination).isEqualTo("/topic/user/$PLAYER/missions")
            assertThat((payload as MissionPushDto).kind).isEqualTo(MissionPushKind.CLAIMABLE)

            // On the wire, under the contract's names.
            assertThat(
                ObjectMapper()
                    .valueToTree<JsonNode>(payload)
                    .fieldNames()
                    .asSequence()
                    .toList(),
            ).containsExactlyInAnyOrder("kind", "missionId", "claim", "fundLeft", "fundTotal", "exhausted", "ended")
        }
    }

    @Test
    fun `a transaction that rolls back after a mission moved delivers nothing`() {
        runner.run { context ->
            val outbox = context.getBean(InMemoryOutbox::class.java)
            val service = missions(context)

            TransactionTemplate(context.getBean(PlatformTransactionManager::class.java)).executeWithoutResult { status ->
                service.record(finished())
                status.setRollbackOnly()
            }

            assertThat(outbox.created).`as`("the frame was published, inside the transaction").isNotEmpty()
            assertThat(delivered()).`as`("frames that reached StompPushes").isEmpty()
        }
    }

    /** What reached [StompPushes], as (destination, payload). */
    private fun delivered(): List<Pair<String, Any>> =
        mockingDetails(pushes)
            .invocations
            .filter { it.method.name == "publish" }
            .map { it.arguments[0] as String to it.arguments[1] }

    /**
     * The service over the in-memory repositories, publishing into
     * [context]: one live FINISH_EVENT mission with room for the player's
     * reward.
     */
    private fun missions(context: ApplicationContext): MissionService {
        val sponsors = FakeSponsorRepository()
        val members = FakeSponsorMemberRepository(sponsors)
        val campaigns = FakeSponsorCampaignRepository()
        val missions = FakeSponsorMissionRepository()
        val resolver = mock(MissionCandidateResolver::class.java)

        val brand = sponsors.save(Sponsor(slug = "nordwing", name = "NORDWING", status = SponsorStatus.VERIFIED))
        val campaign =
            campaigns.save(
                SponsorCampaign(
                    sponsor = brand,
                    name = "Spring arenas",
                    status = SponsorCampaignStatus.LIVE,
                    missionBudget = BigDecimal("400"),
                    fundedByUserId = 1L,
                    fundedAt = Date(),
                ),
            )

        missions.save(
            SponsorMission(
                campaign = campaign,
                tournamentId = TOURNAMENT,
                template = MissionTemplate.FINISH_EVENT,
                status = SponsorMissionStatus.ACTIVE,
                rewardAmount = BigDecimal("2"),
                totalBudget = BigDecimal("400"),
            ),
        )

        given(resolver.resolve(anyLong(), any())).willReturn(
            MissionCandidate(
                userId = PLAYER,
                reputation = 80,
                registeredAt = Instant.parse("2020-01-01T00:00:00Z"),
                isLocked = false,
                hasJoinedEvent = true,
            ),
        )

        return MissionService(
            sponsorRepository = sponsors,
            missionRepository = missions,
            claimRepository = FakeSponsorMissionClaimRepository(),
            promoCodeRepository = FakeSponsorPromoCodeRepository(),
            quizRepository = FakeSponsorQuizRepository(),
            campaignRepository = campaigns,
            campaignEventRepository = FakeSponsorCampaignEventRepository(),
            userRepository = FakeUserRepository(),
            guard = SponsorGuard(sponsors, members),
            gates = mock(SponsorGates::class.java),
            catalog = MissionCatalog(SponsorProperties(enforce = true)),
            resolver = resolver,
            moneyService = mock(MoneyService::class.java),
            properties = SponsorProperties(enforce = false),
            moneyProperties = MoneyProperties(enforce = false),
            clock = Clock.fixed(NOW, ZoneOffset.UTC),
            eventPublisher = context,
            fundThrottle = openFundWindow(),
        )
    }

    private fun finished() =
        MissionSignal(
            kind = MissionSignalKind.TOURNAMENT_FINISHED,
            userId = PLAYER,
            tournamentId = TOURNAMENT,
            value = 4,
            occurredAt = NOW,
        )

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @EnablePersistentDomainEvents
    class Outbox {
        @Bean
        fun eventPublicationRepository() = InMemoryOutbox()

        @Bean
        fun transactionManager(): PlatformTransactionManager = NoTransactions()
    }

    private companion object {
        const val PLAYER = 2L
        const val TOURNAMENT = "tourney000001"

        val NOW: Instant = Instant.parse("2026-10-08T12:00:00Z")
    }
}
