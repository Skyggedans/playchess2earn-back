package com.playchess2earn.chess.shared.anticheat

import com.playchess2earn.chess.analysis.AnalysisAutoProperties
import com.playchess2earn.chess.analysis.AnalysisProperties
import com.playchess2earn.chess.analysis.GameAnalysisAutoService
import com.playchess2earn.chess.analysis.GameAnalysisBackfillService
import com.playchess2earn.chess.analysis.GameAnalysisRepository
import com.playchess2earn.chess.collusion.AccountLinkClusterMemberRepository
import com.playchess2earn.chess.collusion.AccountLinkClusterRepository
import com.playchess2earn.chess.collusion.AccountLinkGraphService
import com.playchess2earn.chess.collusion.AccountLinkInfrastructureRepository
import com.playchess2earn.chess.collusion.AccountLinkRepository
import com.playchess2earn.chess.collusion.AccountLinkSourceRepository
import com.playchess2earn.chess.collusion.CollusionAddressRepository
import com.playchess2earn.chess.collusion.CollusionFindingRepository
import com.playchess2earn.chess.collusion.CollusionHoldService
import com.playchess2earn.chess.collusion.CollusionPairRepository
import com.playchess2earn.chess.collusion.CollusionPairService
import com.playchess2earn.chess.collusion.CollusionProperties
import com.playchess2earn.chess.collusion.CollusionRoundRepository
import com.playchess2earn.chess.collusion.CollusionScanService
import com.playchess2earn.chess.collusion.ResignedWinningDetector
import com.playchess2earn.chess.collusion.WinTradingSignal
import com.playchess2earn.chess.fairplay.FairPlayReportRepository
import com.playchess2earn.chess.fairplay.FairPlayRiskService
import com.playchess2earn.chess.lobby.RecordingPolicy
import com.playchess2earn.chess.lobby.RecordingProperties
import com.playchess2earn.chess.user.UserRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.transaction.PlatformTransactionManager
import java.math.BigDecimal
import java.util.Date

/**
 * The one switch, and the promise it makes.
 *
 * The anti-cheat system is eight subsystems across five modules, each with a
 * flag of its own. Those flags are how you run half of it while calibrating the
 * other half; this one is how you stop all of it, which is a different job and
 * the one wanted in an incident.
 *
 * The promise is total: with `anticheat.enabled=false` nothing detects, nothing
 * refuses a player, and nothing withholds money — **and it costs nothing to be
 * off**, which is why most of these assert `verifyNoInteractions` rather than
 * just checking a return value. A switch that still runs every query and then
 * discards the answer is a switch that will be quietly deleted the first time
 * somebody profiles the scan.
 *
 * Each subsystem is constructed here with its OWN flag left at its shipped
 * default — on. Only the master is flipped. That is the whole point: an operator
 * reaching for this at three in the morning must not have to know the other
 * eight names.
 */
class AntiCheatKillSwitchTest {
    private val off = AntiCheatProperties(enabled = false)

    @Test
    fun `it ships on, so this can only ever remove behaviour`() {
        assertThat(AntiCheatProperties().enabled).isTrue()
    }

    @Test
    fun `the property actually binds, under the name the runbook will use`() {
        // Everything else in this file constructs the properties object by hand,
        // which proves the guards but not that an operator setting
        // ANTICHEAT_ENABLED=false reaches them. A prefix typo would leave every
        // one of those guards reading a default of `true` for ever, and no other
        // test in the suite boots a context that would notice.
        ApplicationContextRunner()
            .withUserConfiguration(BindingConfig::class.java)
            .withPropertyValues("anticheat.enabled=false")
            .run { context ->
                assertThat(context).hasSingleBean(AntiCheatProperties::class.java)
                assertThat(context.getBean(AntiCheatProperties::class.java).enabled).isFalse()
            }

        ApplicationContextRunner()
            .withUserConfiguration(BindingConfig::class.java)
            .run { context ->
                assertThat(context.getBean(AntiCheatProperties::class.java).enabled).isTrue()
            }
    }

    @Configuration
    @EnableConfigurationProperties(AntiCheatProperties::class)
    private class BindingConfig

    @Test
    fun `fair-play scoring says nothing about anybody`() {
        val repository = mock(FairPlayReportRepository::class.java)
        val service =
            FairPlayRiskService(
                repository,
                com.playchess2earn.chess.fairplay
                    .FairPlayProperties(),
                off,
            )

        assertThat(service.assess("suspect")).isNull()
        assertThat(service.candidates(Date())).isEmpty()

        verifyNoInteractions(repository)
    }

    @Test
    fun `no round is scored, however it was reached`() {
        // THE gate everything else leans on. Three paths converge on `score`:
        // the sweep, the durable FairPlayListener, and — transitively — an
        // anonymous request to the permitAll analysis endpoint, which publishes
        // a ready-event when it finishes. The last of those is why the check
        // cannot live only in the schedule.
        val games = mock(com.playchess2earn.chess.game.GameRepository::class.java)
        val analyses = mock(com.playchess2earn.chess.analysis.GameAnalysisRepository::class.java)
        val reports = mock(FairPlayReportRepository::class.java)

        val service =
            com.playchess2earn.chess.fairplay.FairPlayScoringService(
                gameRepository = games,
                gameRoundRepository = mock(com.playchess2earn.chess.game.GameRoundRepository::class.java),
                gameAnalysisRepository = analyses,
                reportRepository = reports,
                userRatingRepository = mock(com.playchess2earn.chess.rating.UserRatingRepository::class.java),
                extractor = mock(com.playchess2earn.chess.fairplay.PlyFeatureExtractor::class.java),
                difficultyModel = mock(com.playchess2earn.chess.fairplay.DifficultyModel::class.java),
                timingSignal = mock(com.playchess2earn.chess.fairplay.TimingSignal::class.java),
                matchRateSignal = mock(com.playchess2earn.chess.fairplay.MatchRateSignal::class.java),
                consistencySignal = mock(com.playchess2earn.chess.fairplay.ConsistencySignal::class.java),
                baselineSignal = mock(com.playchess2earn.chess.fairplay.BaselineSignal::class.java),
                contextWeight = mock(com.playchess2earn.chess.fairplay.ContextWeight::class.java),
                objectMapper =
                    com.fasterxml.jackson.databind
                        .ObjectMapper(),
                properties =
                    com.playchess2earn.chess.fairplay
                        .FairPlayProperties(),
                antiCheat = off,
            )

        assertThat(service.score("g1", 1)).isEmpty()

        verifyNoInteractions(games)
        verifyNoInteractions(analyses)
        verifyNoInteractions(reports)
    }

    @Test
    fun `nothing is recorded about anybody's camera`() {
        // Nothing reads this yet, so it refuses nobody — but it is evidence
        // collection about a person's own room, and "quiet" has to mean quiet.
        val repository = mock(com.playchess2earn.chess.livekit.CameraPresenceRepository::class.java)
        val service =
            com.playchess2earn.chess.livekit
                .CameraPresenceService(repository, off)

        service.markPublished("g1", 1, "alice")
        service.markDark("g1", 1, "alice")

        verifyNoInteractions(repository)
    }

    @Test
    fun `the collusion scan does not even look`() {
        val rounds = mock(CollusionRoundRepository::class.java)
        val findings = mock(CollusionFindingRepository::class.java)
        val properties = CollusionProperties()

        val service =
            CollusionScanService(
                roundRepository = rounds,
                findingRepository = findings,
                detector = ResignedWinningDetector(properties),
                properties = properties,
                analysisProperties = AnalysisProperties(enabled = true),
                antiCheat = off,
            )

        assertThat(service.scan()).isZero()

        verifyNoInteractions(rounds)
        verifyNoInteractions(findings)
    }

    @Test
    fun `the account-link graph is not rebuilt`() {
        val sources = mock(AccountLinkSourceRepository::class.java)
        val links = mock(AccountLinkRepository::class.java)

        val service =
            AccountLinkGraphService(
                sourceRepository = sources,
                linkRepository = links,
                addressRepository = mock(CollusionAddressRepository::class.java),
                clusterRepository = mock(AccountLinkClusterRepository::class.java),
                memberRepository = mock(AccountLinkClusterMemberRepository::class.java),
                infrastructureRepository = mock(AccountLinkInfrastructureRepository::class.java),
                properties = CollusionProperties(),
                antiCheat = off,
                transactionManager = mock(PlatformTransactionManager::class.java),
            )

        assertThat(service.rebuild()).isZero()

        verifyNoInteractions(sources)
        verifyNoInteractions(links)
    }

    @Test
    fun `no pair is scored for win-trading`() {
        val pairs = mock(CollusionPairRepository::class.java)
        val properties = CollusionProperties()

        val service =
            CollusionPairService(
                pairRepository = pairs,
                reportRepository = mock(FairPlayReportRepository::class.java),
                linkRepository = mock(AccountLinkRepository::class.java),
                findingRepository = mock(CollusionFindingRepository::class.java),
                userRepository = mock(UserRepository::class.java),
                signal = WinTradingSignal(properties),
                properties = properties,
                antiCheat = off,
            )

        assertThat(service.scan()).isZero()

        verifyNoInteractions(pairs)
    }

    @Test
    fun `no payout waits on a collusion finding`() {
        val findings = mock(CollusionFindingRepository::class.java)
        val members = mock(AccountLinkClusterMemberRepository::class.java)

        val service = CollusionHoldService(findings, members, CollusionProperties(), off)

        assertThat(service.isUnderReview(1L)).isFalse()

        verifyNoInteractions(findings)
        verifyNoInteractions(members)
    }

    @Test
    fun `a staked game may be played without a camera again`() {
        // Mandatory recording is prevention, not detection — but it is still a
        // refusal a player runs into, so it belongs behind the switch. The rule
        // itself ships off (EG-639), so it is turned on here — otherwise this
        // would pass without the kill switch doing anything.
        val policy = RecordingPolicy(RecordingProperties(enforceForStakes = true), off)

        assertThat(policy.isRequiredFor(BigDecimal.TEN)).isFalse()

        // And the refusal itself stops firing, which is what the player notices.
        policy.requireRecordingFor(BigDecimal.TEN, isRecordable = false)
    }

    @Test
    fun `the backfill stops queueing games for the detector`() {
        val repository = mock(GameAnalysisRepository::class.java)

        val service =
            GameAnalysisBackfillService(
                gameAnalysisRepository = repository,
                autoService = mock(GameAnalysisAutoService::class.java),
                properties = AnalysisProperties(enabled = true),
                auto = AnalysisAutoProperties(),
                antiCheat = off,
            )

        assertThat(service.sweep()).isZero()

        verifyNoInteractions(repository)
    }

    @Test
    fun `a concluded game is no longer eligible for the automatic pass`() {
        val service =
            GameAnalysisAutoService(
                gameAnalysisRepository = mock(GameAnalysisRepository::class.java),
                gameAnalysisService = mock(com.playchess2earn.chess.analysis.GameAnalysisService::class.java),
                properties = AnalysisProperties(enabled = true),
                auto = AnalysisAutoProperties(),
                antiCheat = off,
                analysisExecutor = mock(ThreadPoolTaskExecutor::class.java),
                self = mock(GameAnalysisAutoService::class.java),
            )

        val event =
            com.playchess2earn.chess.shared.event.GameConcludedEvent(
                gameId = "g1",
                roundNumber = 1,
                variant = com.playchess2earn.chess.shared.chess.GameVariant.CLASSIC,
                staked = true,
                plies = 60,
            )

        assertThat(service.isEligible(event)).isFalse()
    }
}
