package com.playchess2earn.chess.kickstarter

import com.playchess2earn.chess.kickstarter.dto.CreatorApplicationDto
import com.playchess2earn.chess.kickstarter.dto.CreatorPlatformDto
import com.playchess2earn.chess.kickstarter.dto.KickstarterCampaignDto
import com.playchess2earn.chess.kickstarter.dto.NewPublicationDto
import com.playchess2earn.chess.shared.event.SendEmailEvent
import com.playchess2earn.chess.shared.exception.ApiException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.context.ApplicationEventPublisher

class CreatorProgramFlowTest {
    private val influencers = FakeInfluencerRepository()
    private val platforms = FakeInfluencerPlatformRepository()
    private val publications = FakePublicationRepository()
    private val tags = FakeRefTagRepository()
    private val results = FakeTagResultRepository()
    private val payouts = FakePayoutRepository()
    private val campaignRows = KickstarterFakes.campaign()
    private val campaign: KickstarterCampaignService = KickstarterCampaignService(campaignRows)
    private val stats: KickstarterStatsService = KickstarterStatsService(tags, FakeRefClickRepository(), FakeLaunchSubscriptionRepository())
    private val pool: CreatorPoolService = CreatorPoolService(influencers, publications, tags, results, campaign)
    private val mails = mutableListOf<SendEmailEvent>()
    private val events = ApplicationEventPublisher { mails += it as SendEmailEvent }

    private val program =
        CreatorProgramService(influencers, platforms, publications, tags, results, stats, pool, { _, _ -> }, events, "https://playinchess.com")
    private val admin =
        CreatorAdminService(
            influencers,
            platforms,
            publications,
            tags,
            RefTagService(tags),
            results,
            payouts,
            stats,
            pool,
            campaign,
            events,
            "https://playinchess.com",
        )

    private fun application(
        nickname: String,
        email: String,
        website: String? = null,
    ) = CreatorApplicationDto(
        displayName = nickname,
        nickname = nickname,
        email = email,
        country = "de",
        platforms =
            listOf(
                CreatorPlatformDto(CreatorPlatform.YOUTUBE, "https://youtube.com/@$nickname", 10_000),
                CreatorPlatformDto(CreatorPlatform.TWITCH, "https://twitch.tv/$nickname", 500),
            ),
        contentLanguage = "English",
        hasAcceptedTerms = true,
        hasAcceptedDataProcessing = true,
        hasPledgedAdDisclosure = true,
        website = website,
    )

    /** Applies, confirms by the mailed link and returns the creator's id. */
    private fun confirmedCreator(
        nickname: String,
        email: String,
    ): Long {
        program.apply(application(nickname, email), ip = "1.2.3.4")

        val token = (mails.last().email.variables["ctaUrl"] as String).substringAfter("confirm=")

        assertThat(program.confirm(token)).isTrue()

        return influencers.findByEmail(email)!!.id!!
    }

    @Test
    fun `an application is stored pending with its channels and mails a confirmation link`() {
        program.apply(application("ChessQueen", "Queen@Example.com"), ip = "1.2.3.4")

        val saved = influencers.rows.single()

        assertThat(saved.status).isEqualTo(InfluencerStatus.PENDING)
        assertThat(saved.email).isEqualTo("queen@example.com")
        assertThat(saved.country).isEqualTo("DE")
        assertThat(platforms.rows.map { it.platform }).containsExactly(CreatorPlatform.YOUTUBE, CreatorPlatform.TWITCH)
        assertThat(mails.single().email.variables["ctaUrl"] as String).startsWith("https://playinchess.com/kickstarter/creators?confirm=")
    }

    @Test
    fun `a filled honeypot and a second application from the same address store nothing more`() {
        program.apply(application("Bot", "bot@example.com", website = "x"), ip = "1.2.3.4")
        program.apply(application("ChessQueen", "queen@example.com"), ip = "1.2.3.4")
        program.apply(application("ChessQueen2", "queen@example.com"), ip = "1.2.3.4")

        assertThat(influencers.rows).hasSize(1)
        assertThat(mails).hasSize(1)
    }

    @Test
    fun `an unconfirmed application cannot be approved`() {
        program.apply(application("ChessQueen", "queen@example.com"), ip = "1.2.3.4")

        assertThatThrownBy { admin.approve(influencers.rows.single().id!!) }.isInstanceOf(ApiException::class.java)
    }

    @Test
    fun `approval issues a base tag and a tag per taggable channel and mails the links`() {
        val id = confirmedCreator("ChessQueen", "queen@example.com")

        val approved = admin.approve(id)

        assertThat(approved.status).isEqualTo(InfluencerStatus.APPROVED)
        assertThat(approved.tags).containsExactly("chessqueen", "chessqueen-yt")
        assertThat(mails.last().email.variables["body"] as String)
            .contains("https://playinchess.com/r/chessqueen", "https://playinchess.com/r/chessqueen-yt", "#ad")
    }

    @Test
    fun `a second approval keeps the tags already handed out`() {
        val id = confirmedCreator("ChessQueen", "queen@example.com")

        val _first = admin.approve(id)
        val second = admin.approve(id)

        assertThat(second.tags).containsExactly("chessqueen", "chessqueen-yt")
        assertThat(tags.rows).hasSize(2)
    }

    @Test
    fun `only approved creators with a verified publication share the pool, summed across their tags`() {
        val queen = confirmedCreator("Queen", "queen@example.com")
        val rook = confirmedCreator("Rook", "rook@example.com")
        val pawn = confirmedCreator("Pawn", "pawn@example.com")

        listOf(queen, rook, pawn).forEach { admin.approve(it) }

        program.addPublication("queen@example.com", NewPublicationDto("https://youtube.com/watch?v=1", CreatorPlatform.YOUTUBE, "2027-01-10"))
        program.addPublication("rook@example.com", NewPublicationDto("https://youtube.com/watch?v=2", CreatorPlatform.YOUTUBE, "2027-01-11"))
        publications.rows.filter { it.influencerId == queen }.forEach { publications.save(it.copy(verified = true)) }

        admin.importResults("refTag,pledges,amount\nqueen,2,100.00\nqueen-yt,3,300.00\nrook-yt,9,900.00\npawn,1,50.00")
        campaign.update(KickstarterCampaignDto(KickstarterCampaignStatus.FUNDED, collectedCents = 1_000_000))

        val result = admin.pool()

        assertThat(result.poolCents).isEqualTo(20_000)
        assertThat(result.shares.single { it.influencerId == queen }.shareCents).isEqualTo(20_000)
        assertThat(result.shares.single { it.influencerId == queen }.basisCents).isEqualTo(40_000)
        assertThat(result.shares.single { it.influencerId == rook }.shareCents).isZero()
        assertThat(result.shares.single { it.influencerId == pawn }.shareCents).isZero()
    }

    @Test
    fun `payouts are written only for a funded campaign and a paid one is never rewritten`() {
        val queen = confirmedCreator("Queen", "queen@example.com")

        admin.approve(queen)
        program.addPublication("queen@example.com", NewPublicationDto("https://youtube.com/watch?v=1", CreatorPlatform.YOUTUBE, "2027-01-10"))
        publications.rows.forEach { publications.save(it.copy(verified = true)) }
        admin.importResults("refTag,pledges,amount\nqueen,2,100.00")

        assertThatThrownBy { admin.generatePayouts() }.isInstanceOf(ApiException::class.java)

        campaign.update(KickstarterCampaignDto(KickstarterCampaignStatus.FUNDED, collectedCents = 1_000_000))

        val payout = admin.generatePayouts().single()

        assertThat(payout.amountCents).isEqualTo(20_000)
        assertThat(payout.status).isEqualTo(KickstarterPayoutStatus.TO_PAY)

        payouts.save(payouts.rows.single().copy(status = KickstarterPayoutStatus.PAID))
        campaign.update(KickstarterCampaignDto(KickstarterCampaignStatus.FUNDED, collectedCents = 2_000_000))

        assertThat(admin.generatePayouts().single().amountCents).isEqualTo(20_000)
    }

    @Test
    fun `a payouts export never carries a formula a spreadsheet would run`() {
        assertThat(Csv.cell("=HYPERLINK(\"x\")")).isEqualTo("\"'=HYPERLINK(\"\"x\"\")\"")
        assertThat(Csv.dollars(123_405)).isEqualTo("1234.05")
    }
}
