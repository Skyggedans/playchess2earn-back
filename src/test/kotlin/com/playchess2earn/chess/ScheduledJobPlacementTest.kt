package com.playchess2earn.chess

import com.playchess2earn.chess.collusion.CollusionScanSchedule
import com.playchess2earn.chess.game.GameSchedule
import com.playchess2earn.chess.lobby.MatchmakingSchedule
import com.playchess2earn.chess.puzzle.PuzzleSchedule
import com.playchess2earn.chess.shared.config.SchedulingConfig
import com.playchess2earn.chess.shared.web.SessionPresence
import com.playchess2earn.chess.tournament.TournamentSchedule
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.scheduling.annotation.Scheduled
import java.lang.reflect.Method
import kotlin.reflect.jvm.javaMethod

/**
 * Which `@Scheduled` job runs on which scheduler (EG-520).
 *
 * The realtime scheduler is for the jobs a second matters to: the game sweeps
 * that flag, void and forfeit, the expiry ticks of matchmaking and puzzles,
 * the arena's ticks and the presence sweep that finds a dead replica's
 * players. Nothing slow may join them there -- a job that waits on the
 * network or reads thousands of rows belongs on the shared pool, where it
 * holds one thread of several and no game clock.
 */
class ScheduledJobPlacementTest {
    @Test
    fun `the jobs a second matters to run on the realtime scheduler`() {
        assertThat(REALTIME).allSatisfy { method ->
            assertThat(method.getAnnotation(Scheduled::class.java)?.scheduler)
                .describedAs("scheduler of %s.%s", method.declaringClass.simpleName, method.name)
                .isEqualTo(SchedulingConfig.REALTIME_SCHEDULER)
        }
    }

    @Test
    fun `every other job runs on the shared pool`() {
        val scheduled = scheduledMethods()

        // The scan must see the realtime jobs too, or the rule below passes on nothing.
        assertThat(scheduled).containsAll(REALTIME)

        assertThat(scheduled - REALTIME.toSet()).isNotEmpty().allSatisfy { method ->
            assertThat(method.getAnnotation(Scheduled::class.java).scheduler)
                .describedAs("scheduler of %s.%s", method.declaringClass.simpleName, method.name)
                .isEmpty()
        }
    }

    @Test
    fun `the collusion scan never starts with the boot`() {
        // It reads every account and runs for minutes on a large database; at
        // every deploy it took the one scheduler thread for five of them.
        val scan = CollusionScanSchedule::runScan.javaMethod!!.getAnnotation(Scheduled::class.java)

        assertThat(scan.initialDelay > 0 || scan.initialDelayString.isNotBlank()).isTrue()
    }

    private fun scheduledMethods(): List<Method> =
        production
            .flatMap { it.methods }
            .filter { it.isAnnotatedWith(Scheduled::class.java) }
            .map { it.reflect() as Method }

    private companion object {
        val REALTIME: List<Method> =
            listOf(
                GameSchedule::clockReconciler,
                GameSchedule::gameTimersChecker,
                GameSchedule::disconnectDeadlineChecker,
                GameSchedule::captureDeadlineChecker,
                GameSchedule::firstMoveDeadlineChecker,
                MatchmakingSchedule::expirePairings,
                PuzzleSchedule::expireDeadlines,
                TournamentSchedule::tickArena,
                TournamentSchedule::tickLifecycle,
                SessionPresence::sweep,
            ).map { it.javaMethod!! }

        val production: JavaClasses =
            ClassFileImporter()
                .withImportOption(ImportOption.DoNotIncludeTests())
                .importPackages("com.playchess2earn.chess")
    }
}
