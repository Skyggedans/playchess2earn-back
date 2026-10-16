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
import java.util.Date

/**
 * Moving a brand's budget to another member must not trip `uq_sponsor_billing`
 * (EG-617).
 *
 * `setBilling` clears the old billing member and sets the target in one
 * transaction. Hibernate flushes the two UPDATEs in the order it holds the rows,
 * not the order the service saved them, so when the target's row comes first the
 * partial unique index sees two billing rows for an instant and the move 409s
 * ("That value is already taken").
 *
 * This needs a real Postgres with the real partial index: a mock test cannot see
 * a flush order, and H2 would not enforce a partial index the same way. The
 * schema here is built by Hibernate, which does not know V89's partial index, so
 * the test creates it with V89's own statement. The target is registered BEFORE
 * the current billing member so that its row is the one flushed first.
 */
class SponsorBillingMoveTest : PostgresRepositoryTest() {
    @Autowired private lateinit var sponsors: SponsorRepository

    @Autowired private lateinit var members: SponsorMemberRepository

    @Autowired private lateinit var audit: SponsorAuditEventRepository

    @Autowired private lateinit var users: UserRepository

    @Autowired private lateinit var entityManager: EntityManager

    private lateinit var service: SponsorService

    @BeforeEach
    fun setUp() {
        entityManager.createNativeQuery(
            "CREATE UNIQUE INDEX IF NOT EXISTS uq_sponsor_billing ON sponsor_members (sponsor_id) WHERE is_billing",
        ).executeUpdate()

        service = SponsorService(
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
    fun `moving the budget to a member whose row comes first, and back again, leaves exactly one billing member`() {
        val brand = sponsors.save(Sponsor(slug = "eg617-move", name = "EG617 move"))
        val owner = user("eg617-owner")
        val finance = user("eg617-finance")

        // Finance first: its row is the lower id, so a flush in id order sets it
        // before the owner's flag is cleared.
        val financeMember = member(brand, finance, SponsorRole.FINANCE, billing = false)
        val ownerMember = member(brand, owner, SponsorRole.OWNER, billing = true)

        service.setBilling(brand.slug, owner.id!!, finance.id!!)
        entityManager.flush()
        entityManager.clear()

        assertThat(billing(financeMember)).isTrue()
        assertThat(billing(ownerMember)).isFalse()

        service.setBilling(brand.slug, owner.id!!, owner.id!!)
        entityManager.flush()
        entityManager.clear()

        assertThat(billing(financeMember)).isFalse()
        assertThat(billing(ownerMember)).isTrue()
    }

    private fun billing(member: SponsorMember): Boolean = members.findById(member.id!!).orElseThrow().isBilling

    private fun member(brand: Sponsor, user: User, role: SponsorRole, billing: Boolean): SponsorMember =
        members.saveAndFlush(
            SponsorMember(sponsor = brand, user = user, role = role, isBilling = billing, acceptedAt = Date()),
        )

    private fun user(nickname: String): User =
        users.save(
            User(
                email = "$nickname@example.com",
                nickname = nickname,
                roles = listOf(UserRole.USER),
                enabled = true,
                emailConfirmedAt = Date(),
            ),
        )
}
