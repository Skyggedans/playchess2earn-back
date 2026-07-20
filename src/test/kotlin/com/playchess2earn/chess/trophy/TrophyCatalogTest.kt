package com.playchess2earn.chess.trophy

import com.playchess2earn.chess.shared.chess.GameVariant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test


/**
 * The catalog is a data table, so these are the tests that stop a typo in a tier
 * or an XP value from shipping — nothing downstream would notice one.
 */
class TrophyCatalogTest {

    @Test
    fun definesEveryKeyExactlyOnce() {
        assertThat(TrophyCatalog.ALL.map { it.key })
            .containsExactlyInAnyOrderElementsOf(TrophyKey.entries)
            .doesNotHaveDuplicates()
    }

    @Test
    fun everyTrophyHasThreeTiersAndThreeRewards() {
        TrophyCatalog.ALL.forEach { d ->
            assertThat(d.tiers).describedAs("%s tiers", d.key).hasSize(3)
            assertThat(d.xp).describedAs("%s xp", d.key).hasSize(3)
        }
    }

    @Test
    fun tieredTargetsAscendSoBronzeIsNeverHarderThanGold() {
        TrophyCatalog.ALL.filterNot { it.single }.forEach { d ->
            assertThat(d.tiers)
                .describedAs("%s tiers ascend", d.key)
                .isSorted()
                .doesNotHaveDuplicates()
        }
    }

    @Test
    fun singleTrophiesAreBinary() {
        TrophyCatalog.ALL.filter { it.single }.forEach { d ->
            // One target repeated, and only bronze pays — a single trophy has no
            // silver or gold to reach, and the client's tier arithmetic relies
            // on the zero XP to stop crediting the upper tiers.
            assertThat(d.tiers.distinct()).describedAs("%s targets", d.key).hasSize(1)
            assertThat(d.xp[1]).describedAs("%s silver xp", d.key).isZero()
            assertThat(d.xp[2]).describedAs("%s gold xp", d.key).isZero()
        }
    }

    @Test
    fun tieredTrophiesRewardEveryTier() {
        TrophyCatalog.ALL.filterNot { it.single }.forEach { d ->
            assertThat(d.xp).describedAs("%s xp", d.key).allMatch { it > 0 }
        }
    }

    @Test
    fun locksExactlyTheTrophiesWhoseDataDoesNotExistYet() {
        val locked = TrophyCatalog.ALL.filter { it.lock != null }.map { it.key }

        assertThat(locked).containsExactlyInAnyOrder(
            // No tournament module exists.
            TrophyKey.DEBUT,
            TrophyKey.PODIUM,
            TrophyKey.CHAMPION,
            // No wallet exists; MoneyService is a stub.
            TrophyKey.HIGH_ROLLER,
            TrophyKey.COMEBACK,
            // Pre-game ratings are unrecoverable while rating_history has no
            // round number and games.*_rating_delta accumulates across rounds.
            TrophyKey.GIANT_KILLER,
        )
    }

    @Test
    fun jurorIsNotStaticallyLockedBecauseItsLockDependsOnTheUser() {
        assertThat(TrophyCatalog.of(TrophyKey.JUROR).lock).isNull()
    }

    @Test
    fun allRoundersGoldIsReachable() {
        // The mockup asked for 13 variants; there are only nine in existence, so
        // gold would have been unreachable by construction.
        assertThat(TrophyCatalog.of(TrophyKey.ALL_ROUNDER).tiers.last())
            .isLessThanOrEqualTo(GameVariant.entries.size.toLong())
    }

    @Test
    fun exposesEveryKeyThroughOf() {
        TrophyKey.entries.forEach { key ->
            assertThat(TrophyCatalog.of(key).key).isEqualTo(key)
        }
    }
}
