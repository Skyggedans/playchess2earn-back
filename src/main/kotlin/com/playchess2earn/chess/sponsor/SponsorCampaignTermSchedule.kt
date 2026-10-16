package com.playchess2earn.chess.sponsor

/** The hourly sweep that closes campaigns whose term is over. TODO(EG-606): not scheduled yet. */
class SponsorCampaignTermSchedule(
    private val campaignService: SponsorCampaignService,
) {
    fun sweep() = Unit
}
