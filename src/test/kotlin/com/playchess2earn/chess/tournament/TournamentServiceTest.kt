package com.playchess2earn.chess.tournament

import com.playchess2earn.chess.money.MoneyProperties
import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.shared.responsible.ResponsibleGuard
import com.playchess2earn.chess.shared.chess.Speed
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.tournament.dto.TournamentCreateDto
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.http.HttpStatus
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant

/**
 * Creating and entering a tournament: the validation, and the order in which
 * money is taken relative to the refusals that must come first.
 */
class TournamentServiceTest {
    private val tournamentRepository = mock(TournamentRepository::class.java)
    private val playerRepository = mock(TournamentPlayerRepository::class.java)
    private val reminderRepository = mock(TournamentReminderRepository::class.java)
    private val entrantResolver = mock(TournamentEntrantResolver::class.java)
    private val moneyService = mock(MoneyService::class.java)
    private val guard = mock(TournamentGuard::class.java)
    private val settlementService = mock(TournamentSettlementService::class.java)

    /**
     * Stands in for the `sponsor` module. With nothing here every request
     * naming a brand is refused, and that is the default because most
     * tournaments have no brand at all.
     */
    private var funding: SponsorFunding? = null

    /** Why the stub refuses when [funding] does not answer the request. */
    private var refusal = SponsorFundingRefusal.NOT_ALLOWED

    /** Tournaments this fake booked against a campaign, and for how much. */
    private val attached = mutableMapOf<String, BigDecimal>()

    /** Set false to make the campaign refuse the event at attach time. */
    private var campaignTakesEvent = true

    /** Whether the last request the brand was asked about was a youth event. */
    private var askedYouth: Boolean? = null

    private val sponsorPort =
        object : SponsorPort {
            override fun resolveFunding(
                sponsorId: Long,
                campaignId: Long?,
                actorUserId: Long,
                youth: Boolean,
            ): SponsorFundingResult =
                funding
                    .also { askedYouth = youth }
                    ?.takeIf { it.sponsorId == sponsorId && it.campaignId == campaignId }
                    ?.let { SponsorFundingResult.Funded(it) }
                    ?: SponsorFundingResult.Refused(refusal)

            override fun attachToCampaign(campaignId: Long, tournamentId: String, boost: BigDecimal): Boolean {
                if (!campaignTakesEvent) return false

                attached[tournamentId] = boost

                return true
            }

        }

    private fun service(
        paidEnabled: Boolean = false,
        enforce: Boolean = false,
    ) = TournamentService(
        tournamentRepository,
        playerRepository,
        reminderRepository,
        entrantResolver,
        moneyService,
        mock(ResponsibleGuard::class.java),
        MoneyProperties(enforce = enforce),
        TournamentProperties(paidEnabled = paidEnabled),
        guard,
        settlementService,
        sponsorPort,
    )

    @Test
    fun theSpeedBucketIsDerivedFromTheTimeControlNotTakenFromTheClient() {
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }

        // 1+0 estimates at 60 seconds a side — bullet, whatever the client thinks.
        val created = service().create(organizer(), createDto(timeBaseMs = 60_000, timeIncrementMs = 0))

        assertThat(created.speed).isEqualTo(Speed.BULLET)
    }

    @Test
    fun theEndTimeIsDerivedFromTheStartAndTheDuration() {
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }

        val created = service().create(organizer(), createDto(durationMins = 45))

        assertThat(Duration.between(created.startsAt, created.endsAt).toMinutes()).isEqualTo(45)
    }

    @Test
    fun aYouthEventIsSavedAsOne() {
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }

        val created = service().create(organizer(), createDto(youth = true))

        assertThat(created.youth).isTrue()
    }

    @Test
    fun anEventIsNotForJuniorsUnlessTheOrganizerSaysSo() {
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }

        val created = service().create(organizer(), createDto())

        assertThat(created.youth).isFalse()
    }

    @Test
    fun aStartTimeInThePastIsRefused() {
        assertThatThrownBy {
            service().create(organizer(), createDto(startsAt = Instant.now().minusSeconds(60)))
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("too soon")
    }

    @Test
    fun aDurationOutsideTheAllowedRangeIsRefused() {
        assertThatThrownBy {
            service().create(organizer(), createDto(durationMins = 1))
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Duration")
    }

    @Test
    fun lateJoinCannotOutlastTheTournament() {
        assertThatThrownBy {
            service().create(organizer(), createDto(durationMins = 60, lateJoinMins = 90))
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("outlast")
    }

    @Test
    fun anInvertedRatingRangeIsRefused() {
        assertThatThrownBy {
            service().create(organizer(), createDto(ratingMin = 2000, ratingMax = 1000))
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("inverted")
    }

    @Test
    fun aRatingGateOutsideThePublishedWindowIsRefused() {
        // The window the config hands the form is the window the form draws;
        // a gate outside it did not come from the form.
        assertThatThrownBy {
            service().create(organizer(), createDto(ratingMin = 400, ratingMax = 1000))
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("between 600 and 2800")

        assertThatThrownBy {
            service().create(organizer(), createDto(ratingMin = 1000, ratingMax = 3000))
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("between 600 and 2800")
    }

    @Test
    fun aReputationGateOffTheLadderIsRefused() {
        assertThatThrownBy {
            service().create(organizer(), createDto(minReputation = 65))
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("one of 0, 50, 80")
    }

    @Test
    fun anOrganizerWhoHasHitTheDailyCapIsRefused() {
        given(tournamentRepository.countByOrganizerSince(anyLong(), nn(any()))).willReturn(20L)

        assertThatThrownBy {
            service().create(organizer(), createDto())
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("too many")
            .isInstanceOf(CodedApiException::class.java)
            .extracting { (it as CodedApiException).code }
            .isEqualTo(ApiErrorCode.TOURNAMENT_DAILY_QUOTA)
    }

    @Test
    fun aPaidModelIsDowngradedToFreeRatherThanRefusedWhenTheSwitchesAreOff() {
        // The client already hides the paid options in this configuration; a
        // stale tab must not become an error page.
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }

        val created =
            service(paidEnabled = false, enforce = false).create(
                organizer(),
                createDto(prizeModel = TournamentPrizeModel.PAID_ENTRY, entryFee = BigDecimal("10")),
            )

        assertThat(created.prizeModel).isEqualTo(TournamentPrizeModel.FREE)
        assertThat(created.entryFee).isEqualByComparingTo("0")
        verify(moneyService, never()).reserve(nn(any(User::class.java)), nn(anyString()), nn(anyString()), nn(any()))
    }

    @Test
    fun anEntryFeeIsStillCheckedEvenThoughItIsAboutToBeThrownAway() {
        // The validator used to run on the resolved model, so with the money
        // switches off a nonsense fee was answered with a 201 and a free
        // tournament. Downgrading the model is deliberate; skipping the
        // request's own validation was not.
        val service = service(paidEnabled = false, enforce = false)

        assertThatThrownBy {
            service.create(
                organizer(),
                createDto(
                    prizeModel = TournamentPrizeModel.PAID_ENTRY,
                    entryFee = BigDecimal("99999"),
                ),
            )
        }.isInstanceOf(ApiException::class.java)
    }

    @Test
    fun aFundedTournamentEscrowsTheOrganizersDepositAtCreation() {
        // A guaranteed prize fund that is only promised is not guaranteed — the
        // lobby advertises the number, so the money is held before the row is.
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }
        given(moneyService.hasMoneyOnBalance(nn(any(User::class.java)), nn(any()))).willReturn(true)

        val organizer = organizer()
        val created =
            service(paidEnabled = true, enforce = true).create(
                organizer,
                createDto(
                    prizeModel = TournamentPrizeModel.FUNDED,
                    prizeFund = listOf(BigDecimal("500"), BigDecimal("250"), BigDecimal("100")),
                ),
            )

        assertThat(created.prizeFund).isEqualByComparingTo("850.00")
        assertThat(created.prizeFundSplit).isEqualTo("500,250,100")
        verify(moneyService).reserve(
            organizer,
            MoneyService.REF_TOURNAMENT,
            created.id,
            BigDecimal("850.00"),
        )
    }

    @Test
    fun aFundedTournamentIsRefusedWhenTheOrganizerCannotCoverTheDeposit() {
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }
        given(moneyService.hasMoneyOnBalance(nn(any(User::class.java)), nn(any()))).willReturn(false)

        assertThatThrownBy {
            service(paidEnabled = true, enforce = true).create(
                organizer(),
                createDto(prizeModel = TournamentPrizeModel.FUNDED, prizeFund = listOf(BigDecimal("500"))),
            )
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("Not enough money")
            .isInstanceOf(CodedApiException::class.java)
            .extracting { (it as CodedApiException).code }
            .isEqualTo(ApiErrorCode.TOURNAMENT_INSUFFICIENT_FUNDS)
    }

    @Test
    fun aFundedTournamentNeedsAtLeastOnePrize() {
        assertThatThrownBy {
            service(paidEnabled = true, enforce = true).create(
                organizer(),
                createDto(prizeModel = TournamentPrizeModel.FUNDED, prizeFund = emptyList()),
            )
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("at least one prize")
    }

    @Test
    fun aPrivateTournamentGetsAnInviteTokenAndAPublicOneDoesNot() {
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }

        val private = service().create(organizer(), createDto(visibility = TournamentVisibility.PRIVATE))
        val public = service().create(organizer(), createDto(visibility = TournamentVisibility.PUBLIC))

        assertThat(private.inviteToken).isNotNull()
        assertThat(public.inviteToken).isNull()
    }

    @Test
    fun joiningAPrivateTournamentWithoutTheTokenIsRefused() {
        val tournament = saved(visibility = TournamentVisibility.PRIVATE, inviteToken = "secret")

        given(tournamentRepository.findById(tournament.id)).willReturn(java.util.Optional.of(tournament))
        given(playerRepository.findByTournamentIdAndUserId(nn(anyString()), anyLong())).willReturn(null)

        assertThatThrownBy {
            service().join(player(), tournament.id, inviteToken = "wrong")
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("private")
    }

    @Test
    fun aFullTournamentIsRefusedBeforeTheEntryFeeIsEverTaken() {
        // Refuse the tournament, then the seat, and only then take the money.
        val tournament =
            saved(prizeModel = TournamentPrizeModel.PAID_ENTRY, entryFee = BigDecimal("10"), maxPlayers = 2)

        given(tournamentRepository.findById(tournament.id)).willReturn(java.util.Optional.of(tournament))
        given(playerRepository.findByTournamentIdAndUserId(nn(anyString()), anyLong())).willReturn(null)
        given(playerRepository.countByTournamentId(tournament.id)).willReturn(2L)

        assertThatThrownBy {
            service().join(player(), tournament.id, inviteToken = null)
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("full")

        verify(moneyService, never()).reserve(nn(any(User::class.java)), nn(anyString()), nn(anyString()), nn(any()))
    }

    @Test
    fun anIneligiblePlayerIsRefusedBeforeTheEntryFeeIsEverTaken() {
        val tournament =
            saved(
                prizeModel = TournamentPrizeModel.PAID_ENTRY,
                entryFee = BigDecimal("10"),
                minReputation = 90,
            )

        given(tournamentRepository.findById(tournament.id)).willReturn(java.util.Optional.of(tournament))
        given(playerRepository.findByTournamentIdAndUserId(nn(anyString()), anyLong())).willReturn(null)
        given(playerRepository.countByTournamentId(tournament.id)).willReturn(0L)
        given(entrantResolver.resolve(nn(any(Tournament::class.java)), nn(any(User::class.java))))
            .willReturn(entrant(reputation = 50))

        assertThatThrownBy {
            service().join(player(), tournament.id, inviteToken = null)
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("entry requirements")

        verify(moneyService, never()).reserve(nn(any(User::class.java)), nn(anyString()), nn(anyString()), nn(any()))
    }

    @Test
    fun joiningTwiceDoesNotEscrowASecondEntryFee() {
        val tournament = saved(prizeModel = TournamentPrizeModel.PAID_ENTRY, entryFee = BigDecimal("10"))
        val existing = registered(tournament)

        given(tournamentRepository.findById(tournament.id)).willReturn(java.util.Optional.of(tournament))
        given(playerRepository.findByTournamentIdAndUserId(nn(anyString()), anyLong())).willReturn(existing)

        service().join(player(), tournament.id, inviteToken = null)

        verify(moneyService, never()).reserve(nn(any(User::class.java)), nn(anyString()), nn(anyString()), nn(any()))
        verify(playerRepository, never()).save(nn(any(TournamentPlayer::class.java)))
    }

    @Test
    fun leavingBeforeTheStartRefundsOnlyThatPlayersEntryFee() {
        // The whole-reference refund would hand every other entrant their money
        // back too — the escrow key is the tournament, not the seat.
        val tournament = saved(prizeModel = TournamentPrizeModel.PAID_ENTRY, entryFee = BigDecimal("10"))
        val existing = registered(tournament, entryPaid = BigDecimal("10"))

        given(tournamentRepository.findById(tournament.id)).willReturn(java.util.Optional.of(tournament))
        given(playerRepository.findByTournamentIdAndUserId(nn(anyString()), anyLong())).willReturn(existing)

        service().leave(player(), tournament.id)

        verify(playerRepository).delete(existing)
        verify(moneyService).releasePartOfReserve(PLAYER_ID, MoneyService.REF_TOURNAMENT, tournament.id, BigDecimal("10"))
        verify(moneyService, never()).cancelReserve(MoneyService.REF_TOURNAMENT, tournament.id)
    }

    @Test
    fun leavingAfterTheStartKeepsTheRowAndTheMoney() {
        // The field was already paired around this seat, and the games that were
        // played happened. The points stay on the board; the fee stays spent.
        val tournament =
            saved(
                status = TournamentStatus.RUNNING,
                prizeModel = TournamentPrizeModel.PAID_ENTRY,
                entryFee = BigDecimal("10"),
            )
        val existing = registered(tournament, entryPaid = BigDecimal("10"))

        given(tournamentRepository.findById(tournament.id)).willReturn(java.util.Optional.of(tournament))
        given(playerRepository.findByTournamentIdAndUserId(nn(anyString()), anyLong())).willReturn(existing)
        given(playerRepository.save(nn(any(TournamentPlayer::class.java)))).willAnswer { it.arguments[0] }

        service().leave(player(), tournament.id)

        verify(playerRepository, never()).delete(nn(any(TournamentPlayer::class.java)))
        verify(moneyService, never()).cancelReserve(anyLong(), nn(anyString()), nn(anyString()))
    }

    @Test
    fun onlyTheOrganizerCanCancel() {
        val tournament = saved()

        given(tournamentRepository.findById(tournament.id)).willReturn(java.util.Optional.of(tournament))

        assertThatThrownBy {
            service().cancel(player(), tournament.id)
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("organizer")
    }

    @Test
    fun cancellingBeforeTheStartRefundsTheWholeField() {
        val tournament = saved()

        given(tournamentRepository.findById(tournament.id)).willReturn(java.util.Optional.of(tournament))
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }

        val canceled = service().cancel(organizer(), tournament.id)

        assertThat(canceled.status).isEqualTo(TournamentStatus.CANCELED)
        // Through settlement rather than a bare refund, so `settled_at` is
        // stamped and a later sweep cannot refund the same escrow twice.
        verify(settlementService).settle(tournament.id)
    }

    @Test
    fun aTournamentThatHasStartedCannotBeCancelled() {
        val tournament = saved(status = TournamentStatus.RUNNING)

        given(tournamentRepository.findById(tournament.id)).willReturn(java.util.Optional.of(tournament))

        assertThatThrownBy {
            service().cancel(organizer(), tournament.id)
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("cannot be canceled")
    }

    /** Mockito's `any()` hands back null, which a non-null Kotlin parameter rejects. */
    private fun <T> nn(value: T?): T = value as T

    // ---- sponsorship -----------------------------------------------------

    @Test
    fun theBoostIsEscrowedAgainstTheBrandNotTheOrganizer() {
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }
        given(moneyService.hasMoneyOnBalance(nn(any(User::class.java)), nn(any(BigDecimal::class.java))))
            .willReturn(true)
        funding = brandFunding()

        service(paidEnabled = true, enforce = true).create(
            organizer(),
            createDto(
                prizeModel = TournamentPrizeModel.FUNDED,
                prizeFund = listOf(BigDecimal("500"), BigDecimal("250"), BigDecimal("100")),
                sponsorId = BRAND_ID,
                sponsorAmount = BigDecimal("300"),
            ),
        )

        val reserved = reserveCalls()

        // Two holds, one reference: 850 off the organizer, 300 off the brand's
        // billing member. Before this the organizer was charged all 1150.
        assertThat(reserved).containsExactly(
            ORGANIZER_ID to BigDecimal("850.00"),
            FUNDER_ID to BigDecimal("300.00"),
        )
    }

    @Test
    fun prizeMoneyWithoutARegisteredBrandIsRefused() {
        // The hole this closes: any authenticated caller could name an
        // arbitrary brand and an arbitrary sum, and it was escrowed.
        assertThatThrownBy {
            service(paidEnabled = true, enforce = true).create(
                organizer(),
                createDto(sponsorName = "NORDWING", sponsorAmount = BigDecimal("300")),
            )
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("needs a registered brand")
    }

    @Test
    fun aBrandTheCallerDoesNotActForIsRefused() {
        funding = null
        refusal = SponsorFundingRefusal.NOT_ALLOWED

        assertThatThrownBy {
            service(paidEnabled = true, enforce = true).create(
                organizer(),
                createDto(sponsorId = BRAND_ID, sponsorAmount = BigDecimal("300")),
            )
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("cannot create a tournament for that brand")
            .isInstanceOf(CodedApiException::class.java)
            .extracting { (it as CodedApiException).code }
            .isEqualTo(ApiErrorCode.SPONSOR_NOT_ALLOWED)
    }

    @Test
    fun aBrandWithNobodyToBillIsRefusedAsSuch() {
        // Not the same screen as "you cannot act for this brand": the caller
        // CAN act for it, and the fix is on the brand's members page.
        funding = null
        refusal = SponsorFundingRefusal.NO_BILLING_MEMBER

        assertThatThrownBy {
            service(paidEnabled = true, enforce = true).create(
                organizer(),
                createDto(sponsorId = BRAND_ID, sponsorAmount = BigDecimal("300")),
            )
        }.isInstanceOf(CodedApiException::class.java)
            .extracting { (it as CodedApiException).code }
            .isEqualTo(ApiErrorCode.SPONSOR_NO_BILLING_MEMBER)
    }

    @Test
    fun aCampaignThatIsNotRunningIsRefusedAsSuch() {
        funding = null
        refusal = SponsorFundingRefusal.CAMPAIGN_NOT_LIVE

        assertThatThrownBy {
            service(paidEnabled = true, enforce = true).create(
                organizer(),
                createDto(sponsorId = BRAND_ID, campaignId = CAMPAIGN_ID, sponsorAmount = BigDecimal("300")),
            )
        }.isInstanceOf(CodedApiException::class.java)
            .extracting { (it as CodedApiException).code }
            .isEqualTo(ApiErrorCode.SPONSOR_CAMPAIGN_NOT_LIVE)
    }

    @Test
    fun everyPortRefusalIsForbiddenWhateverTheReason() {
        // The code is what the client branches on; the status just says "not
        // yours to do", and it says so for every one of them.
        for (reason in SponsorFundingRefusal.entries) {
            funding = null
            refusal = reason

            assertThatThrownBy {
                service(paidEnabled = true, enforce = true).create(
                    organizer(),
                    createDto(sponsorId = BRAND_ID, sponsorAmount = BigDecimal("300")),
                )
            }.isInstanceOf(CodedApiException::class.java)
                .extracting { (it as CodedApiException).statusCode }
                .isEqualTo(HttpStatus.FORBIDDEN)
        }
    }

    @Test
    fun theBrandIsAskedWhetherTheEventIsForJuniors() {
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }
        funding = brandFunding()

        service().create(organizer(), createDto(sponsorId = BRAND_ID, youth = true))

        assertThat(askedYouth).isTrue()

        service().create(organizer(), createDto(sponsorId = BRAND_ID))

        assertThat(askedYouth).isFalse()
    }

    @Test
    fun aYouthEventForABrandNotCarriedForAllAgesIsForbiddenAndNothingIsHeld() {
        funding = null
        refusal = SponsorFundingRefusal.YOUTH_CATEGORY

        assertThatThrownBy {
            service(paidEnabled = true, enforce = true).create(
                organizer(),
                createDto(sponsorId = BRAND_ID, sponsorAmount = BigDecimal("300"), youth = true),
            )
        }.isInstanceOfSatisfying(CodedApiException::class.java) {
            assertThat(it.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
            assertThat(it.code).isEqualTo(ApiErrorCode.SPONSOR_YOUTH_CATEGORY)
        }

        assertThat(reserveCalls()).isEmpty()
        verify(tournamentRepository, never()).save(nn(any(Tournament::class.java)))
    }

    @Test
    fun aYouthEventOnACampaignThatPaysMoneyMissionsIsForbiddenAndNothingIsHeld() {
        funding = null
        refusal = SponsorFundingRefusal.YOUTH_MONEY_MISSION

        assertThatThrownBy {
            service(paidEnabled = true, enforce = true).create(
                organizer(),
                createDto(sponsorId = BRAND_ID, campaignId = CAMPAIGN_ID, sponsorAmount = BigDecimal("300"), youth = true),
            )
        }.isInstanceOfSatisfying(CodedApiException::class.java) {
            assertThat(it.statusCode).isEqualTo(HttpStatus.FORBIDDEN)
            assertThat(it.code).isEqualTo(ApiErrorCode.SPONSOR_YOUTH_MONEY_MISSION)
        }

        assertThat(reserveCalls()).isEmpty()
        assertThat(attached).isEmpty()
        verify(tournamentRepository, never()).save(nn(any(Tournament::class.java)))
    }

    @Test
    fun aContributionBelowTheFloorIsRefused() {
        funding = brandFunding()

        assertThatThrownBy {
            service(paidEnabled = true, enforce = true).create(
                organizer(),
                createDto(sponsorId = BRAND_ID, sponsorAmount = BigDecimal("10")),
            )
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("starts at 50")
            .isInstanceOf(CodedApiException::class.java)
            .extracting { (it as CodedApiException).code }
            .isEqualTo(ApiErrorCode.SPONSOR_BOOST_BELOW_MIN)
    }

    @Test
    fun aContributionAboveTheBrandsCeilingIsRefused() {
        funding = brandFunding(maxBoost = BigDecimal("250"))

        assertThatThrownBy {
            service(paidEnabled = true, enforce = true).create(
                organizer(),
                createDto(sponsorId = BRAND_ID, sponsorAmount = BigDecimal("300")),
            )
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("cannot contribute more than 250")
            .isInstanceOf(CodedApiException::class.java)
            .extracting { (it as CodedApiException).code }
            .isEqualTo(ApiErrorCode.SPONSOR_BOOST_ABOVE_MAX)
    }

    @Test
    fun aContributionBeyondTheCampaignsRemainingBudgetIsRefused() {
        // The event ceiling is the tighter of the brand's per-event cap and
        // what the campaign has left to commit — a campaign that has promised
        // all of its budget cannot fund one more event, however small.
        funding = brandFunding(campaignId = CAMPAIGN_ID, remainingCampaignBudget = BigDecimal("200"))

        assertThatThrownBy {
            service(paidEnabled = true, enforce = true).create(
                organizer(),
                createDto(sponsorId = BRAND_ID, campaignId = CAMPAIGN_ID, sponsorAmount = BigDecimal("300")),
            )
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("has 200 left to commit")
            .isInstanceOf(CodedApiException::class.java)
            .extracting { (it as CodedApiException).code }
            .isEqualTo(ApiErrorCode.SPONSOR_CAMPAIGN_BUDGET_EXCEEDED)
    }

    @Test
    fun anEventFundedFromACampaignIsBookedAgainstIt() {
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }
        given(moneyService.hasMoneyOnBalance(nn(any(User::class.java)), nn(any(BigDecimal::class.java))))
            .willReturn(true)
        funding = brandFunding(campaignId = CAMPAIGN_ID, remainingCampaignBudget = BigDecimal("5000"))

        service(paidEnabled = true, enforce = true).create(
            organizer(),
            createDto(sponsorId = BRAND_ID, campaignId = CAMPAIGN_ID, sponsorAmount = BigDecimal("300")),
        )

        // The id is generated, so the claim is about the amount booked, once.
        assertThat(attached.values).singleElement().satisfies({ assertThat(it).isEqualByComparingTo("300.00") })
    }

    @Test
    fun aCampaignThatRefusesTheEventRefusesTheWholeCreate() {
        // The campaign moved between the ceiling check and the write. Leaving
        // the tournament created would advertise a contribution booked against
        // a plan that never took it.
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }
        given(moneyService.hasMoneyOnBalance(nn(any(User::class.java)), nn(any(BigDecimal::class.java))))
            .willReturn(true)
        funding = brandFunding(campaignId = CAMPAIGN_ID, remainingCampaignBudget = BigDecimal("5000"))
        campaignTakesEvent = false

        assertThatThrownBy {
            service(paidEnabled = true, enforce = true).create(
                organizer(),
                createDto(sponsorId = BRAND_ID, campaignId = CAMPAIGN_ID, sponsorAmount = BigDecimal("300")),
            )
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("can no longer take this event")
            .isInstanceOf(CodedApiException::class.java)
            .extracting { (it as CodedApiException).code }
            .isEqualTo(ApiErrorCode.SPONSOR_CAMPAIGN_CHANGED)
    }

    @Test
    fun withBrandMoneyOffAnEventNamingACampaignIsStillBookedAgainstItAtNoBoost() {
        // Production runs with brand money off, so every brand event funds
        // nothing; "+ New event" in the campaign builder must still put the
        // event in the campaign, or it can carry no event mission and the
        // campaign never reports on it (EG-605).
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }
        funding = brandFunding(moneyAllowed = false, campaignId = CAMPAIGN_ID, remainingCampaignBudget = BigDecimal("5000"))

        val created =
            service().create(
                organizer(),
                createDto(sponsorId = BRAND_ID, campaignId = CAMPAIGN_ID, sponsorAmount = BigDecimal("300")),
            )

        assertThat(attached.keys).containsExactly(created.id)
        assertThat(attached.values).singleElement().satisfies({ assertThat(it).isEqualByComparingTo("0") })
        assertThat(reserveCalls()).isEmpty()
    }

    @Test
    fun anEventNamingACampaignWithNoBoostIsBookedAgainstItAtNoBoost() {
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }
        funding = brandFunding(campaignId = CAMPAIGN_ID, remainingCampaignBudget = BigDecimal("5000"))

        val created =
            service(paidEnabled = true, enforce = true).create(
                organizer(),
                createDto(sponsorId = BRAND_ID, campaignId = CAMPAIGN_ID),
            )

        assertThat(attached.keys).containsExactly(created.id)
        assertThat(attached.values).singleElement().satisfies({ assertThat(it).isEqualByComparingTo("0") })
        assertThat(reserveCalls()).isEmpty()
    }

    @Test
    fun aCampaignThatRefusesAnEventAtNoBoostRefusesTheWholeCreate() {
        // The gate that let the brand book the event was asked about this
        // campaign; an event the campaign then turns away must not be created
        // under the brand's name outside it.
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }
        funding = brandFunding(moneyAllowed = false, campaignId = CAMPAIGN_ID, remainingCampaignBudget = BigDecimal("5000"))
        campaignTakesEvent = false

        assertThatThrownBy {
            service().create(
                organizer(),
                createDto(sponsorId = BRAND_ID, campaignId = CAMPAIGN_ID),
            )
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("can no longer take this event")
            .isInstanceOf(CodedApiException::class.java)
            .extracting { (it as CodedApiException).code }
            .isEqualTo(ApiErrorCode.SPONSOR_CAMPAIGN_CHANGED)
    }

    @Test
    fun anEventWithNoCampaignIsBookedAgainstNone() {
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }
        given(moneyService.hasMoneyOnBalance(nn(any(User::class.java)), nn(any(BigDecimal::class.java))))
            .willReturn(true)
        funding = brandFunding()

        service(paidEnabled = true, enforce = true).create(
            organizer(),
            createDto(sponsorId = BRAND_ID, sponsorAmount = BigDecimal("300")),
        )

        assertThat(attached).isEmpty()
    }

    @Test
    fun theBrandKitOverridesWhateverTheClientSent() {
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }
        given(moneyService.hasMoneyOnBalance(nn(any(User::class.java)), nn(any(BigDecimal::class.java))))
            .willReturn(true)
        funding = brandFunding()

        val created =
            service(paidEnabled = true, enforce = true).create(
                organizer(),
                createDto(
                    sponsorId = BRAND_ID,
                    sponsorName = "SOMEBODY ELSE",
                    sponsorAccent = "#ff0000",
                    sponsorAmount = BigDecimal("300"),
                ),
            )

        assertThat(created.sponsorName).isEqualTo("NORDWING")
        assertThat(created.sponsorSlug).isEqualTo("nordwing")
        assertThat(created.sponsorAccent).isEqualTo("#c9d645")
        assertThat(created.sponsorId).isEqualTo(BRAND_ID)
        assertThat(created.sponsorFunderUserId).isEqualTo(FUNDER_ID)
    }

    @Test
    fun withBrandMoneyOffTheBrandIsStillNamedAndNothingIsHeld() {
        // A stale tab must not become a 500. The header, the badge and the link
        // all work; the event simply funds nothing.
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }
        funding = brandFunding(moneyAllowed = false)

        val created =
            service().create(
                organizer(),
                createDto(sponsorId = BRAND_ID, sponsorAmount = BigDecimal("300")),
            )

        assertThat(created.sponsorName).isEqualTo("NORDWING")
        assertThat(created.sponsorAmount).isEqualByComparingTo("0.00")
        assertThat(created.sponsorFunderUserId).isNull()
        assertThat(reserveCalls()).isEmpty()
    }

    @Test
    fun aCreditOnlySponsorIsKeptButCanNeverCarryMoney() {
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }

        val created =
            service().create(organizer(), createDto(sponsorName = "NORDWING", sponsorAccent = "#C9D645"))

        assertThat(created.sponsorName).isEqualTo("NORDWING")
        assertThat(created.sponsorId).isNull()
        // The client's colour is honoured — there is no kit to take one from —
        // and stored the way the brand kit stores it, so the two never differ
        // by case.
        assertThat(created.sponsorAccent).isEqualTo("#c9d645")
        assertThat(created.sponsorAmount).isEqualByComparingTo("0.00")
        assertThat(reserveCalls()).isEmpty()
    }

    @Test
    fun aBrandThatCannotCoverItsOwnContributionIsRefusedByName() {
        // The refusal must name the brand, not the organizer — it is not the
        // organizer's balance that came up short.
        given(tournamentRepository.save(nn(any(Tournament::class.java)))).willAnswer { it.arguments[0] }
        given(moneyService.hasMoneyOnBalance(nn(any(User::class.java)), nn(any(BigDecimal::class.java))))
            .willReturn(false)
        funding = brandFunding()

        assertThatThrownBy {
            service(paidEnabled = true, enforce = true).create(
                organizer(),
                createDto(sponsorId = BRAND_ID, sponsorAmount = BigDecimal("300")),
            )
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("NORDWING does not have enough")
            .isInstanceOf(CodedApiException::class.java)
            .extracting { (it as CodedApiException).code }
            .isEqualTo(ApiErrorCode.SPONSOR_INSUFFICIENT_FUNDS)
    }

    /** (userId, amount) of every escrow taken, in the order it was taken. */
    private fun reserveCalls(): List<Pair<Long, BigDecimal>> =
        org.mockito.Mockito
            .mockingDetails(moneyService)
            .invocations
            .filter { it.method.name == "reserve" && it.arguments.size == 4 }
            .map { (it.arguments[0] as User).id!! to (it.arguments[3] as BigDecimal) }

    private fun brandFunding(
        maxBoost: BigDecimal = BigDecimal("25000"),
        moneyAllowed: Boolean = true,
        campaignId: Long? = null,
        remainingCampaignBudget: BigDecimal? = null,
    ) = SponsorFunding(
        sponsorId = BRAND_ID,
        slug = "nordwing",
        name = "NORDWING",
        logoUrl = null,
        accent = "#c9d645",
        funder = User(id = FUNDER_ID, email = "f@example.com", nickname = "billing", roles = listOf(UserRole.USER)),
        maxBoostUsd = maxBoost,
        minBoostUsd = BigDecimal("50"),
        moneyAllowed = moneyAllowed,
        campaignId = campaignId,
        remainingCampaignBudget = remainingCampaignBudget,
    )

    private fun createDto(
        startsAt: Instant = Instant.now().plus(Duration.ofHours(1)),
        durationMins: Int = 60,
        timeBaseMs: Int = 180_000,
        timeIncrementMs: Int = 0,
        lateJoinMins: Int? = null,
        ratingMin: Int? = null,
        ratingMax: Int? = null,
        visibility: TournamentVisibility = TournamentVisibility.PUBLIC,
        prizeModel: TournamentPrizeModel = TournamentPrizeModel.FREE,
        entryFee: BigDecimal = BigDecimal.ZERO,
        prizeFund: List<BigDecimal> = emptyList(),
        sponsorId: Long? = null,
        sponsorName: String? = null,
        sponsorAccent: String? = null,
        sponsorAmount: BigDecimal = BigDecimal.ZERO,
        campaignId: Long? = null,
        minReputation: Int = 0,
        youth: Boolean = false,
    ) = TournamentCreateDto(
        name = "Friday Night Blitz",
        minReputation = minReputation,
        youth = youth,
        visibility = visibility,
        timeBaseMs = timeBaseMs,
        timeIncrementMs = timeIncrementMs,
        startsAt = startsAt.toEpochMilli(),
        durationMins = durationMins,
        lateJoinMins = lateJoinMins,
        ratingMin = ratingMin,
        ratingMax = ratingMax,
        prizeModel = prizeModel,
        entryFee = entryFee,
        prizeFund = prizeFund,
        sponsorId = sponsorId,
        sponsorName = sponsorName,
        sponsorAccent = sponsorAccent,
        sponsorAmount = sponsorAmount,
        campaignId = campaignId,
    )

    private fun saved(
        status: TournamentStatus = TournamentStatus.SCHEDULED,
        visibility: TournamentVisibility = TournamentVisibility.PUBLIC,
        inviteToken: String? = null,
        prizeModel: TournamentPrizeModel = TournamentPrizeModel.FREE,
        entryFee: BigDecimal = BigDecimal.ZERO,
        maxPlayers: Int = 100,
        minReputation: Int = 0,
    ): Tournament {
        val now = Instant.now()

        return Tournament(
            id = "tourney000001",
            name = "Friday Night Blitz",
            slug = "fnb9xk2",
            visibility = visibility,
            inviteToken = inviteToken,
            status = status,
            organizer = organizer(),
            startsAt = now.plus(Duration.ofHours(1)),
            endsAt = now.plus(Duration.ofHours(2)),
            durationMins = 60,
            maxPlayers = maxPlayers,
            minReputation = minReputation,
            prizeModel = prizeModel,
            entryFee = entryFee,
        )
    }

    private fun registered(
        tournament: Tournament,
        entryPaid: BigDecimal = BigDecimal.ZERO,
    ) = TournamentPlayer(
        id = 1L,
        tournament = tournament,
        user = player(),
        entryPaid = entryPaid,
    )

    private fun entrant(reputation: Int = 80) =
        TournamentEntrant(
            userId = PLAYER_ID,
            rating = 1500,
            gamesPlayed = 100,
            reputation = reputation,
            accountLocked = false,
            bandAllowsTournaments = true,
            balanceCovers = true,
            hasRecordingConsent = true,
        )

    private fun organizer() =
        User(
            id = ORGANIZER_ID,
            email = "organizer@example.com",
            nickname = "organizer",
            roles = listOf(UserRole.USER),
        )

    private fun player() =
        User(
            id = PLAYER_ID,
            email = "player@example.com",
            nickname = "player",
            roles = listOf(UserRole.USER),
        )

    private companion object {
        const val ORGANIZER_ID = 1L
        const val PLAYER_ID = 7L
        const val BRAND_ID = 42L

        /** The brand's billing member — a different person from the organizer. */
        const val FUNDER_ID = 77L
        const val CAMPAIGN_ID = 7L
    }
}
