package com.playchess2earn.chess.user

import com.playchess2earn.chess.file.FileService
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import javax.imageio.ImageIO
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.mock.web.MockMultipartFile
import org.springframework.security.core.Authentication
import org.springframework.web.multipart.MultipartFile

/**
 * What an avatar has to survive before it reaches the bucket.
 *
 * There was nothing here: the bytes went straight to the file service, which
 * writes them public-read under a random name and returns a stable URL. The
 * only ceiling was Spring's multipart limit, so an account could park a 6 MB
 * SVG carrying a script — or an executable, or anything else — on a host we
 * own. No client could reach the endpoint, which is not the same thing as it
 * being unreachable: a session cookie and one curl were always enough.
 */
class UserAvatarValidationTest {
    private val userRepository = mock(UserRepository::class.java)
    private val fileService = mock(FileService::class.java)

    @Suppress("UNCHECKED_CAST")
    private fun <T> nn(value: T?): T = value as T

    private val service =
        UserService(
            userRepository = userRepository,
            tokenRepository = mock(TokenRepository::class.java),
            passwordEncoder = mock(org.springframework.security.crypto.password.PasswordEncoder::class.java),
            userMapper = mock(UserMapper::class.java),
            eventPublisher = mock(ApplicationEventPublisher::class.java),
            fileService = fileService,
            jwtProvider = mock(JwtProvider::class.java),
            userGameStatsProvider = mock(UserGameStatsProvider::class.java),
            userChallengePolicyProvider = mock(UserChallengePolicyProvider::class.java),
            sessionService = mock(SessionService::class.java),
            accountLockProvider = mock(AccountLockProvider::class.java),
            chatMuteProvider = mock(ChatMuteProvider::class.java),
            responsiblePlayPort = mock(ResponsiblePlayPort::class.java),
            onlinePresenceService = mock(OnlinePresenceService::class.java),
            userOnlineVisibilityProvider = mock(UserOnlineVisibilityProvider::class.java),
            userFriendshipProvider = mock(UserFriendshipProvider::class.java),
            userSeatProvider = UserSeatProvider { false },
            userSponsorProvider = UserSponsorProvider { null },
            userWinnerBadgeProvider = UserWinnerBadgeProvider { emptyList() },
        )

    private val user =
        User(
            id = 1L,
            email = "u@example.com",
            nickname = "u",
            roles = listOf(UserRole.USER),
        )

    private fun authenticate(current: User = user): Authentication {
        val authentication = mock(Authentication::class.java)

        given(authentication.isAuthenticated).willReturn(true)
        given(authentication.principal).willReturn(UserPrincipal(current))

        return authentication
    }

    private fun png(
        width: Int = 256,
        height: Int = 256,
    ): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val out = ByteArrayOutputStream()

        ImageIO.write(image, "png", out)

        return out.toByteArray()
    }

    /** A PNG header claiming a size nothing could hold, over no pixel data at all. */
    private fun pngClaiming(
        width: Int,
        height: Int,
    ): ByteArray {
        val ihdr =
            ByteArrayOutputStream().apply {
                write("IHDR".toByteArray(Charsets.US_ASCII))

                for (value in listOf(width, height)) {
                    write(value ushr 24)
                    write(value ushr 16 and 0xFF)
                    write(value ushr 8 and 0xFF)
                    write(value and 0xFF)
                }

                write(8)
                write(6)
                write(0)
                write(0)
                write(0)
            }.toByteArray()

        val crc = CRC32().apply { update(ihdr) }.value

        return ByteArrayOutputStream().apply {
            write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
            write(byteArrayOf(0, 0, 0, 13))
            write(ihdr)
            write(byteArrayOf((crc ushr 24).toByte(), (crc ushr 16).toByte(), (crc ushr 8).toByte(), crc.toByte()))
        }.toByteArray()
    }

    private fun upload(file: MultipartFile) = service.uploadAvatar(authenticate(), file)

    @Test
    fun `a real png is accepted and stored`() {
        given(fileService.uploadFile(nn(any(MultipartFile::class.java)))).willReturn("blob-1")
        given(fileService.getFileUrl("blob-1")).willReturn("https://example.test/bucket/blob-1")
        given(userRepository.save(nn(any(User::class.java)))).willAnswer { it.getArgument<User>(0) }

        val result = upload(MockMultipartFile("file", "me.png", "image/png", png()))

        assertThat(result.avatarUrl).isEqualTo("https://example.test/bucket/blob-1")
    }

    @Test
    fun `an empty file is refused`() {
        assertThatThrownBy { upload(MockMultipartFile("file", "me.png", "image/png", ByteArray(0))) }
            .isInstanceOf(ApiException::class.java)

        verify(fileService, never()).uploadFile(nn(any(MultipartFile::class.java)))
    }

    @Test
    fun `a file over the cap is refused before it is stored`() {
        val tooBig = ByteArray(3 * 1024 * 1024)

        assertThatThrownBy { upload(MockMultipartFile("file", "me.png", "image/png", tooBig)) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("KB")

        verify(fileService, never()).uploadFile(nn(any(MultipartFile::class.java)))
    }

    @Test
    fun `an svg is refused, whatever it is called`() {
        // The one that matters most: a public bucket serving an SVG is serving
        // whatever script the SVG carries.
        val svg = """<svg xmlns="http://www.w3.org/2000/svg"><script>alert(1)</script></svg>""".toByteArray()

        assertThatThrownBy { upload(MockMultipartFile("file", "me.svg", "image/svg+xml", svg)) }
            .isInstanceOf(ApiException::class.java)

        verify(fileService, never()).uploadFile(nn(any(MultipartFile::class.java)))
    }

    @Test
    fun `a file that lies about its type is refused`() {
        // Declared PNG, but the first bytes say otherwise. The content type is
        // the caller's claim; the bytes are the evidence.
        val html = "<html><body>not a picture</body></html>".toByteArray()

        assertThatThrownBy { upload(MockMultipartFile("file", "me.png", "image/png", html)) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("claims")

        verify(fileService, never()).uploadFile(nn(any(MultipartFile::class.java)))
    }

    @Test
    fun `an image too large to draw is refused`() {
        assertThatThrownBy {
            upload(MockMultipartFile("file", "me.png", "image/png", png(width = 4096, height = 64)))
        }.isInstanceOf(ApiException::class.java)
            .hasMessageContaining("2048")

        verify(fileService, never()).uploadFile(nn(any(MultipartFile::class.java)))
    }

    @Test
    fun `a header claiming an impossible size never reaches a decode`() {
        // A solid-colour 100000x100000 PNG is a few kilobytes: it walks past the
        // size cap, and measuring it by decoding it asks the JVM for tens of
        // gigabytes. The dimensions come off the header instead.
        val bomb = pngClaiming(100_000, 100_000)

        assertThat(bomb.size).isLessThan(1024)

        assertThatThrownBy { upload(MockMultipartFile("file", "me.png", "image/png", bomb)) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("2048")

        verify(fileService, never()).uploadFile(nn(any(MultipartFile::class.java)))
    }

    @Test
    fun `a webp is refused for what it is, not as an unreadable file`() {
        // This JVM has no WebP reader, so a genuine WebP used to pass the
        // signature check and then be called unreadable. It is now turned away
        // at the type check, which is the true reason.
        val webp =
            ByteArrayOutputStream().apply {
                write("RIFF".toByteArray(Charsets.US_ASCII))
                write(byteArrayOf(0x1A, 0, 0, 0))
                write("WEBPVP8L".toByteArray(Charsets.US_ASCII))
                write(ByteArray(14))
            }.toByteArray()

        assertThatThrownBy { upload(MockMultipartFile("file", "me.webp", "image/webp", webp)) }
            .isInstanceOf(ApiException::class.java)
            .hasMessageContaining("PNG or JPEG")
    }

    @Test
    fun `a jpeg is accepted too`() {
        given(fileService.uploadFile(nn(any(MultipartFile::class.java)))).willReturn("blob-1")
        given(fileService.getFileUrl("blob-1")).willReturn("https://example.test/bucket/blob-1")
        given(userRepository.save(nn(any(User::class.java)))).willAnswer { it.getArgument<User>(0) }

        val out = ByteArrayOutputStream()

        ImageIO.write(BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB), "jpg", out)

        val result = upload(MockMultipartFile("file", "me.jpg", "image/jpeg", out.toByteArray()))

        assertThat(result.avatarUrl).isEqualTo("https://example.test/bucket/blob-1")
    }

    @Test
    fun `removing an avatar survives a blob the bucket has already lost`() {
        val removing = user.copy(avatarUrl = "https://example.test/bucket/blob-0")

        given(userRepository.save(nn(any(User::class.java)))).willAnswer { it.getArgument<User>(0) }
        given(fileService.deleteFile("blob-0")).willAnswer { throw IllegalStateException("gone") }

        service.deleteAvatar(authenticate(removing))

        verify(userRepository).save(nn(any(User::class.java)))
    }

    @Test
    fun `a bucket that has already lost the old blob does not fail the new upload`() {
        // The picture is replaced before this runs, so a failure here would turn
        // a successful upload into a 500 on the tidy-up.
        val replacing = user.copy(avatarUrl = "https://example.test/bucket/blob-0")

        given(fileService.uploadFile(nn(any(MultipartFile::class.java)))).willReturn("blob-1")
        given(fileService.getFileUrl("blob-1")).willReturn("https://example.test/bucket/blob-1")
        given(userRepository.save(nn(any(User::class.java)))).willAnswer { it.getArgument<User>(0) }
        given(fileService.deleteFile("blob-0")).willAnswer { throw IllegalStateException("gone") }

        val result = service.uploadAvatar(authenticate(replacing), MockMultipartFile("file", "me.png", "image/png", png()))

        assertThat(result.avatarUrl).isEqualTo("https://example.test/bucket/blob-1")
    }
}
