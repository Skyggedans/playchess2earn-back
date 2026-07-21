package com.playchess2earn.chess.referral

import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyList
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.*

class ReferralQueryServiceTest {
    private val userRepository = mock(UserRepository::class.java)
    private val referralService = mock(ReferralService::class.java)
    private val referralCodeRepository = mock(ReferralCodeRepository::class.java)
    private val referralRepository = mock(ReferralRepository::class.java)
    private val referralVisitRepository = mock(ReferralVisitRepository::class.java)
    private val properties = ReferralProperties(leaderboardSize = 3, publicBaseUrl = "https://playchess2earn.com")

    private val service =
        ReferralQueryService(
            userRepository,
            referralService,
            referralCodeRepository,
            referralRepository,
            referralVisitRepository,
            properties,
        )

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private fun user(
        id: Long,
        nickname: String,
        country: String? = "GE",
    ) = User(
        id = id,
        email = "$nickname@example.com",
        nickname = nickname,
        roles = listOf(UserRole.USER),
        country = country,
    )

    private val me = user(1L, "winged004")

    private fun referral(
        inviteeId: Long,
        nickname: String,
        status: ReferralStatus,
        availableIn: Duration? = null,
        reward: String? = null,
        credited: Boolean = false,
    ) = Referral(
        referrer = me,
        invitee = user(inviteeId, nickname),
        code = "WINGED004",
        status = status,
        rewardAmount = reward?.let { BigDecimal(it) },
        activatedAt = if (status == ReferralStatus.ACTIVE) Date.from(Instant.now()) else null,
        availableAt = availableIn?.let { Date.from(Instant.now().plus(it)) },
        creditedAt = if (credited) Date.from(Instant.now()) else null,
    ).apply {
        createdAt = Date.from(Instant.now())
    }

    private fun stubCode(privacy: LeaderboardPrivacy = LeaderboardPrivacy.HIDDEN) {
        given(referralService.codeFor(nn(any(User::class.java))))
            .willReturn(ReferralCode(user = me, code = "WINGED004", leaderboardPrivacy = privacy))
    }

    private fun row(
        referrerId: Long,
        activeCount: Long,
        earned: String,
    ) = object : ReferralLeaderboardRow {
        override val referrerId = referrerId
        override val activeCount = activeCount
        override val earned: BigDecimal = BigDecimal(earned)
    }

    @Test
    fun summaryBuildsTheLinkFromTheConfiguredOrigin() {
        stubCode()
        given(referralRepository.findAllByReferrerIdOrderByCreatedAtDesc(1L)).willReturn(emptyList())

        assertThat(service.getSummary(me).link).isEqualTo("https://playchess2earn.com/join/WINGED004")
    }

    @Test
    fun summarySplitsAvailableFromClearingAtTheAvailableAtBoundary() {
        stubCode()
        given(referralRepository.findAllByReferrerIdOrderByCreatedAtDesc(1L)).willReturn(
            listOf(
                // Cleared and paid into the wallet.
                referral(2L, "a", ReferralStatus.ACTIVE, reward = "5.00", credited = true),
                // Still clearing (not yet paid).
                referral(3L, "b", ReferralStatus.ACTIVE, availableIn = Duration.ofDays(3), reward = "5.00"),
                // Joined but never played — no reward at all.
                referral(4L, "c", ReferralStatus.JOINED),
            ),
        )

        val summary = service.getSummary(me)

        assertThat(summary.available).isEqualByComparingTo("5.00")
        assertThat(summary.clearing).isEqualByComparingTo("5.00")
        assertThat(summary.earnedTotal).isEqualByComparingTo("10.00")
    }

    @Test
    fun summaryClampsInvitedToAtLeastTheJoinedCount() {
        // A friend who typed the code by hand never opened the link, so joined
        // can outrun visits; a funnel narrowing upwards reads as a bug.
        stubCode()
        given(referralVisitRepository.countByCode("WINGED004")).willReturn(2L)
        given(referralRepository.countByReferrerId(1L)).willReturn(7L)
        given(referralRepository.findAllByReferrerIdOrderByCreatedAtDesc(1L)).willReturn(emptyList())

        assertThat(service.getSummary(me).invitedCount).isEqualTo(7L)
    }

    @Test
    fun summaryUsesTheVisitCountWhenItLeads() {
        stubCode()
        given(referralVisitRepository.countByCode("WINGED004")).willReturn(24L)
        given(referralRepository.countByReferrerId(1L)).willReturn(11L)
        given(referralRepository.findAllByReferrerIdOrderByCreatedAtDesc(1L)).willReturn(emptyList())

        assertThat(service.getSummary(me).invitedCount).isEqualTo(24L)
    }

    @Test
    fun historyMarksClearingAndPaidAndSkipsUnactivatedReferrals() {
        given(referralRepository.findAllByReferrerIdOrderByCreatedAtDesc(1L)).willReturn(
            listOf(
                referral(2L, "cleared", ReferralStatus.ACTIVE, reward = "5.00", credited = true),
                referral(3L, "holding", ReferralStatus.ACTIVE, availableIn = Duration.ofDays(3), reward = "5.00"),
                referral(4L, "joined_only", ReferralStatus.JOINED),
            ),
        )

        val history = service.getHistory(me)

        assertThat(history).hasSize(2)
        assertThat(history.map { it.state })
            .containsExactlyInAnyOrder(ReferralAccrualState.PAID, ReferralAccrualState.CLEARING)
        assertThat(history.map { it.nickname }).doesNotContain("joined_only")
    }

    @Test
    fun invitesCarryStatusAndReward() {
        given(referralRepository.findAllByReferrerIdOrderByCreatedAtDesc(1L)).willReturn(
            listOf(
                referral(2L, "active_one", ReferralStatus.ACTIVE, availableIn = Duration.ofHours(-1), reward = "5.00"),
                referral(3L, "joined_one", ReferralStatus.JOINED),
            ),
        )

        val invites = service.getInvites(me)

        assertThat(invites).hasSize(2)
        assertThat(invites[0].status).isEqualTo(ReferralStatus.ACTIVE)
        assertThat(invites[0].reward).isEqualByComparingTo("5.00")
        assertThat(invites[1].status).isEqualTo(ReferralStatus.JOINED)
        assertThat(invites[1].reward).isNull()
    }

    @Test
    fun leaderboardExcludesHiddenReferrersAndClosesTheRanksUp() {
        stubCode(LeaderboardPrivacy.OPTED)
        val top = user(9L, "opening_theory")
        val hidden = user(8L, "shy_one")

        given(referralRepository.leaderboardSince(nn(any(Date::class.java))))
            .willReturn(listOf(row(8L, 38, "190"), row(9L, 29, "145"), row(1L, 7, "35")))
        given(userRepository.findAllById(nn(anyList()))).willReturn(listOf(hidden, top, me))
        given(referralCodeRepository.findAllByUserIdIn(nn(anyList()))).willReturn(
            listOf(
                ReferralCode(user = hidden, code = "SHY", leaderboardPrivacy = LeaderboardPrivacy.HIDDEN),
                ReferralCode(user = top, code = "OPEN", leaderboardPrivacy = LeaderboardPrivacy.OPTED),
                ReferralCode(user = me, code = "WINGED004", leaderboardPrivacy = LeaderboardPrivacy.OPTED),
            ),
        )

        val board = service.getLeaderboard(me)

        // The hidden referrer led on count but is absent, so rank 1 is the next one.
        assertThat(board.entries.map { it.nickname }).containsExactly("opening_theory", "winged004")
        assertThat(board.entries.first().rank).isEqualTo(1)
    }

    @Test
    fun leaderboardAnonymisesOthersButNeverTheCaller() {
        stubCode(LeaderboardPrivacy.ANON)
        val other = user(9L, "zugzwang_zoe", country = "PH")

        given(referralRepository.leaderboardSince(nn(any(Date::class.java))))
            .willReturn(listOf(row(9L, 29, "145"), row(1L, 7, "35")))
        given(userRepository.findAllById(nn(anyList()))).willReturn(listOf(other, me))
        given(referralCodeRepository.findAllByUserIdIn(nn(anyList()))).willReturn(
            listOf(
                ReferralCode(user = other, code = "ZOE", leaderboardPrivacy = LeaderboardPrivacy.ANON),
                ReferralCode(user = me, code = "WINGED004", leaderboardPrivacy = LeaderboardPrivacy.ANON),
            ),
        )

        val board = service.getLeaderboard(me)

        assertThat(board.entries[0].nickname).isNull()
        assertThat(board.entries[0].isMe).isFalse()
        // Your own row is always yours to read, whatever you told others to show.
        assertThat(board.entries[1].nickname).isEqualTo("winged004")
        assertThat(board.entries[1].isMe).isTrue()
    }

    @Test
    fun leaderboardAppendsTheCallersRowWhenTheyRankBelowTheCut() {
        stubCode(LeaderboardPrivacy.OPTED)
        val others = (1..3).map { user(10L + it, "rival$it") }

        given(referralRepository.leaderboardSince(nn(any(Date::class.java))))
            .willReturn(
                listOf(row(11L, 38, "190"), row(12L, 29, "145"), row(13L, 24, "120"), row(1L, 7, "35")),
            )
        given(userRepository.findAllById(nn(anyList()))).willReturn(others + me)
        given(referralCodeRepository.findAllByUserIdIn(nn(anyList()))).willReturn(
            (others + me).map { ReferralCode(user = it, code = "C${it.id}", leaderboardPrivacy = LeaderboardPrivacy.OPTED) },
        )

        val board = service.getLeaderboard(me)

        // leaderboardSize is 3, so rank 4 falls off the list and comes back as `me`.
        assertThat(board.entries).hasSize(3)
        assertThat(board.entries.map { it.isMe }).containsOnly(false)
        assertThat(board.me?.rank).isEqualTo(4)
        assertThat(board.me?.nickname).isEqualTo("winged004")
    }

    @Test
    fun leaderboardDoesNotRepeatTheCallerWhenTheyAreAlreadyInTheTop() {
        stubCode(LeaderboardPrivacy.OPTED)

        given(referralRepository.leaderboardSince(nn(any(Date::class.java))))
            .willReturn(listOf(row(1L, 38, "190")))
        given(userRepository.findAllById(nn(anyList()))).willReturn(listOf(me))
        given(referralCodeRepository.findAllByUserIdIn(nn(anyList()))).willReturn(
            listOf(ReferralCode(user = me, code = "WINGED004", leaderboardPrivacy = LeaderboardPrivacy.OPTED)),
        )

        val board = service.getLeaderboard(me)

        assertThat(board.entries).hasSize(1)
        assertThat(board.me).isNull()
    }

    @Test
    fun previewNamesTheReferrer() {
        given(referralCodeRepository.findByCode("WINGED004"))
            .willReturn(ReferralCode(user = me, code = "WINGED004"))

        val preview = service.getPreview("WINGED004")

        assertThat(preview?.referrerNickname).isEqualTo("winged004")
        assertThat(preview?.friendBonus).isEqualByComparingTo("3.00")
    }

    @Test
    fun previewOfAnUnknownCodeIsNull() {
        given(referralCodeRepository.findByCode("NOPE")).willReturn(null)

        assertThat(service.getPreview("NOPE")).isNull()
    }
}
