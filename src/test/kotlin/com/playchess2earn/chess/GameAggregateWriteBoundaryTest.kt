package com.playchess2earn.chess

import com.playchess2earn.chess.analysis.AnalysisService
import com.playchess2earn.chess.crypto.CryptoWithdrawalRowLockImpl
import com.playchess2earn.chess.game.Game
import com.playchess2earn.chess.game.GameRepository
import com.playchess2earn.chess.game.GameRound
import com.playchess2earn.chess.game.GameRoundRepository
import com.playchess2earn.chess.game.GameService
import com.playchess2earn.chess.game.RoundAnnulmentService
import com.playchess2earn.chess.livekit.RecordingService
import com.playchess2earn.chess.lobby.LobbyRowLockImpl
import com.playchess2earn.chess.money.BonusGrantRowLockImpl
import com.playchess2earn.chess.promotion.PromotionRowLockImpl
import com.playchess2earn.chess.sponsor.SponsorMissionRowLockImpl
import com.playchess2earn.chess.sponsor.SponsorRowLockImpl
import com.playchess2earn.chess.tournament.TournamentRowLockImpl
import com.playchess2earn.chess.tribunal.TribunalCaseRowLockImpl
import com.playchess2earn.chess.user.UserRowRefreshImpl
import com.tngtech.archunit.base.DescribedPredicate
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.domain.JavaMethod
import com.tngtech.archunit.core.domain.JavaMethodCall
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import jakarta.persistence.Column
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.lang.reflect.Field
import java.util.regex.Pattern

/**
 * A `games` row is written in exactly two ways: `GameService.saveGame`, or a
 * targeted `@Modifying` query on `GameRepository`. Nothing else.
 *
 * `Game` is an immutable snapshot that is copied and merged back whole. Two
 * incidents came from writing it any other way: the analysis service merged a
 * loaded snapshot over a board that had moved and lost the move (44b8ce3), and a
 * copy computed for a score was thrown away inside `also {}` (b2cf112 — that one
 * is now a compile error, see the return-value checker in build.gradle.kts).
 * `saveGame` is the funnel every write must pass through because it is where the
 * games_cache `@CachePut`, the flush, the round sync and the post-conclusion
 * credits live; a `repository.save` elsewhere bypasses all of them silently.
 *
 * Checked on bytecode with ArchUnit (already on the classpath: it is the engine
 * under Spring Modulith's `ModularityTests`), so a call inside a lambda or an
 * inlined block counts, and Kotlin syntax drift cannot hide one. One thing it
 * cannot see, by design: the cascade in `saveGame`'s merge that carries the
 * snapshot's child rows along with it. The move side data that cascade used
 * to overwrite (evaluation, video offset) is not updatable through `GameMove`
 * any more, and its two writers use targeted updates instead of editing
 * managed rows (EG-457).
 */
class GameAggregateWriteBoundaryTest {
    @Test
    fun `no production class hands a Game to the repository`() {
        noClasses()
            .should()
            .callMethod(GameRepository::class.java, "save", Any::class.java)
            .orShould()
            .callMethod(GameRepository::class.java, "saveAndFlush", Any::class.java)
            .orShould()
            .callMethod(GameRepository::class.java, "saveAll", Iterable::class.java)
            .orShould()
            .callMethod(GameRepository::class.java, "saveAllAndFlush", Iterable::class.java)
            .orShould()
            .callMethod(GameRepository::class.java, "delete", Any::class.java)
            .orShould()
            .callMethod(GameRepository::class.java, "deleteById", Any::class.java)
            .orShould()
            .callMethod(GameRepository::class.java, "deleteAll")
            .orShould()
            .callMethod(GameRepository::class.java, "flush")
            .because(
                "a Game row is written by GameService.saveGame (games_cache @CachePut, flush, round sync) " +
                    "or by a targeted @Modifying query on GameRepository; a save of a loaded snapshot " +
                    "overwrote committed columns (44b8ce3)",
            )
            .check(production)
    }

    @Test
    fun `only GameService holds the EntityManager`() {
        // Covers a persist/merge of a Game through anyone else's EntityManager.
        // GameService's nested and synthetic classes (Companion, the outcome data
        // classes, inlined lambdas) are part of it and stay allowed. So are the
        // lobby's, the tribunal case's, the brand's, the mission's, the
        // withdrawal's, the tournament's, the promotion's and the bonus
        // grant's row locks and the users row re-read, which only read
        // through it — see the tests below.
        noClasses()
            .that()
            .haveNameNotMatching(Pattern.quote(GameService::class.java.name) + "(\\$.*)?")
            .and()
            .doNotHaveFullyQualifiedName(LobbyRowLockImpl::class.java.name)
            .and()
            .doNotHaveFullyQualifiedName(UserRowRefreshImpl::class.java.name)
            .and()
            .doNotHaveFullyQualifiedName(TribunalCaseRowLockImpl::class.java.name)
            .and()
            .doNotHaveFullyQualifiedName(SponsorRowLockImpl::class.java.name)
            .and()
            .doNotHaveFullyQualifiedName(SponsorMissionRowLockImpl::class.java.name)
            .and()
            .doNotHaveFullyQualifiedName(CryptoWithdrawalRowLockImpl::class.java.name)
            .and()
            .doNotHaveFullyQualifiedName(TournamentRowLockImpl::class.java.name)
            .and()
            .doNotHaveFullyQualifiedName(PromotionRowLockImpl::class.java.name)
            .and()
            .doNotHaveFullyQualifiedName(BonusGrantRowLockImpl::class.java.name)
            .should()
            .dependOnClassesThat()
            .haveFullyQualifiedName(EntityManager::class.java.name)
            .because("persist/merge of a Game happens in GameService.saveGame and nowhere else")
            .check(production)
    }

    /**
     * The one other holder, and why it may hold it: a waiting board has to be
     * locked before it is read, and read again even when the persistence
     * context already has it (EG-507) — neither of which a repository query can
     * do. It may find, lock and refresh. A merge or a persist through it would
     * be a second way to write a row, which is what the rule above closes.
     */
    @Test
    fun `the lobby's row lock only finds, locks and refreshes`() {
        val reads = setOf("find", "lock", "refresh")

        classes()
            .that()
            .haveFullyQualifiedName(LobbyRowLockImpl::class.java.name)
            .should()
            .onlyCallMethodsThat(
                DescribedPredicate.describe<JavaMethod>("are not EntityManager's, or are one of $reads") {
                    it.owner.name != EntityManager::class.java.name || it.name in reads
                },
            ).check(production)

        // Not vacuous: the class is in the import and takes the lock it exists for.
        val calls =
            production
                .get(LobbyRowLockImpl::class.java)
                .methodCallsFromSelf
                .filter { it.targetOwner.name == EntityManager::class.java.name }
                .map { it.name }

        assertThat(calls).contains("lock", "refresh")
    }

    /**
     * Another holder for the same reason as the lobby's: a tribunal case has
     * to be locked before a vote or the timeout sweep counts it, and read
     * again even when the persistence context already has it (EG-531). It may
     * find, lock and refresh, and nothing else.
     */
    @Test
    fun `the tribunal case's row lock only finds, locks and refreshes`() {
        val reads = setOf("find", "lock", "refresh")

        classes()
            .that()
            .haveFullyQualifiedName(TribunalCaseRowLockImpl::class.java.name)
            .should()
            .onlyCallMethodsThat(
                DescribedPredicate.describe<JavaMethod>("are not EntityManager's, or are one of $reads") {
                    it.owner.name != EntityManager::class.java.name || it.name in reads
                },
            ).check(production)

        // Not vacuous: the class is in the import and takes the lock it exists for.
        val calls =
            production
                .get(TribunalCaseRowLockImpl::class.java)
                .methodCallsFromSelf
                .filter { it.targetOwner.name == EntityManager::class.java.name }
                .map { it.name }

        assertThat(calls).contains("lock", "refresh")
    }

    /**
     * Another holder for the same reason as the lobby's: a brand's row has to
     * be locked before anything that writes one of its campaigns reads the
     * campaign, and read again even when the persistence context already has
     * it (EG-605). It may find, lock and refresh, and nothing else.
     */
    @Test
    fun `the sponsor's row lock only finds, locks and refreshes`() {
        val reads = setOf("find", "lock", "refresh")

        classes()
            .that()
            .haveFullyQualifiedName(SponsorRowLockImpl::class.java.name)
            .should()
            .onlyCallMethodsThat(
                DescribedPredicate.describe<JavaMethod>("are not EntityManager's, or are one of $reads") {
                    it.owner.name != EntityManager::class.java.name || it.name in reads
                },
            ).check(production)

        // Not vacuous: the class is in the import and takes the lock it exists for.
        val calls =
            production
                .get(SponsorRowLockImpl::class.java)
                .methodCallsFromSelf
                .filter { it.targetOwner.name == EntityManager::class.java.name }
                .map { it.name }

        assertThat(calls).contains("lock", "refresh")
    }

    /**
     * Another holder for the same reason as the brand's: a mission has to be
     * locked before the claim collecting from it writes its own claim row, in
     * the order the campaign's close takes the two in (EG-624), and read again
     * even when the persistence context already has it. It may find, lock and
     * refresh, and nothing else.
     */
    @Test
    fun `the mission's row lock only finds, locks and refreshes`() {
        val reads = setOf("find", "lock", "refresh")

        classes()
            .that()
            .haveFullyQualifiedName(SponsorMissionRowLockImpl::class.java.name)
            .should()
            .onlyCallMethodsThat(
                DescribedPredicate.describe<JavaMethod>("are not EntityManager's, or are one of $reads") {
                    it.owner.name != EntityManager::class.java.name || it.name in reads
                },
            ).check(production)

        // Not vacuous: the class is in the import and takes the lock it exists for.
        val calls =
            production
                .get(SponsorMissionRowLockImpl::class.java)
                .methodCallsFromSelf
                .filter { it.targetOwner.name == EntityManager::class.java.name }
                .map { it.name }

        assertThat(calls).contains("lock", "refresh")
    }

    /**
     * Another holder for the same reason: a withdrawal has to be locked before
     * an approve, a reject or the clock's release checks its status, and read
     * again even when the persistence context already has it (EG-581). It may
     * find, lock and refresh, and nothing else.
     */
    @Test
    fun `the withdrawal's row lock only finds, locks and refreshes`() {
        val reads = setOf("find", "lock", "refresh")

        classes()
            .that()
            .haveFullyQualifiedName(CryptoWithdrawalRowLockImpl::class.java.name)
            .should()
            .onlyCallMethodsThat(
                DescribedPredicate.describe<JavaMethod>("are not EntityManager's, or are one of $reads") {
                    it.owner.name != EntityManager::class.java.name || it.name in reads
                },
            ).check(production)

        // Not vacuous: the class is in the import and takes the lock it exists for.
        val calls =
            production
                .get(CryptoWithdrawalRowLockImpl::class.java)
                .methodCallsFromSelf
                .filter { it.targetOwner.name == EntityManager::class.java.name }
                .map { it.name }

        assertThat(calls).contains("lock", "refresh")
    }

    /**
     * The promotions engine's three locks (EG-815): a campaign before a cash
     * prize is issued against its budget, a participant before a pawn is
     * spent, an attempt before it moves. It may find, lock and refresh.
     */
    @Test
    fun `the promotion row locks only find, lock and refresh`() {
        assertOnlyFindsLocksAndRefreshes(PromotionRowLockImpl::class.java)
    }

    /** A bonus grant before a stake is counted against it (EG-815). */
    @Test
    fun `the bonus grant's row lock only finds, locks and refreshes`() {
        assertOnlyFindsLocksAndRefreshes(BonusGrantRowLockImpl::class.java)
    }

    private fun assertOnlyFindsLocksAndRefreshes(type: Class<*>) {
        val reads = setOf("find", "lock", "refresh")

        classes()
            .that()
            .haveFullyQualifiedName(type.name)
            .should()
            .onlyCallMethodsThat(
                DescribedPredicate.describe<JavaMethod>("are not EntityManager's, or are one of $reads") {
                    it.owner.name != EntityManager::class.java.name || it.name in reads
                },
            ).check(production)

        // Not vacuous: the class is in the import and takes the lock it exists for.
        val calls =
            production
                .get(type)
                .methodCallsFromSelf
                .filter { it.targetOwner.name == EntityManager::class.java.name }
                .map { it.name }

        assertThat(calls).contains("lock", "refresh")
    }

    /**
     * Another holder for the same reason: a tournament has to be locked before
     * a withdrawal or a cancellation reads what it still holds, and read again
     * even when the persistence context already has it (EG-625). It may find,
     * lock and refresh, and nothing else.
     */
    @Test
    fun `the tournament's row lock only finds, locks and refreshes`() {
        val reads = setOf("find", "lock", "refresh")

        classes()
            .that()
            .haveFullyQualifiedName(TournamentRowLockImpl::class.java.name)
            .should()
            .onlyCallMethodsThat(
                DescribedPredicate.describe<JavaMethod>("are not EntityManager's, or are one of $reads") {
                    it.owner.name != EntityManager::class.java.name || it.name in reads
                },
            ).check(production)

        // Not vacuous: the class is in the import and takes the lock it exists for.
        val calls =
            production
                .get(TournamentRowLockImpl::class.java)
                .methodCallsFromSelf
                .filter { it.targetOwner.name == EntityManager::class.java.name }
                .map { it.name }

        assertThat(calls).contains("lock", "refresh")
    }

    /**
     * The third holder: a settlement writes the headline as one column and
     * then has the lobby's seats read their row again, so the ending frame and
     * games_cache carry it (EG-508) — a refresh, which a repository query
     * cannot do. It may ask whether it holds a user, find one and refresh it.
     */
    @Test
    fun `the users row re-read only finds and refreshes`() {
        val reads = setOf("contains", "find", "refresh")

        classes()
            .that()
            .haveFullyQualifiedName(UserRowRefreshImpl::class.java.name)
            .should()
            .onlyCallMethodsThat(
                DescribedPredicate.describe<JavaMethod>("are not EntityManager's, or are one of $reads") {
                    it.owner.name != EntityManager::class.java.name || it.name in reads
                },
            ).check(production)

        // Not vacuous: the class is in the import and re-reads what it exists for.
        val calls =
            production
                .get(UserRowRefreshImpl::class.java)
                .methodCallsFromSelf
                .filter { it.targetOwner.name == EntityManager::class.java.name }
                .map { it.name }

        assertThat(calls).contains("refresh")
    }

    @Test
    fun `the scan actually reaches the one allowed writer`() {
        // A guard that quietly matches nothing is worse than no guard: an ArchUnit
        // rule passes on an empty import, so pin that the import holds the writer
        // and that the writer really does persist and merge.
        classes()
            .that()
            .haveFullyQualifiedName(GameService::class.java.name)
            .should()
            .callMethod(EntityManager::class.java, "merge", Any::class.java)
            .andShould()
            .callMethod(EntityManager::class.java, "persist", Any::class.java)
            .check(production)

        assertThat(production.contain(GameAggregateWriteBoundaryTest::class.java)).isFalse()
    }

    @Test
    fun `a targeted Game update flushes before and clears after`() {
        // The escape hatch the rule above permits must not lose the entity edits
        // made before it, nor leave a snapshot in the context that a later merge
        // would write back over it — 44b8ce3 relied on both. Scoped to `update Game`
        // queries: a future targeted update of a child row next to lazy
        // associations must not be forced to clear. One that sets only columns
        // Game cannot update has no snapshot to fear -- no merge writes those --
        // and may leave the context alone (the rematch's clear, EG-548).
        val gameUpdates =
            GameRepository::class.java.methods
                .filter { it.isAnnotationPresent(Modifying::class.java) }
                .filter { it.getAnnotation(Query::class.java)?.value?.trimStart()?.startsWith("update Game ") == true }
        val readOnly =
            Game::class.java.declaredFields
                .filter { it.getAnnotation(Column::class.java)?.updatable == false }
                .map { it.name }
                .toSet()

        assertThat(gameUpdates).hasSizeGreaterThanOrEqualTo(3)

        val offenders =
            gameUpdates
                .filterNot {
                    val modifying = it.getAnnotation(Modifying::class.java)
                    val sets = setColumns(it.getAnnotation(Query::class.java).value)

                    modifying.flushAutomatically && (modifying.clearAutomatically || (sets.isNotEmpty() && readOnly.containsAll(sets)))
                }
                .map { it.name }

        assertThat(offenders)
            .`as`("a bulk UPDATE of games must flush pending edits first and drop the now-stale snapshots")
            .isEmpty()
    }

    /**
     * A `game_rounds` row is written whole only by GameService, inside the
     * game's own transactions: with the games row, from a round read with its
     * game. Anything else writes one column at a time, by a targeted
     * `@Modifying` query on GameRoundRepository (EG-519). The live evaluation,
     * the recording start and a verdict's annulment each saved a round they
     * had read, and put it back as read over a resignation, a timeout or a
     * rematch that had committed since. Setting a column the entity cannot
     * update writes nothing, so that stays allowed (the annulment tells the
     * round it read).
     */
    @Test
    fun `no production class but GameService writes a GameRound whole`() {
        noClasses()
            .that()
            .haveNameNotMatching(Pattern.quote(GameService::class.java.name) + "(\\$.*)?")
            .should()
            .callMethod(GameRoundRepository::class.java, "save", Any::class.java)
            .orShould()
            .callMethod(GameRoundRepository::class.java, "saveAndFlush", Any::class.java)
            .orShould()
            .callMethod(GameRoundRepository::class.java, "saveAll", Iterable::class.java)
            .orShould()
            .callMethod(GameRoundRepository::class.java, "saveAllAndFlush", Iterable::class.java)
            .orShould()
            .callMethodWhere(setsAnUpdatableRoundColumn)
            .because(
                "a round saved whole from a copy read before the game's own write committed puts that " +
                    "write back out (EG-519); outside GameService, write the column by a targeted update",
            ).check(production)
    }

    @Test
    fun `the round rule reaches the writers it is about`() {
        // Not vacuous: GameService writes rounds whole, and the three writers the
        // rule keeps out are in the import, writing their columns by targeted updates.
        val fromGameService = production.get(GameService::class.java).methodCallsFromSelf

        assertThat(fromGameService.filter { it.targetOwner.name == GameRoundRepository::class.java.name }.map { it.name })
            .contains("save")
        assertThat(fromGameService.filter { setsAnUpdatableRoundColumn.test(it) }.map { it.name })
            .contains("setStatus", "setWinnerSide", "setStakeAmount", "setWhiteRatingDelta")

        mapOf(
            AnalysisService::class.java to "updateEvaluation",
            RecordingService::class.java to "updateRecordingStartedAt",
            RoundAnnulmentService::class.java to "markAnnulled",
        ).forEach { (writer, update) ->
            assertThat(
                production
                    .get(writer)
                    .methodCallsFromSelf
                    .filter { it.targetOwner.name == GameRoundRepository::class.java.name }
                    .map { it.name },
            ).`as`(writer.simpleName).contains(update)
        }
    }

    /**
     * `updatable = false` is silent: a column the entity cannot update, with
     * nothing else writing it, is simply never written again. So each one has
     * its targeted update.
     */
    @Test
    fun `every round column the entity cannot update has a targeted update that does`() {
        val readOnly =
            GameRound::class.java.declaredFields
                .filter { it.getAnnotation(Column::class.java)?.updatable == false }
                .map { it.name }
        val updates =
            GameRoundRepository::class.java.methods
                .filter { it.isAnnotationPresent(Modifying::class.java) }
                .mapNotNull { it.getAnnotation(Query::class.java)?.value }

        assertThat(readOnly).contains("evaluationCp", "recordingStartedAt", "annulledByCaseId")
        assertThat(readOnly.filterNot { column -> updates.any { "r.$column =" in it } })
            .`as`("round columns not updatable through GameRound that no targeted update writes")
            .isEmpty()
    }

    /**
     * The same for the games row (EG-548). Its live evaluation is the analysis
     * listener's, written by a targeted update that leaves the version alone,
     * so a command that read the game before it committed merged the old
     * evaluation back over it. Not updatable through `Game`, it is written
     * only by its targeted updates: the listener's, and the rematch's clear.
     */
    @Test
    fun `every games column the entity cannot update has a targeted update that does`() {
        val readOnly =
            Game::class.java.declaredFields
                .filter { it.getAnnotation(Column::class.java)?.updatable == false }
                .map { it.name }
        val updates =
            GameRepository::class.java.methods
                .filter { it.isAnnotationPresent(Modifying::class.java) }
                .mapNotNull { it.getAnnotation(Query::class.java)?.value }

        assertThat(readOnly).contains("evaluationCp", "evaluationMate", "evaluationDepth", "evaluationBestMove", "evaluationEngine")
        assertThat(readOnly).contains(*SERIES_SCORE)
        assertThat(readOnly.filterNot { column -> updates.any { "g.$column =" in it } })
            .`as`("games columns not updatable through Game that no targeted update writes")
            .isEmpty()
    }

    /**
     * The series score is the rounds' (EG-445), and is counted where it is
     * written (EG-549). A command's copy carries the score it read; merged back
     * whole, it put that score back over a fair-play verdict's recount, and a
     * recount from rounds read before a round was decided wrote a score
     * without it. So the two columns are not updatable through `Game` (above),
     * the one update that writes them counts the rounds in the statement, and
     * whoever calls it holds the row first ([GameRepository.lockRow]): a
     * recount that waited for the row would count the rounds as they were
     * before the write it waited for.
     */
    @Test
    fun `the series score is written only by its recount from the rounds, under the row's lock`() {
        val writers =
            GameRepository::class.java.methods
                .filter { it.isAnnotationPresent(Modifying::class.java) }
                .filter { method ->
                    val query = method.getAnnotation(Query::class.java)?.value.orEmpty()

                    SERIES_SCORE.any { "g.$it =" in query }
                }

        assertThat(writers.map { it.name }).containsExactly("recountSeriesScore")
        assertThat(writers.single().getAnnotation(Query::class.java).value).contains("from GameRound r")

        val recounters =
            production.filter { type ->
                type.methodCallsFromSelf.any { it.targetOwner.name == GameRepository::class.java.name && it.name == "recountSeriesScore" }
            }

        // Not vacuous: the save and the verdict both recount.
        assertThat(recounters.map { it.name }).contains(GameService::class.java.name, RoundAnnulmentService::class.java.name)

        recounters.forEach { type ->
            assertThat(type.methodCallsFromSelf.filter { it.targetOwner.name == GameRepository::class.java.name }.map { it.name })
                .`as`("${type.simpleName} recounts the series score, so it takes the row's lock")
                .contains("lockRow")
        }
    }

    private companion object {
        /** The series score's two columns on `Game`. */
        val SERIES_SCORE = arrayOf("whitePlayerScore", "blackPlayerScore")

        /** A call of a GameRound setter whose column the entity does update. */
        val setsAnUpdatableRoundColumn: DescribedPredicate<JavaMethodCall> =
            DescribedPredicate.describe("set a column GameRound updates") { call ->
                call.targetOwner.isAssignableTo(GameRound::class.java) &&
                    call.name.startsWith("set") &&
                    roundField(call.name.removePrefix("set").replaceFirstChar { it.lowercase() })
                        ?.getAnnotation(Column::class.java)
                        ?.updatable != false
            }

        /** The columns an `update Game g set … where …` query sets; a subquery in its `set` has a `where` of its own. */
        fun setColumns(query: String): Set<String> =
            Regex("\\bg\\.(\\w+)\\s*=")
                .findAll(query.substringAfter(" set ").substringBeforeLast(" where "))
                .map { it.groupValues[1] }
                .toSet()

        fun roundField(name: String): Field? =
            generateSequence<Class<*>>(GameRound::class.java) { it.superclass }
                .firstNotNullOfOrNull { type -> type.declaredFields.firstOrNull { it.name == name } }

        val production: JavaClasses =
            ClassFileImporter()
                .withImportOption(ImportOption.DoNotIncludeTests())
                .importPackages("com.playchess2earn.chess")
    }
}
