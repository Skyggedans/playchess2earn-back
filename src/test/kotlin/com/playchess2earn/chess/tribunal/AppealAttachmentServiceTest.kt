package com.playchess2earn.chess.tribunal

import com.playchess2earn.chess.file.PrivateFileService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserRole
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.http.HttpStatus
import org.springframework.mock.web.MockMultipartFile
import java.time.Duration
import java.util.Date
import java.util.Optional

/**
 * The files an appellant attaches to their appeal (EG-783): who may add them,
 * what a file must be, and who may read them back.
 */
class AppealAttachmentServiceTest {
    private val caseRepository = mock(TribunalCaseRepository::class.java)
    private val attachmentRepository = mock(AppealAttachmentRepository::class.java)
    private val privateFileService = mock(PrivateFileService::class.java)

    private val service = AppealAttachmentService(caseRepository, attachmentRepository, privateFileService)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private val appellant = user(7L, "accused")
    private val stranger = user(8L, "stranger")
    private val admin = user(9L, "admin", UserRole.ADMIN)

    private fun user(
        id: Long,
        nickname: String,
        vararg extra: UserRole,
    ) = User(id = id, email = "$nickname@example.com", nickname = nickname, roles = listOf(UserRole.USER) + extra)

    private fun appeal(status: CaseStatus = CaseStatus.OPEN) =
        TribunalCase(
            id = APPEAL_ID,
            gameId = "g1",
            type = TribunalCaseType.ENGINE_ASSISTANCE,
            accusedNickname = "accused",
            status = status,
            appealOfCaseId = 1L,
            statement = "My preparation explains every move the detector flagged in game 4087.",
        )

    private val png =
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0x0D, 0x49, 0x48, 0x44, 0x52)

    private fun file(
        bytes: ByteArray = png,
        contentType: String = "image/png",
        name: String = "board.png",
    ) = MockMultipartFile("file", name, contentType, bytes)

    private fun givenAppeal(
        case: TribunalCase = appeal(),
        stored: Long = 0,
    ) {
        given(caseRepository.findById(APPEAL_ID)).willReturn(Optional.of(case))
        given(caseRepository.findByIdForUpdate(APPEAL_ID)).willReturn(case)
        given(attachmentRepository.countByAppealCaseId(APPEAL_ID)).willReturn(stored)
    }

    @BeforeEach
    fun setUp() {
        given(privateFileService.upload(anyString(), nn(any(ByteArray::class.java)), anyString()))
            .willAnswer { it.getArgument<String>(0) }
        given(attachmentRepository.save(nn(any(AppealAttachment::class.java)))).willAnswer {
            val row = it.getArgument<AppealAttachment>(0)

            AppealAttachment(
                id = 31L,
                appealCaseId = row.appealCaseId,
                objectKey = row.objectKey,
                fileName = row.fileName,
                contentType = row.contentType,
                sizeBytes = row.sizeBytes,
            ).apply { createdAt = Date(1_700_000_000_000) }
        }
    }

    private fun status(thrown: Throwable) = (thrown as ApiException).statusCode

    @Test
    fun `the appellant's file is stored privately under the appeal and read back without its key`() {
        givenAppeal()

        val saved = service.upload(APPEAL_ID, appellant, file())

        val key = ArgumentCaptor.forClass(String::class.java)

        verify(privateFileService).upload(nn(key.capture()), nn(any(ByteArray::class.java)), anyString())
        assertThat(key.value).startsWith("tribunal/appeals/$APPEAL_ID/")
        assertThat(saved.id).isEqualTo(31L)
        assertThat(saved.fileName).isEqualTo("board.png")
        assertThat(saved.contentType).isEqualTo("image/png")
        assertThat(saved.sizeBytes).isEqualTo(png.size.toLong())
        assertThat(saved.uploadedAt).isEqualTo(1_700_000_000_000)
    }

    @Test
    fun `a PDF and a plain-text file are accepted as well as an image`() {
        givenAppeal()

        val pdf = service.upload(APPEAL_ID, appellant, file("%PDF-1.7\n...".toByteArray(), "application/pdf", "study.pdf"))
        val text = service.upload(APPEAL_ID, appellant, file("1. e4 e5 2. f4".toByteArray(), "text/plain", "game.pgn"))

        assertThat(pdf.contentType).isEqualTo("application/pdf")
        assertThat(text.contentType).isEqualTo("text/plain; charset=utf-8")
    }

    @Test
    fun `nobody but the appellant attaches a file, and nothing is stored when they try`() {
        givenAppeal()

        for (caller in listOf(stranger, admin)) {
            assertThatThrownBy { service.upload(APPEAL_ID, caller, file()) }
                .satisfies({ assertThat(status(it)).isEqualTo(HttpStatus.FORBIDDEN) })
        }

        verify(privateFileService, never()).upload(anyString(), nn(any(ByteArray::class.java)), anyString())
    }

    @Test
    fun `a sixth file is refused`() {
        givenAppeal(stored = AppealAttachmentService.MAX_FILES.toLong())

        assertThatThrownBy { service.upload(APPEAL_ID, appellant, file()) }
            .satisfies({ assertThat(status(it)).isEqualTo(HttpStatus.CONFLICT) })
            .hasMessageContaining("at most 5 files")

        verify(privateFileService, never()).upload(anyString(), nn(any(ByteArray::class.java)), anyString())
    }

    @Test
    fun `a decided appeal takes no more files`() {
        givenAppeal(appeal(status = CaseStatus.RESOLVED))

        assertThatThrownBy { service.upload(APPEAL_ID, appellant, file()) }
            .satisfies({ assertThat(status(it)).isEqualTo(HttpStatus.CONFLICT) })
    }

    @Test
    fun `a file over 10 MB is refused before it is stored`() {
        givenAppeal()

        val big = png + ByteArray((AppealAttachmentService.MAX_FILE_BYTES - png.size + 1).toInt())

        assertThatThrownBy { service.upload(APPEAL_ID, appellant, file(big)) }
            .satisfies({ assertThat(status(it)).isEqualTo(HttpStatus.BAD_REQUEST) })
            .hasMessageContaining("10 MB")

        verify(privateFileService, never()).upload(anyString(), nn(any(ByteArray::class.java)), anyString())
    }

    @Test
    fun `a file of exactly 10 MB is accepted`() {
        givenAppeal()

        val atCap = png + ByteArray((AppealAttachmentService.MAX_FILE_BYTES - png.size).toInt())

        assertThat(service.upload(APPEAL_ID, appellant, file(atCap)).sizeBytes).isEqualTo(AppealAttachmentService.MAX_FILE_BYTES)
    }

    @Test
    fun `a type outside images, PDF and plain text is refused`() {
        givenAppeal()

        for (type in listOf("application/zip", "image/svg+xml", "text/html", "video/mp4")) {
            assertThatThrownBy { service.upload(APPEAL_ID, appellant, file("<svg/> or anything".toByteArray(), type)) }
                .satisfies({ assertThat(status(it)).isEqualTo(HttpStatus.BAD_REQUEST) })
        }
    }

    @Test
    fun `a file whose bytes are not the type it declares is refused`() {
        givenAppeal()

        val executable = byteArrayOf(0x4D, 0x5A, 0, 0, 0x50, 0x45, 0, 0, 0, 0, 0, 0, 0, 0)

        assertThatThrownBy { service.upload(APPEAL_ID, appellant, file(executable, "application/pdf")) }
            .hasMessageContaining("not the type it claims")
        assertThatThrownBy { service.upload(APPEAL_ID, appellant, file(executable, "text/plain")) }
            .hasMessageContaining("not the type it claims")
        assertThatThrownBy { service.upload(APPEAL_ID, appellant, file(executable, "image/png")) }
            .hasMessageContaining("not the type it claims")
    }

    @Test
    fun `an empty file is refused`() {
        givenAppeal()

        assertThatThrownBy { service.upload(APPEAL_ID, appellant, file(ByteArray(0))) }
            .hasMessageContaining("The file is empty")
    }

    @Test
    fun `a case that is not an appeal takes no files`() {
        givenAppeal(appeal().let { TribunalCase(id = APPEAL_ID, gameId = "g1", type = it.type, accusedNickname = "accused", status = CaseStatus.OPEN) })

        assertThatThrownBy { service.upload(APPEAL_ID, appellant, file()) }
            .satisfies({ assertThat(status(it)).isEqualTo(HttpStatus.NOT_FOUND) })
    }

    @Test
    fun `the appellant and an admin read the list, with the limits the attach control enforces`() {
        givenAppeal()
        given(attachmentRepository.findAllByAppealCaseIdOrderByCreatedAtAscIdAsc(APPEAL_ID)).willReturn(
            listOf(AppealAttachment(id = 31L, appealCaseId = APPEAL_ID, objectKey = "k", fileName = "a.png", contentType = "image/png", sizeBytes = 12)),
        )

        for (caller in listOf(appellant, admin)) {
            val list = service.list(APPEAL_ID, caller)

            assertThat(list.attachments.map { it.fileName }).containsExactly("a.png")
            assertThat(list.maxFiles).isEqualTo(5)
            assertThat(list.maxFileBytes).isEqualTo(10L * 1024 * 1024)
            assertThat(list.acceptedContentTypes).contains("image/png", "image/jpeg", "application/pdf", "text/plain")
        }
    }

    @Test
    fun `any other player is refused the list with 403`() {
        givenAppeal()

        assertThatThrownBy { service.list(APPEAL_ID, stranger) }
            .satisfies({ assertThat(status(it)).isEqualTo(HttpStatus.FORBIDDEN) })
    }

    @Test
    fun `an admin downloads a file through a short-lived signed link`() {
        given(attachmentRepository.findByIdAndAppealCaseId(31L, APPEAL_ID)).willReturn(
            AppealAttachment(id = 31L, appealCaseId = APPEAL_ID, objectKey = "tribunal/appeals/2/x", contentType = "application/pdf", sizeBytes = 9),
        )
        given(privateFileService.signedDownloadUrl("tribunal/appeals/2/x", Duration.ofMinutes(5))).willReturn("https://signed")

        val link = service.downloadUrl(APPEAL_ID, 31L, admin)

        assertThat(link.url).isEqualTo("https://signed")
        assertThat(link.contentType).isEqualTo("application/pdf")
        assertThat(link.expiresAt).isBetween(System.currentTimeMillis(), System.currentTimeMillis() + Duration.ofMinutes(5).toMillis())
        assertThat(link.toString()).doesNotContain("https://signed")
    }

    @Test
    fun `nobody but an admin gets a link, not even the appellant`() {
        for (caller in listOf(appellant, stranger)) {
            assertThatThrownBy { service.downloadUrl(APPEAL_ID, 31L, caller) }
                .satisfies({ assertThat(status(it)).isEqualTo(HttpStatus.FORBIDDEN) })
        }

        verify(privateFileService, never()).signedDownloadUrl(anyString(), nn(any(Duration::class.java)))
        verify(attachmentRepository, never()).findByIdAndAppealCaseId(anyLong(), anyLong())
    }

    @Test
    fun `a file of another appeal is not found under this one`() {
        assertThatThrownBy { service.downloadUrl(APPEAL_ID, 99L, admin) }
            .satisfies({ assertThat(status(it)).isEqualTo(HttpStatus.NOT_FOUND) })
    }

    private companion object {
        const val APPEAL_ID = 2L
    }
}
