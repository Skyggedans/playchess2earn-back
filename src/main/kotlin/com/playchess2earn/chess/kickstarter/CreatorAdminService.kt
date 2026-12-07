package com.playchess2earn.chess.kickstarter

import com.playchess2earn.chess.email.EmailDto
import com.playchess2earn.chess.kickstarter.dto.AdminFunnelRowDto
import com.playchess2earn.chess.kickstarter.dto.AdminInfluencerDto
import com.playchess2earn.chess.kickstarter.dto.CreatorPoolDto
import com.playchess2earn.chess.kickstarter.dto.CreatorPublicationDto
import com.playchess2earn.chess.kickstarter.dto.KickstarterPayoutDto
import com.playchess2earn.chess.kickstarter.dto.PayoutUpdateDto
import com.playchess2earn.chess.kickstarter.dto.TagResultDto
import com.playchess2earn.chess.kickstarter.dto.toDto
import com.playchess2earn.chess.shared.event.SendEmailEvent
import com.playchess2earn.chess.shared.exception.ApiException
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.Date

/**
 * The admin's side of the partner program (EG-875): reviewing applications,
 * verifying publications, the Kickstarter results, the pool and its payouts.
 * Payouts are settled by hand outside the platform; this only keeps the list.
 */
@Service
class CreatorAdminService(
    private val influencers: InfluencerRepository,
    private val platforms: InfluencerPlatformRepository,
    private val publications: InfluencerPublicationRepository,
    private val tags: KickstarterRefTagRepository,
    private val tagService: RefTagService,
    private val results: KickstarterTagResultRepository,
    private val payouts: KickstarterPayoutRepository,
    private val stats: KickstarterStatsService,
    private val pool: CreatorPoolService,
    private val campaign: KickstarterCampaignService,
    private val events: ApplicationEventPublisher,
    @param:Value("\${urls.web-client:https://playinchess.com}")
    private val webClientBaseUrl: String,
) {
    @Transactional(readOnly = true)
    fun list(
        status: InfluencerStatus?,
        query: String?,
    ): List<AdminInfluencerDto> {
        val needle = query?.trim()?.lowercase()?.ifEmpty { null }

        return influencers
            .findAllByOrderByCreatedAtDescIdDesc()
            .filter { status == null || it.status == status }
            .filter { needle == null || needle in it.nickname.lowercase() || needle in it.email || needle in it.displayName.orEmpty().lowercase() }
            .map(::detail)
    }

    @Transactional
    fun approve(id: Long): AdminInfluencerDto {
        val influencer = find(id)

        if (influencer.emailConfirmedAt == null) throw ApiException(HttpStatus.CONFLICT, "The creator has not confirmed their email yet")

        val owned =
            tags.findAllByInfluencerId(id).ifEmpty {
                val channels = platforms.findAllByInfluencerId(id).mapNotNull { it.platform.refTagPlatform }.distinct()

                tagService.issue(id, influencer.nickname, channels)
            }

        val approved = influencers.save(influencer.copy(status = InfluencerStatus.APPROVED, reviewedAt = Date()))
        val links = owned.sortedBy { it.tag }.joinToString("\n") { "$webClientBaseUrl/r/${it.tag}" }

        events.publishEvent(
            SendEmailEvent(
                EmailDto(
                    recipient = influencer.email,
                    subject = "You're in: your PlayInChess Board creator links",
                    templateName = "notification",
                    variables =
                        mapOf(
                            "title" to "Welcome to the creator program",
                            "body" to
                                "Your application is approved. Use these personal links when you talk about the " +
                                    "PlayInChess Board, one per channel, and mark every post as an ad (#ad / paid " +
                                    "partnership):\n\n$links\n\nAdd each post in your creator dashboard so we can verify it.",
                            "ctaLabel" to "Open my dashboard",
                            "ctaUrl" to "$webClientBaseUrl/kickstarter/creators/me",
                        ),
                ),
            ),
        )

        return detail(approved)
    }

    @Transactional
    fun reject(id: Long): AdminInfluencerDto = detail(influencers.save(find(id).copy(status = InfluencerStatus.REJECTED, reviewedAt = Date())))

    @Transactional
    fun verifyPublication(
        publicationId: Long,
        verified: Boolean,
    ): CreatorPublicationDto {
        val publication =
            publications.findById(publicationId).orElse(null)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "No such publication")

        return publications.save(publication.copy(verified = verified)).toDto()
    }

    /** Every creator tag, for Kickstarter's Promotion → custom referral tags. */
    @Transactional(readOnly = true)
    fun tagsCsv(): String {
        val nicknames = influencers.findAll().associate { it.id to it.nickname }

        val rows =
            tags.findAll().sortedBy { it.tag }.map {
                listOf(it.tag, nicknames[it.influencerId].orEmpty(), it.platform?.name.orEmpty()).joinToString(",") { cell -> Csv.cell(cell) }
            }

        return Csv.document("tag,creator,platform", rows)
    }

    @Transactional
    fun importResults(csv: String): List<TagResultDto> {
        val parsed =
            try {
                KickstarterResultsCsv.parse(csv)
            } catch (e: IllegalArgumentException) {
                throw ApiException(HttpStatus.BAD_REQUEST, e.message ?: "Cannot read the file")
            }

        return parsed.map { upsert(it) }
    }

    @Transactional
    fun upsertResult(dto: TagResultDto): TagResultDto = upsert(dto.toResult())

    @Transactional(readOnly = true)
    fun results(): List<TagResultDto> = results.findAll().sortedBy { it.tag }.map { it.toResult().toDto() }

    /** Clicks → sign-ups → pledges → amount per creator, with the flags worth a look. */
    @Transactional(readOnly = true)
    fun funnel(): List<AdminFunnelRowDto> {
        val resultsByTag = results.findAll().associateBy { it.tag }
        val byId = influencers.findAll().associateBy { it.id }

        return stats.byInfluencer().map { row ->
            val owned = row.tags.mapNotNull { resultsByTag[it.tag]?.toResult() }
            val pledges = owned.sumOf { it.pledges }

            AdminFunnelRowDto(
                influencerId = row.influencerId,
                nickname = byId[row.influencerId]?.nickname,
                status = byId[row.influencerId]?.status,
                clicks = row.clicks,
                subscriptions = row.subscriptions,
                pledges = pledges,
                pledgedCents = owned.sumOf { it.amountCents - it.droppedCents },
                clickToPledgePercent = if (row.clicks == 0L) null else pledges * 100.0 / row.clicks,
                flags = CreatorActivityFlags.of(row.clicks, row.subscriptions, owned),
                tags = row.tags,
            )
        }
    }

    @Transactional(readOnly = true)
    fun pool(): CreatorPoolDto = pool.preview().toDto(influencers.findAll().associate { it.id!! to it.nickname })

    /**
     * Writes the pool's shares into the payout list. Only for a funded
     * campaign; a payout already marked paid is never touched, and a creator
     * whose share fell to nothing keeps no unpaid row.
     */
    @Transactional
    fun generatePayouts(): List<KickstarterPayoutDto> {
        if (!campaign.current().status.isSuccessful) throw ApiException(HttpStatus.CONFLICT, "Payouts open once the campaign is funded")

        pool.preview().shares.forEach { share ->
            val existing = payouts.findByInfluencerId(share.influencerId)

            when {
                existing?.status == KickstarterPayoutStatus.PAID -> {
                    Unit
                }

                share.shareCents > 0 && existing == null -> {
                    val _ = payouts.save(KickstarterPayout(influencerId = share.influencerId, amountCents = share.shareCents))
                }

                share.shareCents > 0 -> {
                    val _ = payouts.save(existing!!.copy(amountCents = share.shareCents))
                }

                existing != null -> {
                    payouts.delete(existing)
                }

                else -> {
                    Unit
                }
            }
        }

        return payoutList()
    }

    @Transactional(readOnly = true)
    fun payoutList(): List<KickstarterPayoutDto> {
        val nicknames = influencers.findAll().associate { it.id!! to it.nickname }

        return payouts.findAll().sortedByDescending { it.amountCents }.map { it.toDto(nicknames[it.influencerId]) }
    }

    @Transactional
    fun updatePayout(
        id: Long,
        dto: PayoutUpdateDto,
    ): KickstarterPayoutDto {
        val payout = payouts.findById(id).orElse(null) ?: throw ApiException(HttpStatus.NOT_FOUND, "No such payout")
        val saved =
            payouts.save(
                payout.copy(
                    status = dto.status,
                    paidOn = dto.paidOnDate(),
                    method = dto.method?.trim()?.ifEmpty { null },
                    comment = dto.comment?.trim()?.ifEmpty { null },
                ),
            )

        return saved.toDto(influencers.findById(saved.influencerId).orElse(null)?.nickname)
    }

    @Transactional(readOnly = true)
    fun payoutsCsv(): String {
        val emails = influencers.findAll().associate { it.id!! to it.email }

        val rows =
            payoutList().map {
                listOf(
                    it.nickname.orEmpty(),
                    emails[it.influencerId].orEmpty(),
                    Csv.dollars(it.amountCents),
                    it.status.name,
                    it.paidOn?.toString().orEmpty(),
                    it.method.orEmpty(),
                    it.comment.orEmpty(),
                ).joinToString(",") { cell -> Csv.cell(cell) }
            }

        return Csv.document("creator,email,amount_usd,status,paid_on,method,comment", rows)
    }

    private fun upsert(result: TagResult): TagResultDto {
        val existing = results.findByTag(result.tag)

        val row =
            KickstarterTagResult(
                id = existing?.id,
                tag = result.tag,
                pledges = result.pledges,
                amountCents = result.amountCents,
                droppedPledges = result.droppedPledges,
                droppedCents = result.droppedCents,
                minTierPledges = result.minTierPledges,
                minTierCents = result.minTierCents,
            ).apply { createdAt = existing?.createdAt }

        return results.save(row).toResult().toDto()
    }

    private fun find(id: Long): Influencer = influencers.findById(id).orElse(null) ?: throw ApiException(HttpStatus.NOT_FOUND, "No such creator")

    private fun detail(influencer: Influencer): AdminInfluencerDto {
        val id = influencer.id!!

        return influencer.toDto(
            platforms = platforms.findAllByInfluencerId(id),
            tags = tags.findAllByInfluencerId(id).map { it.tag }.sorted(),
            publications = publications.findAllByInfluencerIdOrderByPublishedOnDesc(id).map { it.toDto() },
        )
    }
}

/** CSV for spreadsheets: every cell quoted, a leading `=+-@` defused. */
object Csv {
    fun cell(value: String): String {
        val safe = if (value.firstOrNull() in setOf('=', '+', '-', '@')) "'$value" else value

        return "\"" + safe.replace("\"", "\"\"") + "\""
    }

    fun document(
        header: String,
        rows: List<String>,
    ): String = (listOf(header) + rows).joinToString("\n", postfix = "\n")

    fun dollars(cents: Long): String = "%d.%02d".format(cents / 100, cents % 100)
}
