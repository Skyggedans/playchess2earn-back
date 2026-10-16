package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.PostgresRepositoryTest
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
import java.time.Instant

/**
 * The admin page's queue: brands waiting for a person, oldest submission first (EG-608).
 *
 * Against a real Postgres because the whole point is the two grouped queries
 * (latest submission, member count) that keep the list at a fixed number of
 * round trips however long the queue is, and a mock would not run either.
 */
class SponsorPendingBrandsTest : PostgresRepositoryTest() {
    @Autowired private lateinit var sponsors: SponsorRepository

    @Autowired private lateinit var members: SponsorMemberRepository

    @Autowired private lateinit var audit: SponsorAuditEventRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var service: SponsorService

    @BeforeEach
    fun setUp() {
        service =
            SponsorService(
                sponsorRepository = sponsors,
                sponsorMemberRepository = members,
                auditRepository = audit,
                userRepository = users,
                guard = SponsorGuard(sponsors, members),
                mapper = SponsorMapper(),
                properties = SponsorProperties(),
                eventPublisher = mock(ApplicationEventPublisher::class.java),
            )
    }

    @Test
    fun `the queue holds the brands in review, the one submitted first on top`() {
        val later = brand("eg608-later", SponsorStatus.PENDING_REVIEW)
        val earlier = brand("eg608-earlier", SponsorStatus.PENDING_REVIEW)

        submitted(later, "2026-10-14T10:00:00Z")
        submitted(earlier, "2026-10-12T10:00:00Z")

        assertThat(service.pendingBrands().map { it.slug }.filter { it.startsWith("eg608-") })
            .containsExactly("eg608-earlier", "eg608-later")
    }

    @Test
    fun `a brand's submission time is its latest submission, so a resubmitted brand queues behind the first-timers`() {
        val resubmitted = brand("eg608-resubmitted", SponsorStatus.PENDING_REVIEW)
        val fresh = brand("eg608-fresh", SponsorStatus.PENDING_REVIEW)

        submitted(resubmitted, "2026-10-01T10:00:00Z")
        // Sent back, fixed, and put in again after the other one came in.
        submitted(resubmitted, "2026-10-15T10:00:00Z")
        submitted(fresh, "2026-10-10T10:00:00Z")

        val rows = service.pendingBrands().filter { it.slug.startsWith("eg608-") }

        assertThat(rows.map { it.slug }).containsExactly("eg608-fresh", "eg608-resubmitted")
        assertThat(rows.first { it.slug == "eg608-resubmitted" }.submittedAt)
            .isEqualTo(Instant.parse("2026-10-15T10:00:00Z").toEpochMilli())
    }

    @Test
    fun `a brand that was never submitted is not in the queue, whatever else is on its audit trail`() {
        val draft = brand("eg608-draft", SponsorStatus.DRAFT)
        val verified = brand("eg608-verified", SponsorStatus.VERIFIED)

        audit.save(SponsorAuditEvent(sponsorId = draft.id!!, action = SponsorAuditEvent.REGISTERED))
        submitted(verified, "2026-10-05T10:00:00Z")

        assertThat(service.pendingBrands().map { it.slug }).doesNotContain("eg608-draft", "eg608-verified")
    }

    @Test
    fun `a row carries the brand's face, its category as the page words it, and how many people are on it`() {
        val brand =
            sponsors.save(
                Sponsor(
                    slug = "eg608-face",
                    name = "Face Brand",
                    category = SponsorCategory.OTHER,
                    status = SponsorStatus.PENDING_REVIEW,
                    logoUrl = "https://cdn.example/f.png",
                    accent = "#abcdef",
                    website = "https://face.example",
                ),
            )

        submitted(brand, "2026-10-13T10:00:00Z")
        listOf("eg608-a", "eg608-b", "eg608-c").forEach { member(brand, it) }

        val row = service.pendingBrands().single { it.slug == "eg608-face" }

        assertThat(row.name).isEqualTo("Face Brand")
        assertThat(row.logoUrl).isEqualTo("https://cdn.example/f.png")
        assertThat(row.accent).isEqualTo("#abcdef")
        assertThat(row.website).isEqualTo("https://face.example")
        assertThat(row.category).isEqualTo("OTHER")
        assertThat(row.categoryLabel).isNotBlank()
        assertThat(row.categoryPolicy).isEqualTo(SponsorCategory.OTHER.policy.name)
        assertThat(row.members).isEqualTo(3)
    }

    @Test
    fun `a brand with nobody on it says zero members`() {
        submitted(brand("eg608-empty", SponsorStatus.PENDING_REVIEW), "2026-10-13T10:00:00Z")

        assertThat(service.pendingBrands().single { it.slug == "eg608-empty" }.members).isEqualTo(0)
    }

    private fun brand(
        slug: String,
        status: SponsorStatus,
    ) = sponsors.save(Sponsor(slug = slug, name = slug, status = status))

    /** A SUBMITTED row stamped at [at]; the column is set by Hibernate on insert, so the test moves it after. */
    private fun submitted(
        brand: Sponsor,
        at: String,
    ) {
        val id = audit.saveAndFlush(SponsorAuditEvent(sponsorId = brand.id!!, action = SponsorAuditEvent.SUBMITTED)).id!!

        entityManager
            .createNativeQuery("update sponsor_audit_events set created_at = :at where id = :id")
            .setParameter("at", java.sql.Timestamp.from(Instant.parse(at)))
            .setParameter("id", id)
            .executeUpdate()
        entityManager.clear()
    }

    private fun member(
        brand: Sponsor,
        nickname: String,
    ) {
        val user = users.save(User(email = "$nickname@example.com", nickname = nickname, roles = listOf(UserRole.USER)))

        members.save(SponsorMember(sponsor = brand, user = user, role = SponsorRole.MANAGER))
    }
}
