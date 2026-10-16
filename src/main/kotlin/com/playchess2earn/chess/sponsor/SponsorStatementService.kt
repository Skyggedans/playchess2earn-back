package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.money.MoneyService
import com.playchess2earn.chess.sponsor.dto.SponsorStatementPageDto
import com.playchess2earn.chess.sponsor.dto.SponsorStatementRowDto
import com.playchess2earn.chess.tournament.TournamentQueryService
import org.springframework.stereotype.Service

/** Not yet written (EG-610): every statement is empty. */
@Service
class SponsorStatementService(
    private val guard: SponsorGuard,
    private val campaignRepository: SponsorCampaignRepository,
    private val campaignEventRepository: SponsorCampaignEventRepository,
    private val tournamentQueryService: TournamentQueryService,
    private val moneyService: MoneyService,
) {
    fun statement(
        slug: String,
        userId: Long,
        campaignId: Long?,
        page: Int,
        size: Int,
    ): SponsorStatementPageDto = SponsorStatementPageDto(items = emptyList(), page = page, size = size, hasMore = false)

    fun export(
        slug: String,
        userId: Long,
        campaignId: Long?,
    ): List<SponsorStatementRowDto> = emptyList()
}
