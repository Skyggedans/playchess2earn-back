package com.playchess2earn.chess.kickstarter

import com.playchess2earn.chess.kickstarter.dto.KickstarterContentDto
import com.playchess2earn.chess.kickstarter.dto.KickstarterFaqDto
import com.playchess2earn.chess.kickstarter.dto.KickstarterLandingDto
import com.playchess2earn.chess.kickstarter.dto.KickstarterPollDto
import com.playchess2earn.chess.kickstarter.dto.KickstarterTierDto
import com.playchess2earn.chess.kickstarter.dto.toDto
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest

/**
 * The landing's editable text (EG-876): one row, id 1, edited in the admin as
 * plain text so nothing about the campaign lives in code.
 *
 * - [faqText]: blocks separated by a blank line, the question on the first
 *   line and the answer on the rest.
 * - [tiersText]: one tier a line, `name | description | price | delivery`;
 *   an unknown price or date is written `[TBD]` and shown as such.
 * - [pollOptionsText]: one option a line.
 */
@Entity
@Table(name = "kickstarter_content")
class KickstarterContent(
    @Id
    val id: Long = SINGLETON_ID,
    @Column(name = "faq_text", length = 20_000)
    val faqText: String? = null,
    @Column(name = "tiers_text", length = 10_000)
    val tiersText: String? = null,
    @Column(name = "poll_question", length = 300)
    val pollQuestion: String? = null,
    @Column(name = "poll_options_text", length = 2_000)
    val pollOptionsText: String? = null,
    @Column(name = "poll_open", nullable = false)
    val isPollOpen: Boolean = false,
) : AbstractEntity() {
    companion object {
        const val SINGLETON_ID = 1L
    }
}

fun KickstarterContent.copy(
    faqText: String? = this.faqText,
    tiersText: String? = this.tiersText,
    pollQuestion: String? = this.pollQuestion,
    pollOptionsText: String? = this.pollOptionsText,
    isPollOpen: Boolean = this.isPollOpen,
): KickstarterContent =
    KickstarterContent(
        faqText = faqText,
        tiersText = tiersText,
        pollQuestion = pollQuestion,
        pollOptionsText = pollOptionsText,
        isPollOpen = isPollOpen,
    ).apply {
        createdAt = this@copy.createdAt
    }

interface KickstarterContentRepository : JpaRepository<KickstarterContent, Long>

/**
 * One vote in the landing's poll. [voterKey] is `user:{id}` for an account
 * and `email:{normalized}` for a guest, unique per poll, so an account or an
 * address counts once. [pollKey] is the question's hash: a new question
 * starts a new count without deleting the old one.
 */
@Entity
@Table(
    name = "kickstarter_votes",
    uniqueConstraints = [UniqueConstraint(name = "uq_kickstarter_votes_voter", columnNames = ["poll_key", "voter_key"])],
    indexes = [Index(name = "idx_kickstarter_votes_poll", columnList = "poll_key")],
)
class KickstarterVote(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,
    @Column(name = "poll_key", nullable = false, length = 64)
    val pollKey: String,
    @Column(name = "voter_key", nullable = false, length = 280)
    val voterKey: String,
    @Column(name = "option_index", nullable = false)
    val optionIndex: Int,
) : AbstractEntity()

interface KickstarterVoteRepository : JpaRepository<KickstarterVote, Long> {
    fun findByPollKeyAndVoterKey(
        pollKey: String,
        voterKey: String,
    ): KickstarterVote?

    fun findAllByPollKey(pollKey: String): List<KickstarterVote>
}

/**
 * The landing's data in one read (EG-876): the campaign, the subscriber count
 * when the admin shows it, the FAQ, the reward tiers and the poll.
 */
@Service
class KickstarterLandingService(
    private val campaign: KickstarterCampaignService,
    private val subscriptions: LaunchSubscriptionRepository,
    private val content: KickstarterContentRepository,
    private val votes: KickstarterVoteRepository,
    private val tagService: RefTagService,
    private val tags: KickstarterRefTagRepository,
) {
    @Transactional(readOnly = true)
    fun page(viewerUserId: Long?): KickstarterLandingDto {
        val current = campaign.current()
        val text = current()
        val count = if (current.showSubscriberCount) subscriptions.countByConfirmedAtIsNotNull() else null

        return KickstarterLandingDto(
            campaign = current.toDto(),
            subscriberCount = count?.takeIf { it >= current.subscriberCountThreshold },
            faq = faqOf(text?.faqText),
            tiers = tiersOf(text?.tiersText),
            poll = text?.let { pollOf(it, viewerUserId?.let { id -> "user:$id" }) },
        )
    }

    @Transactional(readOnly = true)
    fun content(): KickstarterContentDto = (current() ?: KickstarterContent()).toDto()

    @Transactional
    fun saveContent(dto: KickstarterContentDto): KickstarterContentDto =
        content
            .save(
                KickstarterContent(
                    faqText = dto.faqText,
                    tiersText = dto.tiersText,
                    pollQuestion = dto.pollQuestion?.trim()?.ifEmpty { null },
                    pollOptionsText = dto.pollOptionsText,
                    isPollOpen = dto.isPollOpen,
                ),
            ).toDto()

    /** Counts a vote once per account or email; a repeat leaves the first choice. */
    @Transactional
    fun vote(
        optionIndex: Int,
        userId: Long?,
        email: String?,
    ): KickstarterPollDto {
        val text = current()
        val question = text?.pollQuestion
        val options = optionsOf(text?.pollOptionsText)

        if (text == null || question == null || !text.isPollOpen) throw ApiException(HttpStatus.CONFLICT, "The poll is closed")

        if (optionIndex !in options.indices) throw ApiException(HttpStatus.BAD_REQUEST, "No such option")

        val voter =
            when {
                userId != null -> "user:$userId"
                !email.isNullOrBlank() -> "email:${email.trim().lowercase()}"
                else -> throw ApiException(HttpStatus.BAD_REQUEST, "Sign in or give an email to vote")
            }

        val key = pollKey(question)

        if (votes.findByPollKeyAndVoterKey(key, voter) == null) {
            val _ = votes.save(KickstarterVote(pollKey = key, voterKey = voter, optionIndex = optionIndex))
        }

        return pollOf(text, voter)!!
    }

    /** The signed-in account's own tag for the Share button, made once. */
    @Transactional
    fun shareTag(
        userId: Long,
        nickname: String,
    ): String {
        tags.findByUserId(userId)?.let { return it.tag }

        return tagService.issueForUser(userId, nickname).tag
    }

    private fun current(): KickstarterContent? = content.findById(KickstarterContent.SINGLETON_ID).orElse(null)

    private fun pollOf(
        text: KickstarterContent,
        voter: String?,
    ): KickstarterPollDto? {
        val question = text.pollQuestion ?: return null
        val options = optionsOf(text.pollOptionsText)

        if (options.isEmpty()) return null

        val key = pollKey(question)
        val cast = votes.findAllByPollKey(key)

        return KickstarterPollDto(
            question = question,
            options = options,
            counts = options.indices.map { index -> cast.count { it.optionIndex == index } },
            isOpen = text.isPollOpen,
            myChoice = voter?.let { cast.firstOrNull { vote -> vote.voterKey == it }?.optionIndex },
        )
    }

    private companion object {
        fun optionsOf(text: String?): List<String> = text.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }

        fun faqOf(text: String?): List<KickstarterFaqDto> =
            text
                .orEmpty()
                .replace("\r", "")
                .split(Regex("\n\\s*\n"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map {
                    val lines = it.lines()

                    KickstarterFaqDto(question = lines.first().trim(), answer = lines.drop(1).joinToString("\n").trim())
                }

        fun tiersOf(text: String?): List<KickstarterTierDto> =
            text
                .orEmpty()
                .lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map {
                    val cells = it.split('|').map { cell -> cell.trim() }

                    KickstarterTierDto(
                        name = cells[0],
                        description = cells.getOrNull(1).orEmpty(),
                        price = cells.getOrNull(2)?.ifEmpty { null } ?: TBD,
                        delivery = cells.getOrNull(3)?.ifEmpty { null } ?: TBD,
                    )
                }

        fun pollKey(question: String): String =
            MessageDigest
                .getInstance("SHA-256")
                .digest(question.trim().toByteArray())
                .joinToString("") { "%02x".format(it) }

        const val TBD = "[TBD]"
    }
}
