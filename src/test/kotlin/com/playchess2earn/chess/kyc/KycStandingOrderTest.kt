package com.playchess2earn.chess.kyc

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.file.PrivateFileService
import com.playchess2earn.chess.shared.kyc.KycProperties
import com.playchess2earn.chess.shared.kyc.KycStatus
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import jakarta.persistence.EntityManager
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEventPublisher
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Date
import javax.sql.DataSource

/**
 * An account's standing is read from the right attempt, whichever replica
 * wrote which (EG-513).
 *
 * Ids come from Hibernate's pooled optimizer: each JVM takes a block of 50 and
 * hands them out itself, so with two replicas a row written later can carry
 * the lower id. "The newest attempt" read as the highest id could be an old
 * rejection over the draft the player has just begun — standing REJECTED,
 * nothing to submit, the draft never shown. Here the ids are inverted on
 * purpose: each case writes the later attempt first, then dates it.
 */
class KycStandingOrderTest : PostgresRepositoryTest() {
    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var verifications: KycVerificationRepository

    @Autowired private lateinit var documents: KycDocumentRepository

    @Autowired private lateinit var entityManager: EntityManager

    @Autowired private lateinit var dataSource: DataSource

    private lateinit var jdbc: JdbcTemplate
    private lateinit var service: KycService
    private lateinit var adapter: KycStandingAdapter
    private lateinit var user: User

    private val now: Instant = Instant.now().truncatedTo(ChronoUnit.MILLIS)

    @BeforeEach
    fun setUp() {
        jdbc = JdbcTemplate(dataSource)
        service =
            KycService(
                verifications,
                documents,
                mock(PrivateFileService::class.java),
                KycProperties(),
                mock(ApplicationEventPublisher::class.java),
            )
        adapter = KycStandingAdapter(verifications)
        user = users.save(User(email = "kyc-order@example.com", nickname = "kycorder", roles = listOf(UserRole.USER)))
    }

    @Test
    fun `a draft begun after a rejection is the standing, though the rejection holds the higher id`() {
        val draft = attempt(KycVerificationStatus.DRAFT, startedAt = now)
        attempt(
            KycVerificationStatus.REJECTED,
            startedAt = now.minus(2, ChronoUnit.DAYS),
            submittedAt = now.minus(2, ChronoUnit.DAYS),
            decidedAt = now.minus(1, ChronoUnit.DAYS),
            note = "The selfie is blurred",
        )
        KycDocumentKind.entries.forEach { kind -> photograph(draft, kind) }
        settle()

        val standing = service.standing(user)

        assertThat(standing.status).isEqualTo(KycStatus.DRAFT)
        assertThat(standing.canSubmit).`as`("both photographs are in: the draft can go").isTrue()
        assertThat(adapter.standingFor(user.id!!).status).isEqualTo(KycStatus.DRAFT)
    }

    @Test
    fun `the open attempt is the standing, though another replica's clock dates a rejection after it`() {
        // Two replicas' clocks need not agree: the draft was begun after the
        // rejection was, on a replica a few seconds behind the other one.
        attempt(
            KycVerificationStatus.REJECTED,
            startedAt = now.plusSeconds(5),
            submittedAt = now.minus(2, ChronoUnit.DAYS),
            decidedAt = now.minus(1, ChronoUnit.DAYS),
            note = "The selfie is blurred",
        )
        attempt(KycVerificationStatus.DRAFT, startedAt = now)
        settle()

        assertThat(service.standing(user).status).isEqualTo(KycStatus.DRAFT)
        assertThat(adapter.standingFor(user.id!!).status).isEqualTo(KycStatus.DRAFT)
    }

    @Test
    fun `of two rejections the later one is the standing, though it holds the lower id`() {
        val laterDecided = Date.from(now.minus(1, ChronoUnit.HOURS))
        attempt(
            KycVerificationStatus.REJECTED,
            startedAt = now.minus(1, ChronoUnit.DAYS),
            submittedAt = now.minus(1, ChronoUnit.DAYS),
            decidedAt = laterDecided.toInstant(),
            note = "The document is cut off at the edge",
        )
        attempt(
            KycVerificationStatus.REJECTED,
            startedAt = now.minus(5, ChronoUnit.DAYS),
            submittedAt = now.minus(5, ChronoUnit.DAYS),
            decidedAt = now.minus(4, ChronoUnit.DAYS),
            note = "The selfie is blurred",
        )
        settle()

        assertThat(service.standing(user).decisionNote).isEqualTo("The document is cut off at the edge")
        assertThat(adapter.standingFor(user.id!!).decidedAt?.toInstant()).isEqualTo(laterDecided.toInstant())
    }

    @Test
    fun `an attempt keeps the moment it was begun when it is submitted`() {
        val draft = attempt(KycVerificationStatus.DRAFT, startedAt = now.minus(10, ChronoUnit.MINUTES))
        KycDocumentKind.entries.forEach { kind -> photograph(draft, kind) }
        settle()

        service.submit(users.findById(user.id!!).get())
        settle()

        // Every later write of the row goes through a copy that does not
        // carry it. Nulled, the attempt would read as the oldest of all, or
        // the newest — whatever the order of nulls says — never as itself.
        assertThat(startedAt(draft.id!!)).isEqualTo(now.minus(10, ChronoUnit.MINUTES))
    }

    /** An attempt of [user]'s in [status], dated as begun at [startedAt]: written now, dated after. */
    private fun attempt(
        status: KycVerificationStatus,
        startedAt: Instant,
        submittedAt: Instant? = null,
        decidedAt: Instant? = null,
        note: String? = null,
    ): KycVerification {
        val saved =
            verifications.save(
                KycVerification(
                    user = user,
                    status = status,
                    submittedAt = submittedAt?.let(Date::from),
                    decidedAt = decidedAt?.let(Date::from),
                    decisionNote = note,
                ),
            )
        settle()
        jdbc.update("update kyc_verifications set created_at = ? where id = ?", Timestamp.from(startedAt), saved.id)

        return saved
    }

    private fun photograph(
        verification: KycVerification,
        kind: KycDocumentKind,
    ) {
        documents.save(
            KycDocument(
                verification = verifications.findById(verification.id!!).get(),
                kind = kind,
                objectKey = "kyc/${verification.id}/${kind.name}/x",
                contentType = "image/jpeg",
                sizeBytes = 2048,
            ),
        )
    }

    private fun startedAt(id: Long): Instant? =
        jdbc.queryForObject("select created_at from kyc_verifications where id = ?", { rs, _ ->
            rs.getTimestamp("created_at")?.toInstant()
        }, id)

    private fun settle() {
        entityManager.flush()
        entityManager.clear()
    }
}
