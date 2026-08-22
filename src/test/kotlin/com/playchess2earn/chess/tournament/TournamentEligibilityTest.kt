package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/**
 * The entry rules, tested without a database — [TournamentEligibility] is pure
 * on purpose so the join guard and the "Who can play" popover can be proved to
 * agree on every boundary.
 */
class TournamentEligibilityTest {
    private val now: Instant = Instant.parse("2026-08-03T18:00:00Z")

    @Test
    fun anUnrestrictedTournamentAdmitsAnyoneWhoIsNotLockedOrBanded() {
        val result = evaluate(tournament(), entrant())

        assertThat(result.eligible).isTrue()
        // The two platform rules, which every tournament carries whatever the
        // organiser set. Everything else below is opt-in.
        assertThat(result.requirements.map { it.key })
            .containsExactly(
                TournamentRequirementKey.ACCOUNT_NOT_LOCKED,
                TournamentRequirementKey.REPUTATION_BAND,
            )
    }

    @Test
    fun aRestrictedBandAccountFailsTheBandRequirement() {
        val result = evaluate(tournament(), entrant(bandAllowsTournaments = false))

        assertThat(result.eligible).isFalse()
        assertThat(result.requirements.single { it.key == TournamentRequirementKey.REPUTATION_BAND }.met)
            .isFalse()
    }

    /**
     * Unlike MIN_REPUTATION, which only appears when the organiser sets a floor.
     * The band gate is the platform's rule, not the host's, so it is always
     * reported — and the popover that explains a refusal must be able to name it.
     */
    @Test
    fun theBandRequirementIsReportedEvenWhenTheTournamentSetsNoMinimumReputation() {
        val result = evaluate(tournament(), entrant())

        assertThat(result.requirements.map { it.key })
            .contains(TournamentRequirementKey.REPUTATION_BAND)
            .doesNotContain(TournamentRequirementKey.MIN_REPUTATION)
    }

    @Test
    fun aLockedAccountIsRefusedEvenWithNoOtherConditions() {
        val result = evaluate(tournament(), entrant(accountLocked = true))

        assertThat(result.eligible).isFalse()
        assertThat(result.remaining).isEqualTo(1)
    }

    @Test
    fun theMinimumGamesRequirementCarriesTheRawNumbersBehindIt() {
        val result = evaluate(tournament(minGamesPlayed = 20), entrant(gamesPlayed = 12))
        val requirement = result.requirements.single { it.key == TournamentRequirementKey.MIN_GAMES }

        assertThat(requirement.met).isFalse()
        assertThat(requirement.current).isEqualTo(12)
        assertThat(requirement.atLeast).isEqualTo(20)
    }

    @Test
    fun exactlyTheMinimumGamesIsEnough() {
        val result = evaluate(tournament(minGamesPlayed = 20), entrant(gamesPlayed = 20))

        assertThat(result.eligible).isTrue()
    }

    @Test
    fun aRatingRangeIsInclusiveAtBothEnds() {
        val bounded = tournament(ratingMin = 1000, ratingMax = 2000)

        assertThat(evaluate(bounded, entrant(rating = 1000)).eligible).isTrue()
        assertThat(evaluate(bounded, entrant(rating = 2000)).eligible).isTrue()
        assertThat(evaluate(bounded, entrant(rating = 999)).eligible).isFalse()
        assertThat(evaluate(bounded, entrant(rating = 2001)).eligible).isFalse()
    }

    @Test
    fun aHalfOpenRatingRangeOnlyBoundsTheEndItNames() {
        val floorOnly = tournament(ratingMin = 1800)

        assertThat(evaluate(floorOnly, entrant(rating = 3000)).eligible).isTrue()
        assertThat(evaluate(floorOnly, entrant(rating = 1799)).eligible).isFalse()
    }

    @Test
    fun noRatingRequirementIsReportedWhenTheTournamentSetsNoRange() {
        val result = evaluate(tournament(), entrant(rating = 42))

        assertThat(result.requirements.map { it.key }).doesNotContain(TournamentRequirementKey.RATING_RANGE)
    }

    @Test
    fun reputationBelowTheBarIsRefused() {
        val result = evaluate(tournament(minReputation = 80), entrant(reputation = 79))

        assertThat(result.eligible).isFalse()
        assertThat(result.requirements.single { it.key == TournamentRequirementKey.MIN_REPUTATION }.current)
            .isEqualTo(79)
    }

    @Test
    fun clubOnlyAdmitsEveryoneUntilClubsExist() {
        // There is no `club` module. Refusing the whole field would be worse
        // than admitting it, so the term is surfaced and always met.
        val result = evaluate(tournament(clubOnly = true), entrant())

        assertThat(result.requirements.single { it.key == TournamentRequirementKey.CLUB_MEMBER }.met).isTrue()
        assertThat(result.eligible).isTrue()
    }

    @Test
    fun aPaidEntryChecksTheBalanceOnlyWhileTheFeeIsStillOwed() {
        val paid = tournament(prizeModel = TournamentPrizeModel.PAID_ENTRY, entryFee = BigDecimal("10"))

        val notJoined = evaluate(paid, entrant(balanceCovers = false), joined = false)
        val alreadyIn = evaluate(paid, entrant(balanceCovers = false), joined = true)

        assertThat(notJoined.requirements.map { it.key }).contains(TournamentRequirementKey.BALANCE)
        assertThat(notJoined.eligible).isFalse()
        assertThat(alreadyIn.requirements.map { it.key }).doesNotContain(TournamentRequirementKey.BALANCE)
        assertThat(alreadyIn.eligible).isTrue()
    }

    @Test
    fun aFreeTournamentNeverAsksAboutMoney() {
        val result = evaluate(tournament(), entrant(balanceCovers = false))

        assertThat(result.requirements.map { it.key }).doesNotContain(TournamentRequirementKey.BALANCE)
    }

    @Test
    fun recordingConsentIsOnlyAskedForWhenRecordingIsRequired() {
        val optional = tournament(recordingMode = TournamentRecordingMode.OPTIONAL)
        val required = tournament(recordingMode = TournamentRecordingMode.REQUIRED)

        assertThat(evaluate(optional, entrant()).requirements.map { it.key })
            .doesNotContain(TournamentRequirementKey.RECORDING_CONSENT)
        assertThat(evaluate(required, entrant()).requirements.map { it.key })
            .contains(TournamentRequirementKey.RECORDING_CONSENT)
    }

    @Test
    fun lateJoinIsOpenOnlyWhileRunningAndBeforeItsOwnDeadline() {
        val open =
            tournament(status = TournamentStatus.RUNNING, lateJoinUntil = now.plus(Duration.ofMinutes(5)))
        val closed =
            tournament(status = TournamentStatus.RUNNING, lateJoinUntil = now.minus(Duration.ofMinutes(5)))
        val scheduled = tournament(status = TournamentStatus.SCHEDULED)

        assertThat(evaluate(open, entrant()).lateJoinOpen).isTrue()
        assertThat(evaluate(closed, entrant()).lateJoinOpen).isFalse()
        // Not late — registration simply has not closed yet.
        assertThat(evaluate(scheduled, entrant()).lateJoinOpen).isFalse()
    }

    @Test
    fun aRunningTournamentWithNoLateJoinDeadlineStaysOpen() {
        val result = evaluate(tournament(status = TournamentStatus.RUNNING), entrant())

        assertThat(result.lateJoinOpen).isTrue()
    }

    @Test
    fun theFieldIsFullAtTheCapNotOneOver() {
        val small = tournament(maxPlayers = 4)

        assertThat(evaluate(small, entrant(), playerCount = 3).full).isFalse()
        assertThat(evaluate(small, entrant(), playerCount = 4).full).isTrue()
    }

    @Test
    fun everyUnmetConditionIsCountedSoTheUiCanSayHowManyAreLeft() {
        val strict = tournament(minGamesPlayed = 20, minReputation = 90, ratingMin = 2000)
        val result = evaluate(strict, entrant(gamesPlayed = 1, reputation = 50, rating = 1200))

        assertThat(result.remaining).isEqualTo(3)
        assertThat(result.eligible).isFalse()
    }

    private fun evaluate(
        tournament: Tournament,
        entrant: TournamentEntrant,
        joined: Boolean = false,
        playerCount: Long = 0,
    ) = TournamentEligibility.evaluate(tournament, entrant, joined, playerCount, now)

    private fun tournament(
        status: TournamentStatus = TournamentStatus.SCHEDULED,
        minGamesPlayed: Int = 0,
        minReputation: Int = 0,
        ratingMin: Int? = null,
        ratingMax: Int? = null,
        clubOnly: Boolean = false,
        recordingMode: TournamentRecordingMode = TournamentRecordingMode.OFF,
        prizeModel: TournamentPrizeModel = TournamentPrizeModel.FREE,
        entryFee: BigDecimal = BigDecimal.ZERO,
        maxPlayers: Int = 100,
        lateJoinUntil: Instant? = null,
    ) = Tournament(
        name = "Friday Night Blitz",
        slug = "fnb2026",
        status = status,
        organizer = user(1L),
        clubOnly = clubOnly,
        startsAt = now.plus(Duration.ofHours(1)),
        endsAt = now.plus(Duration.ofHours(2)),
        durationMins = 60,
        maxPlayers = maxPlayers,
        lateJoinUntil = lateJoinUntil,
        minGamesPlayed = minGamesPlayed,
        minReputation = minReputation,
        ratingMin = ratingMin,
        ratingMax = ratingMax,
        recordingMode = recordingMode,
        prizeModel = prizeModel,
        entryFee = entryFee,
    )

    private fun entrant(
        rating: Int = 1500,
        gamesPlayed: Int = 100,
        reputation: Int = 80,
        accountLocked: Boolean = false,
        bandAllowsTournaments: Boolean = true,
        balanceCovers: Boolean = true,
    ) = TournamentEntrant(
        userId = 7L,
        rating = rating,
        gamesPlayed = gamesPlayed,
        reputation = reputation,
        accountLocked = accountLocked,
        bandAllowsTournaments = bandAllowsTournaments,
        balanceCovers = balanceCovers,
        hasRecordingConsent = true,
    )

    private fun user(id: Long) =
        User(
            id = id,
            email = "organizer$id@example.com",
            nickname = "organizer$id",
            roles = listOf(UserRole.USER),
        )
}
