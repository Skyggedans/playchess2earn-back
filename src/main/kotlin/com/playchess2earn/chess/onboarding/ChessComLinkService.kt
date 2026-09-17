package com.playchess2earn.chess.onboarding

import com.playchess2earn.chess.onboarding.dto.ChessComChallengeDto
import com.playchess2earn.chess.onboarding.dto.ChessComVerifyResponse
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.UserService
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.client.HttpClientErrorException
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.util.Date

/**
 * Chess.com account linking via a profile-code challenge (chess.com has no OAuth):
 * we hand the player a one-time token, they paste it into their chess.com profile
 * Name or Location field, and we read the public profile back to confirm ownership
 * before freezing the rating snapshot. The token can then be removed.
 */
@Service
class ChessComLinkService(
    private val chessComClient: ChessComClient,
    private val linkedAccountRepository: LinkedChessAccountRepository,
    private val userService: UserService,
    private val properties: ChessComProperties,
) {
    private val secureRandom = SecureRandom()

    /** Begin linking [username]: verify it exists, issue a token, store a PENDING link. */
    @Transactional
    fun start(
        user: User,
        username: String,
    ): ChessComChallengeDto {
        val userId = user.id ?: throw ApiException(HttpStatus.FORBIDDEN, "User must be authenticated")

        val normalized = username.trim().lowercase()

        if (normalized.isEmpty()) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Username is required")
        }

        // Confirm the account exists (404 => unknown username); the profile
        // itself is read again at verification.
        try {
            val _ = chessComClient.profile(normalized)
        } catch (e: HttpClientErrorException.NotFound) {
            throw ApiException(HttpStatus.NOT_FOUND, "Chess.com user not found")
        }

        val token = generateToken()
        val existing = linkedAccountRepository.findByUserIdAndPlatform(userId, LinkedPlatform.CHESSDOTCOM)

        val row =
            existing?.copy(
                status = LinkStatus.PENDING,
                externalUsername = normalized,
                challengeToken = token,
                challengeIssuedAt = Date(),
            ) ?: LinkedChessAccount(
                userId = userId,
                platform = LinkedPlatform.CHESSDOTCOM,
                externalUsername = normalized,
                status = LinkStatus.PENDING,
                challengeToken = token,
                challengeIssuedAt = Date(),
            )

        linkedAccountRepository.save(row)

        return ChessComChallengeDto(
            username = normalized,
            token = token,
            instructions =
                "Add this code to your chess.com profile Name or Location " +
                    "(Settings -> Profile), then come back and verify. You can remove it afterwards.",
        )
    }

    /** Poll for the token in the player's chess.com profile; on match, verify + snapshot. */
    @Transactional
    fun verify(user: User): ChessComVerifyResponse {
        val userId = user.id ?: throw ApiException(HttpStatus.FORBIDDEN, "User must be authenticated")

        val pending =
            linkedAccountRepository.findByUserIdAndPlatform(userId, LinkedPlatform.CHESSDOTCOM)
                ?: throw ApiException(HttpStatus.BAD_REQUEST, "No pending chess.com verification")

        val token =
            pending.challengeToken
                ?: throw ApiException(HttpStatus.BAD_REQUEST, "No pending chess.com verification")

        val issuedAt = pending.challengeIssuedAt?.toInstant()

        if (issuedAt == null || issuedAt.plus(Duration.ofMinutes(properties.tokenTtlMinutes)).isBefore(Instant.now())) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Verification code expired, please restart")
        }

        val username = pending.externalUsername
        val profile = chessComClient.profile(username)
        val haystack = "${profile.name.orEmpty()} ${profile.location.orEmpty()}"

        if (!haystack.contains(token, ignoreCase = true)) {
            return ChessComVerifyResponse(verified = false)
        }

        if (linkedAccountRepository.existsByPlatformAndExternalUsernameIgnoreCaseAndStatusAndUserIdNot(
                LinkedPlatform.CHESSDOTCOM,
                username,
                LinkStatus.VERIFIED,
                userId,
            )
        ) {
            throw ApiException(HttpStatus.CONFLICT, "This chess.com account is already linked to another player")
        }

        val stats = chessComClient.stats(username)

        val saved =
            linkedAccountRepository.save(
                pending.copy(
                    status = LinkStatus.VERIFIED,
                    verifiedAt = Date(),
                    challengeToken = null,
                    title = profile.title,
                    ratingBullet = stats.bullet?.last?.rating,
                    ratingBlitz = stats.blitz?.last?.rating,
                    ratingRapid = stats.rapid?.last?.rating,
                    ratingClassical = stats.daily?.last?.rating,
                    gamesBullet = stats.bullet?.games,
                    gamesBlitz = stats.blitz?.games,
                    gamesRapid = stats.rapid?.games,
                    gamesClassical = stats.daily?.games,
                ),
            )

        // The saved User is not needed: no later write in this flow chains on it.
        val _ = userService.linkChessDotCom(user, username, profile.title)

        return ChessComVerifyResponse(verified = true, account = saved.toDto())
    }

    private fun generateToken(): String {
        val body =
            (1..6)
                .map { TOKEN_ALPHABET[secureRandom.nextInt(TOKEN_ALPHABET.length)] }
                .joinToString("")

        return "PC2E-$body"
    }

    companion object {
        private const val TOKEN_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    }
}
