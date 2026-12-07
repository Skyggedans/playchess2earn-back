package com.playchess2earn.chess.kickstarter

import com.playchess2earn.chess.email.EmailDto
import com.playchess2earn.chess.kickstarter.dto.BackerBadgeDto
import com.playchess2earn.chess.kickstarter.dto.BackerImportResultDto
import com.playchess2earn.chess.kickstarter.dto.BackerWallDto
import com.playchess2earn.chess.kickstarter.dto.BackerWallEntryDto
import com.playchess2earn.chess.kickstarter.dto.MyBackerDto
import com.playchess2earn.chess.shared.event.SendEmailEvent
import com.playchess2earn.chess.shared.exception.ApiException
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Date

/** Puts a backer badge on an account, or takes it off (null). */
fun interface BackerBadgeWriter {
    fun write(
        userId: Long,
        label: String?,
        icon: String?,
    )
}

/** An account's nickname, for the wall's profile link. */
fun interface BackerNicknames {
    fun nicknameOf(userId: Long): String?
}

/**
 * Kickstarter backers (EG-877): the admin's import of the backer report, the
 * player's link of their account by a code mailed to their Kickstarter email,
 * the badge their tier earns, and the opt-in public wall.
 */
@Service
class BackerService(
    private val backers: BackerRepository,
    private val codes: BackerLinkCodeRepository,
    private val badgeTiers: BackerBadgeTierRepository,
    private val nicknames: BackerNicknames,
    private val badgeWriter: BackerBadgeWriter,
    private val limiter: LaunchSubscriptionLimiter,
    private val events: ApplicationEventPublisher,
    private val clock: Clock,
) {
    /**
     * Upserts the report by email. A dropped, refunded or cancelled pledge
     * marks the backer inactive, which takes the badge away; the account link
     * and the wall choice are the player's and stay.
     */
    @Transactional
    fun import(csv: String): BackerImportResultDto {
        val rows =
            try {
                BackerReportCsv.parse(csv)
            } catch (e: IllegalArgumentException) {
                throw ApiException(HttpStatus.BAD_REQUEST, e.message ?: "Cannot read the file")
            }

        var created = 0
        var updated = 0

        rows.forEach { row ->
            val existing = backers.findByEmail(row.email)

            if (existing == null) {
                val _ =
                    backers.save(
                        Backer(
                            email = row.email,
                            name = row.name,
                            tier = row.tier,
                            amountCents = row.amountCents,
                            pledgeStatus = row.status,
                            isActive = row.isActive,
                            backedAt = row.backedAt,
                        ),
                    )
                created++
            } else {
                val next =
                    existing.copy(
                        name = row.name,
                        tier = row.tier,
                        amountCents = row.amountCents,
                        pledgeStatus = row.status,
                        isActive = row.isActive,
                        backedAt = row.backedAt ?: existing.backedAt,
                    )

                if (next.differsFrom(existing)) {
                    val _ = backers.save(next)
                    updated++
                }
            }
        }

        syncAllBadges()

        return BackerImportResultDto(rows = rows.size, created = created, updated = updated)
    }

    /**
     * Mails a six-digit code to [kickstarterEmail] when it is an active,
     * unlinked backer — and says nothing either way, so the form cannot be
     * used to learn who backed.
     */
    @Transactional
    fun requestLink(
        userId: Long,
        kickstarterEmail: String,
        ip: String?,
    ) {
        val email = kickstarterEmail.trim().lowercase()

        limiter.check(ip, email)

        val backer = backers.findByEmail(email) ?: return

        if (!backer.isActive || (backer.linkedUserId != null && backer.linkedUserId != userId)) return

        val code = (random.nextInt(CODE_SPACE)).toString().padStart(CODE_LENGTH, '0')

        codes.findByUserId(userId)?.let { codes.delete(it) }

        val _ =
            codes.save(
                BackerLinkCode(
                    userId = userId,
                    backerId = backer.id!!,
                    codeHash = hash(code),
                    expiresAt = Date.from(clock.instant().plus(CODE_LIFETIME)),
                ),
            )

        mail(
            to = email,
            subject = "Your PlayInChess backer code",
            title = "Your code: $code",
            body = "Enter this code on PlayInChess to link your Kickstarter pledge to your account. It works for 15 minutes.",
            extra = mapOf("code" to code),
        )
    }

    /** Links the account once the mailed code is right; five wrong tries end the attempt. */
    @Transactional
    fun confirmLink(
        userId: Long,
        code: String,
    ) {
        val pending = codes.findByUserId(userId) ?: throw ApiException(HttpStatus.NOT_FOUND, "Ask for a new code")

        if (pending.attempts >= MAX_ATTEMPTS) throw ApiException(HttpStatus.TOO_MANY_REQUESTS, "Too many wrong codes. Ask for a new one")

        if (pending.expiresAt.toInstant().isBefore(clock.instant())) throw ApiException(HttpStatus.GONE, "This code has expired. Ask for a new one")

        if (hash(code.trim()) != pending.codeHash) {
            val _ =
                codes.save(
                    BackerLinkCode(
                        id = pending.id,
                        userId = pending.userId,
                        backerId = pending.backerId,
                        codeHash = pending.codeHash,
                        expiresAt = pending.expiresAt,
                        attempts = pending.attempts + 1,
                    ),
                )

            throw ApiException(HttpStatus.BAD_REQUEST, "That code is not right")
        }

        val backer = backers.findById(pending.backerId).orElse(null) ?: throw ApiException(HttpStatus.NOT_FOUND, "Ask for a new code")

        if (backer.linkedUserId != null && backer.linkedUserId != userId) throw ApiException(HttpStatus.CONFLICT, "This pledge is linked to another account")

        val linked = backers.save(backer.copy(linkedUserId = userId))

        sync(linked)
        codes.delete(pending)
        invite(backer.email)
    }

    /**
     * The account's backer status. An account whose own email is confirmed
     * and is an active backer's is linked here without a code: the confirmed
     * email already proves the address.
     */
    @Transactional
    fun mine(
        userId: Long,
        accountEmail: String,
        isAccountEmailConfirmed: Boolean,
    ): MyBackerDto {
        var backer = backers.findByLinkedUserId(userId)

        if (backer == null && isAccountEmailConfirmed) {
            val candidate = backers.findByEmail(accountEmail.trim().lowercase())

            if (candidate != null && candidate.isActive && candidate.linkedUserId == null) {
                backer = backers.save(candidate.copy(linkedUserId = userId))
                sync(backer)
                invite(candidate.email)
            }
        }

        return MyBackerDto(
            isLinked = backer != null,
            isActive = backer?.isActive ?: false,
            tier = backer?.tier,
            badge = backer?.let(::badgeOf),
            showPublicly = backer?.showPublicly ?: false,
            publicName = backer?.publicName,
        )
    }

    @Transactional
    fun updateWall(
        userId: Long,
        showPublicly: Boolean,
        publicName: String?,
    ) {
        val backer = backers.findByLinkedUserId(userId) ?: throw ApiException(HttpStatus.NOT_FOUND, "No backer linked to this account")

        val _ = backers.save(backer.copy(showPublicly = showPublicly, publicName = publicName?.trim()?.take(PUBLIC_NAME_MAX)?.ifEmpty { null }))
    }

    /** The badge [userId] wears, or null: no linked backer, or a pledge no longer active. */
    @Transactional(readOnly = true)
    fun badgeFor(userId: Long): BackerBadgeDto? = backers.findByLinkedUserId(userId)?.takeIf { it.isActive }?.let(::badgeOf)

    @Transactional(readOnly = true)
    fun badgesFor(userIds: Collection<Long>): Map<Long, BackerBadgeDto> {
        if (userIds.isEmpty()) return emptyMap()

        val tiers = badgeTiers.findAll().associateBy { it.tier }

        return backers
            .findAllByLinkedUserIdIn(userIds)
            .filter { it.isActive }
            .associate { it.linkedUserId!! to badgeOf(it, tiers) }
    }

    /** The opt-in wall: tier rank first, then the date of the pledge; never an email or an amount. */
    @Transactional(readOnly = true)
    fun wall(
        page: Int,
        query: String?,
    ): BackerWallDto {
        val tiers = badgeTiers.findAll().associateBy { it.tier }
        val needle = query?.trim()?.lowercase()?.ifEmpty { null }

        val entries =
            backers
                .findAllByIsActiveTrueAndShowPubliclyTrue()
                .map { it to displayName(it) }
                .filter { (_, name) -> needle == null || needle in name.lowercase() }
                .sortedWith(
                    compareBy<Pair<Backer, String>> { (backer, _) -> tiers[backer.tier]?.rank ?: Int.MAX_VALUE }
                        .thenBy { (backer, _) -> backer.backedAt?.time ?: Long.MAX_VALUE },
                )

        val from = (page.coerceAtLeast(0) * PAGE_SIZE).coerceAtMost(entries.size)

        return BackerWallDto(
            entries =
                entries.subList(from, (from + PAGE_SIZE).coerceAtMost(entries.size)).map { (backer, name) ->
                    val badge = badgeOf(backer, tiers)

                    BackerWallEntryDto(
                        name = name,
                        badgeLabel = badge.label,
                        badgeIcon = badge.icon,
                        profileNickname = backer.linkedUserId?.let(nicknames::nicknameOf),
                    )
                },
            total = entries.size,
            page = page,
            pageSize = PAGE_SIZE,
        )
    }

    /** The badge tiers as the admin writes them; every linked account's badge follows. */
    @Transactional(readOnly = true)
    fun badgeTiers(): List<BackerBadgeTier> = badgeTiers.findAll().sortedBy { it.rank }

    @Transactional
    fun saveBadgeTiers(tiers: List<BackerBadgeTier>): List<BackerBadgeTier> {
        badgeTiers.deleteAll()

        val saved = tiers.map { badgeTiers.save(it) }

        syncAllBadges()

        return saved.sortedBy { it.rank }
    }

    /** Every linked account's badge rewritten from its backer row: after an import or a tier change. */
    private fun syncAllBadges() {
        val tiers = badgeTiers.findAll().associateBy { it.tier }

        backers.findAll().filter { it.linkedUserId != null }.forEach { sync(it, tiers) }
    }

    private fun sync(
        backer: Backer,
        tiers: Map<String, BackerBadgeTier> = badgeTiers.findAll().associateBy { it.tier },
    ) {
        val userId = backer.linkedUserId ?: return
        val badge = if (backer.isActive) badgeOf(backer, tiers) else null

        badgeWriter.write(userId, badge?.label, badge?.icon)
    }

    private fun displayName(backer: Backer): String =
        backer.publicName ?: backer.linkedUserId?.let(nicknames::nicknameOf) ?: backer.name

    private fun badgeOf(backer: Backer): BackerBadgeDto = badgeOf(backer, badgeTiers.findAll().associateBy { it.tier })

    private fun badgeOf(
        backer: Backer,
        tiers: Map<String, BackerBadgeTier>,
    ): BackerBadgeDto =
        tiers[backer.tier]?.let { BackerBadgeDto(label = it.label, icon = it.icon, tier = backer.tier) }
            ?: BackerBadgeDto(label = DEFAULT_LABEL, icon = DEFAULT_ICON, tier = backer.tier)

    private fun invite(email: String) =
        mail(
            to = email,
            subject = "Your Kickstarter backer badge is on",
            title = "Thank you for backing the PlayInChess Board",
            body =
                "Your pledge is linked to your PlayInChess account and your backer badge now shows on your profile. " +
                    "You can also appear on the public backers wall — turn on \"Show me on the backers wall\" in your profile.",
            extra = mapOf("ctaLabel" to "Open my profile", "ctaUrl" to "/@me"),
        )

    private fun mail(
        to: String,
        subject: String,
        title: String,
        body: String,
        extra: Map<String, Any>,
    ) = events.publishEvent(
        SendEmailEvent(
            EmailDto(
                recipient = to,
                subject = subject,
                templateName = "notification",
                variables = mapOf("title" to title, "body" to body) + extra,
            ),
        ),
    )

    private fun hash(code: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(code.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private fun Backer.differsFrom(other: Backer): Boolean =
        name != other.name ||
            tier != other.tier ||
            amountCents != other.amountCents ||
            pledgeStatus != other.pledgeStatus ||
            isActive != other.isActive ||
            backedAt != other.backedAt

    companion object {
        const val DEFAULT_LABEL = "Kickstarter Backer"
        const val DEFAULT_ICON = "rocket"
        private const val CODE_LENGTH = 6
        private const val CODE_SPACE = 1_000_000
        private const val MAX_ATTEMPTS = 5
        private const val PAGE_SIZE = 48
        private const val PUBLIC_NAME_MAX = 60
        private val CODE_LIFETIME: Duration = Duration.ofMinutes(15)
        private val random = SecureRandom()
    }
}

/** One row of Kickstarter's backer report. */
data class BackerReportRow(
    val email: String,
    val name: String,
    val tier: String,
    val amountCents: Long,
    val status: String,
    val isActive: Boolean,
    val backedAt: Date?,
)

/**
 * Reads Kickstarter's backer report (EG-877): backer name, email, reward tier,
 * pledge amount, pledge status, backing date — headers matched loosely and in
 * any order. A pledge whose status names a drop, a refund, a cancel or an
 * error is inactive; anything else (collected, pending) is active.
 */
object BackerReportCsv {
    private val INACTIVE = Regex("drop|refund|cancel|error|fail", RegexOption.IGNORE_CASE)

    fun parse(text: String): List<BackerReportRow> {
        val lines = text.lines().filter { it.isNotBlank() }

        require(lines.isNotEmpty()) { "The file is empty" }

        val header = KickstarterResultsCsvCells.of(lines.first()).map { it.lowercase().filter(Char::isLetterOrDigit) }

        fun column(vararg names: String): Int? = names.firstNotNullOfOrNull { name -> header.indexOf(name).takeIf { it >= 0 } }

        val emailAt = column("email", "backeremail") ?: throw IllegalArgumentException("Missing column: email")
        val nameAt = column("backername", "name")
        val tierAt = column("rewardtier", "rewardtitle", "reward", "tier")
        val amountAt = column("pledgeamount", "amount")
        val statusAt = column("pledgestatus", "status")
        val dateAt = column("backingdate", "pledgedat", "date")

        return lines
            .drop(1)
            .mapIndexed { offset, line ->
                val cells = KickstarterResultsCsvCells.of(line)

                fun cell(at: Int?): String? = at?.let { cells.getOrNull(it)?.trim()?.ifEmpty { null } }

                try {
                    val status = cell(statusAt) ?: "collected"

                    BackerReportRow(
                        email = requireNotNull(cell(emailAt)) { "no email" }.lowercase(),
                        name = cell(nameAt) ?: "Backer",
                        tier = cell(tierAt) ?: "No reward",
                        amountCents = cell(amountAt)?.let(::cents) ?: 0,
                        status = status.take(40),
                        isActive = !INACTIVE.containsMatchIn(status),
                        backedAt = cell(dateAt)?.let(::date),
                    )
                } catch (e: RuntimeException) {
                    throw IllegalArgumentException("Cannot read line ${offset + 2}: ${e.message ?: "bad value"}")
                }
            }.distinctBy { it.email }
    }

    private fun cents(amount: String): Long =
        BigDecimal(amount.replace(Regex("[^0-9.]"), ""))
            .movePointRight(2)
            .setScale(0, RoundingMode.DOWN)
            .longValueExact()

    private fun date(text: String): Date? {
        val trimmed = text.trim()

        return runCatching { Date.from(LocalDateTime.parse(trimmed, DATE_TIME).toInstant(ZoneOffset.UTC)) }
            .recoverCatching { Date.from(LocalDate.parse(trimmed.take(10)).atStartOfDay().toInstant(ZoneOffset.UTC)) }
            .getOrNull()
    }

    private val DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
}
