package com.playchess2earn.chess.trophy

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.*


class TrophyQueryServiceTest {

    private val userRepository = mock(UserRepository::class.java)
    private val trophyProgressRepository = mock(TrophyProgressRepository::class.java)
    private val trophyService = mock(TrophyService::class.java)

    private val service = TrophyQueryService(
        userRepository = userRepository,
        trophyProgressRepository = trophyProgressRepository,
        trophyService = trophyService,
        props = TrophyProperties(ttl = Duration.ofHours(6)),
    )

    private val user = User(
        id = 7,
        email = "u7@example.com",
        nickname = "u7",
        roles = listOf(UserRole.USER),
    )

    init {
        given(userRepository.findById(7)).willReturn(Optional.of(user))
    }

    private fun fullSet(computedAt: Date?, have: Long = 1) = TrophyCatalog.ALL.map {
        TrophyProgress(user = user, key = it.key, have = have, computedAt = computedAt)
    }

    private fun hoursAgo(h: Long): Date = Date.from(Instant.now().minus(h, ChronoUnit.HOURS))

    @Test
    fun servesStoredRowsWithoutRecomputingWhileTheyAreFresh() {
        given(trophyProgressRepository.findAllByUserId(7)).willReturn(fullSet(hoursAgo(1), have = 42))

        val result = service.getTrophies(7)

        assertThat(result.first { it.key == TrophyKey.MARATHON }.have).isEqualTo(42)
        // The whole point of the cache: a warm read is one select.
        verify(trophyService, never()).recompute(user)
    }

    @Test
    fun recomputesWhenTheUserHasNoRowsYet() {
        // Indistinguishable from stale, which is what lets a never-viewed user
        // materialise lazily instead of needing a backfill.
        given(trophyProgressRepository.findAllByUserId(7)).willReturn(emptyList())
        given(trophyService.recompute(user)).willReturn(fullSet(Date()))

        service.getTrophies(7)

        verify(trophyService).recompute(user)
    }

    @Test
    fun recomputesWhenTheRowsAreOlderThanTheTtl() {
        given(trophyProgressRepository.findAllByUserId(7)).willReturn(fullSet(hoursAgo(7)))
        given(trophyService.recompute(user)).willReturn(fullSet(Date()))

        service.getTrophies(7)

        verify(trophyService).recompute(user)
    }

    @Test
    fun recomputesWhenAFinishedGameMarkedTheRowsStale() {
        given(trophyProgressRepository.findAllByUserId(7)).willReturn(fullSet(computedAt = null))
        given(trophyService.recompute(user)).willReturn(fullSet(Date()))

        service.getTrophies(7)

        verify(trophyService).recompute(user)
    }

    @Test
    fun recomputesWhenOnlySomeTrophiesHaveRows() {
        // A partial set means the catalog grew since the last recompute.
        given(trophyProgressRepository.findAllByUserId(7))
            .willReturn(fullSet(hoursAgo(1)).take(3))
        given(trophyService.recompute(user)).willReturn(fullSet(Date()))

        service.getTrophies(7)

        verify(trophyService).recompute(user)
    }

    @Test
    fun alwaysReturnsEveryTrophyInCatalogOrder() {
        given(trophyProgressRepository.findAllByUserId(7)).willReturn(fullSet(hoursAgo(1)))

        val result = service.getTrophies(7)

        assertThat(result.map { it.key }).isEqualTo(TrophyCatalog.ALL.map { it.key })
    }

    @Test
    fun reportsLockedTrophiesRatherThanOmittingThem() {
        // Omitting them would make the tab's per-category counts wrong.
        given(trophyProgressRepository.findAllByUserId(7)).willReturn(fullSet(hoursAgo(1)))

        val result = service.getTrophies(7)

        val locked = result.filter { it.lock != null }.map { it.key }

        assertThat(locked).contains(TrophyKey.DEBUT, TrophyKey.HIGH_ROLLER, TrophyKey.GIANT_KILLER)
    }

    @Test
    fun mergesTheStoredPerUserLockOnTopOfTheCatalog() {
        val rows = TrophyCatalog.ALL.map {
            TrophyProgress(
                user = user,
                key = it.key,
                have = 0,
                lockReason = if (it.key == TrophyKey.JUROR) TrophyLock.MODERATOR_ONLY else null,
                computedAt = hoursAgo(1),
            )
        }

        given(trophyProgressRepository.findAllByUserId(7)).willReturn(rows)

        val juror = service.getTrophies(7).first { it.key == TrophyKey.JUROR }

        assertThat(juror.lock).isEqualTo(TrophyLock.MODERATOR_ONLY)
    }

    @Test
    fun carriesTheCatalogRulesThroughToTheDto() {
        given(trophyProgressRepository.findAllByUserId(7)).willReturn(fullSet(hoursAgo(1)))

        val climber = service.getTrophies(7).first { it.key == TrophyKey.CLIMBER }
        val definition = TrophyCatalog.of(TrophyKey.CLIMBER)

        assertThat(climber.tiers).isEqualTo(definition.tiers)
        assertThat(climber.xp).isEqualTo(definition.xp)
        assertThat(climber.rarity).isEqualTo(definition.rarity)
        assertThat(climber.category).isEqualTo(definition.category)
    }
}
