package com.playchess2earn.chess.kickstarter

import com.playchess2earn.chess.email.EmailDto
import com.playchess2earn.chess.kickstarter.dto.CreatorApplicationDto
import com.playchess2earn.chess.kickstarter.dto.CreatorDashboardDto
import com.playchess2earn.chess.kickstarter.dto.CreatorPublicationDto
import com.playchess2earn.chess.kickstarter.dto.NewPublicationDto
import com.playchess2earn.chess.kickstarter.dto.toDto
import com.playchess2earn.chess.shared.event.SendEmailEvent
import com.playchess2earn.chess.shared.exception.ApiException
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Date

/**
 * The creator's side of the partner program (EG-875): applying, confirming the
 * application's email, and the dashboard a signed-in creator sees.
 *
 * The dashboard belongs to the account whose confirmed email is the one the
 * application gave — no separate creator login, and no way to read another
 * creator's numbers by guessing an id.
 */
@Service
class CreatorProgramService(
    private val influencers: InfluencerRepository,
    private val platforms: InfluencerPlatformRepository,
    private val publications: InfluencerPublicationRepository,
    private val tags: KickstarterRefTagRepository,
    private val results: KickstarterTagResultRepository,
    private val stats: KickstarterStatsService,
    private val pool: CreatorPoolService,
    private val limiter: LaunchSubscriptionLimiter,
    private val events: ApplicationEventPublisher,
    @param:Value("\${urls.web-client:https://playinchess.com}")
    private val webClientBaseUrl: String,
) {
    /** Always answers the same, whether the address applied before or a bot filled the honeypot. */
    @Transactional
    fun apply(
        dto: CreatorApplicationDto,
        ip: String?,
    ) {
        if (!dto.website.isNullOrBlank()) return

        val email = dto.email.trim().lowercase()

        if (influencers.findByEmail(email) != null) return

        limiter.check(ip, email)

        val token = newToken()

        val saved =
            influencers.save(
                Influencer(
                    nickname = dto.nickname.trim(),
                    email = email,
                    displayName = dto.displayName.trim(),
                    country = dto.country.uppercase(),
                    contentLanguage = dto.contentLanguage.trim(),
                    comment = dto.comment?.trim()?.ifEmpty { null },
                    confirmTokenHash = hash(token),
                    agreedAt = Date(),
                ),
            )

        dto.platforms.forEach {
            val _ =
                platforms.save(
                    InfluencerPlatform(
                        influencerId = saved.id!!,
                        platform = it.platform,
                        url = it.url.trim(),
                        audience = it.audience,
                    ),
                )
        }

        mail(
            to = email,
            subject = "Confirm your PlayInChess creator application",
            title = "Confirm your application",
            body =
                "Thanks for applying to the PlayInChess Board creator program. Confirm your email and we will review " +
                    "your application; you will hear from us either way.",
            ctaLabel = "Confirm my email",
            ctaUrl = "$webClientBaseUrl/kickstarter/creators?confirm=$token",
        )
    }

    @Transactional
    fun confirm(token: String): Boolean {
        val influencer = influencers.findByConfirmTokenHash(hash(token.trim())) ?: return false

        if (influencer.emailConfirmedAt == null) {
            val _ = influencers.save(influencer.copy(emailConfirmedAt = Date()))
        }

        return true
    }

    /** The dashboard of the creator whose application used [accountEmail], or 404. */
    @Transactional(readOnly = true)
    fun dashboard(accountEmail: String): CreatorDashboardDto {
        val influencer = mine(accountEmail)
        val id = influencer.id!!
        val owned = tags.findAllByInfluencerId(id)
        val funnel = stats.byInfluencer().firstOrNull { it.influencerId == id }
        val tagResults = owned.mapNotNull { results.findByTag(it.tag) }
        val share = pool.preview().shares.firstOrNull { it.influencerId == id }

        return CreatorDashboardDto(
            status = influencer.status,
            isEmailConfirmed = influencer.emailConfirmedAt != null,
            links = owned.sortedBy { it.tag }.map { "$webClientBaseUrl/r/${it.tag}" },
            clicks = funnel?.clicks ?: 0,
            subscriptions = funnel?.subscriptions ?: 0,
            pledges = tagResults.sumOf { it.pledges },
            pledgedCents = tagResults.sumOf { it.amountCents - it.droppedCents },
            estimatedShareCents = share?.shareCents,
            publications = publications.findAllByInfluencerIdOrderByPublishedOnDesc(id).map { it.toDto() },
        )
    }

    @Transactional
    fun addPublication(
        accountEmail: String,
        dto: NewPublicationDto,
    ): CreatorPublicationDto {
        val influencer = mine(accountEmail)

        if (influencer.status == InfluencerStatus.REJECTED) {
            throw ApiException(HttpStatus.CONFLICT, "This application was not accepted")
        }

        return publications
            .save(
                InfluencerPublication(
                    influencerId = influencer.id!!,
                    url = dto.url.trim(),
                    platform = dto.platform,
                    publishedOn = dto.publishedOnDate(),
                ),
            ).toDto()
    }

    private fun mine(accountEmail: String): Influencer =
        influencers.findByEmail(accountEmail.trim().lowercase())
            ?: throw ApiException(HttpStatus.NOT_FOUND, "No creator application for this account")

    private fun mail(
        to: String,
        subject: String,
        title: String,
        body: String,
        ctaLabel: String,
        ctaUrl: String,
    ) = events.publishEvent(
        SendEmailEvent(
            EmailDto(
                recipient = to,
                subject = subject,
                templateName = "notification",
                variables = mapOf("title" to title, "body" to body, "ctaLabel" to ctaLabel, "ctaUrl" to ctaUrl),
            ),
        ),
    )

    private fun newToken(): String =
        ByteArray(TOKEN_BYTES)
            .also { random.nextBytes(it) }
            .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    private fun hash(token: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(token.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private companion object {
        const val TOKEN_BYTES = 32
        val random = SecureRandom()
    }
}
