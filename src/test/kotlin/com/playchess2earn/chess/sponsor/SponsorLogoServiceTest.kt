package com.playchess2earn.chess.sponsor

import com.playchess2earn.chess.file.FileService
import com.playchess2earn.chess.shared.exception.ApiException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.springframework.mock.web.MockMultipartFile
import org.springframework.web.multipart.MultipartFile
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/**
 * The guards a logo passes before it reaches a public bucket.
 *
 * Each one exists because the bucket is public-read and served from our own
 * origin: whatever lands there is a URL under our domain, and the browser will
 * treat it as ours.
 */
class SponsorLogoServiceTest {
    private lateinit var sponsors: FakeSponsorRepository
    private lateinit var members: FakeSponsorMemberRepository
    private lateinit var audit: FakeSponsorAuditEventRepository
    private lateinit var fileService: FileService
    private lateinit var service: SponsorLogoService

    private val owner = testUser(1, "m.lindqvist")

    @BeforeEach
    fun setUp() {
        sponsors = FakeSponsorRepository()
        members = FakeSponsorMemberRepository(sponsors)
        audit = FakeSponsorAuditEventRepository()
        fileService = mock(FileService::class.java)

        val sponsor = sponsors.save(Sponsor(slug = "nordwing", name = "NORDWING", status = SponsorStatus.VERIFIED))

        members.save(SponsorMember(sponsor = sponsor, user = owner, role = SponsorRole.OWNER, isBilling = true))

        given(fileService.uploadFile(nn(org.mockito.ArgumentMatchers.any(MultipartFile::class.java))))
            .willReturn("blob-1")
        given(fileService.getFileUrl("blob-1")).willReturn("https://cdn.example.com/bucket/blob-1")

        service = SponsorLogoService(
            fileService = fileService,
            sponsorRepository = sponsors,
            guard = SponsorGuard(sponsors, members),
            properties = SponsorProperties(),
            auditRepository = audit,
        )
    }

    private fun png(width: Int = 256, height: Int = 256): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val out = ByteArrayOutputStream()

        ImageIO.write(image, "png", out)

        return out.toByteArray()
    }

    private fun upload(file: MultipartFile) = service.upload("nordwing", owner.id!!, file)

    private fun file(
        bytes: ByteArray,
        contentType: String = "image/png",
        name: String = "logo.png",
    ) = MockMultipartFile("file", name, contentType, bytes)

    @Test
    fun `a real PNG becomes the brand's logo`() {
        val updated = upload(file(png()))

        assertThat(updated.logoUrl).isEqualTo("https://cdn.example.com/bucket/blob-1")
        assertThat(audit.actions()).containsExactly(SponsorAuditEvent.LOGO_UPLOADED)
    }

    @Test
    fun `an empty file is refused`() {
        assertThatThrownBy { upload(file(ByteArray(0))) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("empty")
    }

    @Test
    fun `a file over the size cap is refused`() {
        val service = SponsorLogoService(
            fileService = fileService,
            sponsorRepository = sponsors,
            guard = SponsorGuard(sponsors, members),
            properties = SponsorProperties(logoMaxBytes = 128),
            auditRepository = audit,
        )

        assertThatThrownBy { service.upload("nordwing", owner.id!!, file(png())) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("must be under")
    }

    @Test
    fun `an SVG is refused however well-formed it is`() {
        // A public-read blob served from our own origin, with a <script> inside,
        // is stored XSS. There is no version of this we accept.
        val svg = """<svg xmlns="http://www.w3.org/2000/svg"><script>alert(1)</script></svg>"""

        assertThatThrownBy { upload(file(svg.toByteArray(), contentType = "image/svg+xml", name = "logo.svg")) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("PNG, JPEG or WebP")
    }

    @Test
    fun `an HTML file renamed to png is refused at the signature check`() {
        // contentType is whatever the client says it is. Without the magic-byte
        // check this reaches a public URL under our domain.
        val html = "<html><body><script>alert(1)</script></body></html>"

        assertThatThrownBy { upload(file(html.toByteArray(), contentType = "image/png")) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("not the image type it claims")
    }

    @Test
    fun `a PNG declared as a JPEG is refused`() {
        assertThatThrownBy { upload(file(png(), contentType = "image/jpeg")) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("not the image type it claims")
    }

    @Test
    fun `an image too large to draw is refused`() {
        val service = SponsorLogoService(
            fileService = fileService,
            sponsorRepository = sponsors,
            guard = SponsorGuard(sponsors, members),
            properties = SponsorProperties(logoMaxDimension = 64),
            auditRepository = audit,
        )

        assertThatThrownBy { service.upload("nordwing", owner.id!!, file(png(256, 256))) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("at most 64x64")
    }

    @Test
    fun `a hairline is not a logo`() {
        assertThatThrownBy { upload(file(png(width = 800, height = 20))) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("between 1:4 and 4:1")
    }

    @Test
    fun `a wide wordmark inside the ratio is fine`() {
        val updated = upload(file(png(width = 400, height = 200)))

        assertThat(updated.logoUrl).isNotNull()
    }

    @Test
    fun `an analyst cannot change the brand kit`() {
        val analyst = testUser(2, "a.holm")
        val sponsor = sponsors.findBySlug("nordwing")!!

        members.save(SponsorMember(sponsor = sponsor, user = analyst, role = SponsorRole.ANALYST))

        assertThatThrownBy { service.upload("nordwing", analyst.id!!, file(png())) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("does not allow this")
    }

    @Test
    fun `a blob that is already gone does not fail the upload behind it`() {
        // FileService.deleteFile resolves the blob then calls delete() on it,
        // which throws when it has vanished. UserService.uploadAvatar has the
        // same call unguarded; copying that would make a good upload fail on
        // the tidy-up afterwards.
        upload(file(png()))

        given(fileService.getFileUrl("blob-1")).willReturn("https://cdn.example.com/bucket/blob-1")
        org.mockito.BDDMockito
            .willThrow(NullPointerException())
            .given(fileService)
            .deleteFile(nn(org.mockito.ArgumentMatchers.anyString()))

        val updated = upload(file(png()))

        assertThat(updated.logoUrl).isEqualTo("https://cdn.example.com/bucket/blob-1")
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T
}
