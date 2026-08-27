package com.playchess2earn.chess.kyc

import com.playchess2earn.chess.file.PrivateFileService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.kyc.KycProperties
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
import org.springframework.context.ApplicationEventPublisher
import org.springframework.mock.web.MockMultipartFile
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Optional
import javax.imageio.ImageIO

/**
 * What a file has to survive before a byte of it reaches the bucket.
 *
 * Every one of these is a refusal a passport photograph should never trip and a
 * hostile upload always should. The order matters as much as the checks: the
 * cheap ones come first so a 4 MB decode is not the price of refusing a PDF.
 */
class KycDocumentValidationTest {
    private val kycVerificationRepository = mock(KycVerificationRepository::class.java)
    private val kycDocumentRepository = mock(KycDocumentRepository::class.java)
    private val privateFileService = mock(PrivateFileService::class.java)
    private val eventPublisher = mock(ApplicationEventPublisher::class.java)

    private fun <T> nn(value: T?): T = value as T

    private val user = User(id = 1L, email = "u@example.com", nickname = "u", roles = listOf(UserRole.USER))

    private fun service(properties: KycProperties = KycProperties()) =
        KycService(kycVerificationRepository, kycDocumentRepository, privateFileService, properties, eventPublisher)

    private fun image(
        width: Int = 800,
        height: Int = 600,
        format: String = "jpg",
        type: Int = BufferedImage.TYPE_INT_RGB,
    ): ByteArray {
        val image = BufferedImage(width, height, type)

        image.createGraphics().apply {
            color = Color.GRAY
            fillRect(0, 0, width, height)
            dispose()
        }

        val out = ByteArrayOutputStream()

        ImageIO.write(image, format, out)

        return out.toByteArray()
    }

    private fun file(bytes: ByteArray, contentType: String = "image/jpeg") =
        MockMultipartFile("file", "doc", contentType, bytes)

    private fun upload(bytes: ByteArray, contentType: String = "image/jpeg", properties: KycProperties = KycProperties()) =
        service(properties).upload(user, KycDocumentKind.ID_DOCUMENT, file(bytes, contentType))

    @BeforeEach
    fun setUp() {
        given(kycVerificationRepository.save(nn(any(KycVerification::class.java))))
            .willAnswer { KycVerification(id = 7L, user = user) }
        given(kycDocumentRepository.save(nn(any(KycDocument::class.java))))
            .willAnswer { it.getArgument<KycDocument>(0) }
        given(privateFileService.upload(anyString(), nn(any(ByteArray::class.java)), anyString()))
            .willAnswer { it.getArgument<String>(0) }
        given(kycVerificationRepository.findById(anyLong()))
            .willReturn(Optional.of(KycVerification(id = 7L, user = user)))
    }

    @Test
    fun `an empty file is refused`() {
        assertThatThrownBy { upload(ByteArray(0)) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("The file is empty")
    }

    @Test
    fun `a file over the cap is refused before it is decoded`() {
        val properties = KycProperties(documentMaxBytes = 100)

        assertThatThrownBy { upload(image(), properties = properties) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("must be under")

        verify(privateFileService, never()).upload(anyString(), nn(any(ByteArray::class.java)), anyString())
    }

    @Test
    fun `a PDF is refused — it can carry a script`() {
        assertThatThrownBy { upload(image(), contentType = "application/pdf") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("JPEG, PNG or WebP")
    }

    @Test
    fun `an SVG is refused — it can carry a script that runs in a reviewer's browser`() {
        assertThatThrownBy { upload("<svg/>".toByteArray(), contentType = "image/svg+xml") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("JPEG, PNG or WebP")
    }

    @Test
    fun `a HEIC photo is refused with a message, not accepted unchecked`() {
        // iPhones shoot HEIC by default and ImageIO cannot decode it, so
        // accepting it would mean dropping the sniff and the decode for every
        // upload. The client converts; the server says so plainly.
        assertThatThrownBy { upload(image(), contentType = "image/heic") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("JPEG, PNG or WebP")
    }

    @Test
    fun `a file that is not the type it claims is refused`() {
        assertThatThrownBy { upload("<html>hello</html>".repeat(4).toByteArray(), contentType = "image/png") }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("not the image type it claims")
    }

    @Test
    fun `a photo too small to read is refused`() {
        assertThatThrownBy { upload(image(width = 100, height = 100)) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("too small to read")
    }

    @Test
    fun `an implausibly large photo is refused`() {
        val properties = KycProperties(documentMaxDimension = 500)

        assertThatThrownBy { upload(image(width = 800, height = 600), properties = properties) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("at most")
    }

    @Test
    fun `an ordinary photograph is accepted`() {
        upload(image())

        verify(privateFileService).upload(anyString(), nn(any(ByteArray::class.java)), anyString())
    }

    @Test
    fun `what is stored is re-encoded, so nothing the camera attached survives`() {
        // The point is EXIF: a phone writes GPS coordinates into a photograph
        // and we never asked anybody where they were standing.
        val captor = ArgumentCaptor.forClass(ByteArray::class.java)

        upload(image(format = "png"), contentType = "image/png")

        verify(privateFileService).upload(anyString(), nn(captor.capture()), nn(org.mockito.ArgumentMatchers.eq("image/jpeg")))

        val stored = captor.value

        assertThat(stored[0].toInt() and 0xFF).isEqualTo(0xFF)
        assertThat(stored[1].toInt() and 0xFF).isEqualTo(0xD8)
        assertThat(ImageIO.read(ByteArrayInputStream(stored))).isNotNull()
    }

    @Test
    fun `a transparent PNG does not become a black rectangle`() {
        // Straight through the JPEG encoder, transparency writes as black — and
        // a passport photograph is not the place to discover that.
        val captor = ArgumentCaptor.forClass(ByteArray::class.java)

        upload(image(format = "png", type = BufferedImage.TYPE_INT_ARGB), contentType = "image/png")

        verify(privateFileService).upload(anyString(), nn(captor.capture()), anyString())

        val decoded = ImageIO.read(ByteArrayInputStream(captor.value))

        assertThat(java.awt.Color(decoded.getRGB(10, 10)).red).isGreaterThan(0)
    }
}
