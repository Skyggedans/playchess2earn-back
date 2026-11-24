package com.playchess2earn.chess.kyc

import com.playchess2earn.chess.PostgresRepositoryTest
import com.playchess2earn.chess.file.PrivateFileService
import com.playchess2earn.chess.kyc.dto.KycApproveDto
import com.playchess2earn.chess.kyc.dto.KycRejectDto
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRepository
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.util.Date

/**
 * The admin queue, read the way a request reads it.
 *
 * This exists because the unit tests could not see the bug it is here to stop.
 * The queue's DTO carries the submitter's nickname and e-mail, which live across
 * a lazy association; the controller used to map the entities itself, after the
 * service's transaction had closed. Every single request answered 500 with a
 * LazyInitializationException, and a suite full of mocked repositories — which
 * have no session to lose — said nothing at all.
 *
 * NOT_SUPPORTED on the class: an ambient test transaction would keep the session
 * open and hide exactly what this is looking for.
 */
@Import(KycService::class, KycAdminQueryIntegrationTest.Config::class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class KycAdminQueryIntegrationTest : PostgresRepositoryTest() {
    @TestConfiguration
    class Config {
        @Bean
        fun privateFileService(): PrivateFileService = mock(PrivateFileService::class.java)

        @Bean
        fun eventPublisher(): ApplicationEventPublisher = mock(ApplicationEventPublisher::class.java)
    }

    @Autowired private lateinit var service: KycService

    @Autowired private lateinit var verifications: KycVerificationRepository

    @Autowired private lateinit var documents: KycDocumentRepository

    @Autowired private lateinit var users: UserRepository

    private lateinit var user: User

    @BeforeEach
    fun setUp() {
        documents.deleteAll()
        verifications.deleteAll()
        users.deleteAll()

        user =
            users.save(
                User(email = "submitter@example.com", nickname = "submitter", roles = listOf(UserRole.USER)),
            )

        val verification =
            verifications.save(
                KycVerification(user = user, status = KycVerificationStatus.PENDING, submittedAt = Date()),
            )

        KycDocumentKind.entries.forEach { kind ->
            documents.save(
                KycDocument(
                    verification = verification,
                    kind = kind,
                    objectKey = "kyc/${verification.id}/${kind.name}/x",
                    contentType = "image/jpeg",
                    sizeBytes = 2048,
                ),
            )
        }
    }

    @Test
    fun `the queue is readable once its transaction has closed`() {
        val queue = service.queue(KycVerificationStatus.PENDING)

        // Every one of these crossed a lazy association inside the service. If
        // any of it were left for the caller, this line would throw rather than
        // fail an assertion.
        assertThat(queue).singleElement().satisfies({ row ->
            assertThat(row.nickname).isEqualTo("submitter")
            assertThat(row.email).isEqualTo("submitter@example.com")
            assertThat(row.documents).hasSize(2)
            assertThat(row.documents.map { it.kind })
                .containsExactly(KycDocumentKind.ID_DOCUMENT, KycDocumentKind.SELFIE)
        })
    }

    @Test
    fun `an approval is readable once its transaction has closed`() {
        val id = verifications.findAll().single().id!!

        val decided = service.approve(id, adminId = 42L, dto = KycApproveDto(country = "DE", documentType = KycIdDocumentType.PASSPORT, documentNumber = "C01X00T47"))

        assertThat(decided.nickname).isEqualTo("submitter")
        assertThat(decided.status).isEqualTo(KycVerificationStatus.APPROVED)
        assertThat(decided.reviewedBy).isEqualTo(42L)
        assertThat(decided.documents.map { it.status })
            .containsOnly(KycDocumentStatus.ACCEPTED)
    }

    @Test
    fun `a rejection is readable once its transaction has closed`() {
        val id = verifications.findAll().single().id!!

        val decided =
            service.reject(id, adminId = 42L, KycRejectDto(idDocumentReason = "Blurred."))

        assertThat(decided.nickname).isEqualTo("submitter")
        assertThat(decided.status).isEqualTo(KycVerificationStatus.REJECTED)

        val byKind = decided.documents.associateBy { it.kind }

        assertThat(byKind[KycDocumentKind.ID_DOCUMENT]?.rejectionReason).isEqualTo("Blurred.")
        assertThat(byKind[KycDocumentKind.SELFIE]?.status).isEqualTo(KycDocumentStatus.ACCEPTED)
    }

    @Test
    fun `a standing is readable once its transaction has closed`() {
        val standing = service.standing(user)

        assertThat(standing.documents).hasSize(2)
        assertThat(standing.status.name).isEqualTo("IN_REVIEW")
    }
}
