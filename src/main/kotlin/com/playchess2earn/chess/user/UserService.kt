package com.playchess2earn.chess.user

import com.playchess2earn.chess.email.EmailDto
import com.playchess2earn.chess.file.FileService
import com.playchess2earn.chess.presence.OnlinePresenceService
import com.playchess2earn.chess.session.SessionService
import com.playchess2earn.chess.shared.event.AccountClosedEvent
import com.playchess2earn.chess.shared.event.SendEmailEvent
import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.privacy.AudiencePolicy
import com.playchess2earn.chess.shared.rating.PlayerTitle
import com.playchess2earn.chess.shared.rating.playerTitleLabel
import com.playchess2earn.chess.shared.reputation.ReputationBand
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.shared.security.UserPrincipal
import com.playchess2earn.chess.shared.security.jwt.JwtProvider
import com.playchess2earn.chess.shared.security.oauth2.OAuth2UserInfo
import com.playchess2earn.chess.shared.util.FileUtil
import com.playchess2earn.chess.shared.util.ImageSniffer
import com.playchess2earn.chess.user.dto.*
import com.playchess2earn.chess.user.dto.UserPresenceDto
import jakarta.servlet.http.HttpServletRequest
import java.io.ByteArrayInputStream
import java.util.*
import javax.imageio.ImageIO
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.http.HttpStatus
import org.springframework.security.core.Authentication
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.multipart.MultipartFile

@Service
class UserService(
    private val userRepository: UserRepository,
    private val tokenRepository: TokenRepository,
    private val passwordEncoder: PasswordEncoder,
    private val userMapper: UserMapper,
    private val eventPublisher: ApplicationEventPublisher,
    private val fileService: FileService,
    private val jwtProvider: JwtProvider,
    private val userGameStatsProvider: UserGameStatsProvider,
    private val userChallengePolicyProvider: UserChallengePolicyProvider,
    private val sessionService: SessionService,
    private val accountLockProvider: AccountLockProvider,
    private val chatMuteProvider: ChatMuteProvider,
    private val responsiblePlayPort: ResponsiblePlayPort,
    private val onlinePresenceService: OnlinePresenceService,
    private val userOnlineVisibilityProvider: UserOnlineVisibilityProvider,
    private val userFriendshipProvider: UserFriendshipProvider,
    private val userSeatProvider: UserSeatProvider,
    private val userSponsorProvider: UserSponsorProvider,
    private val userWinnerBadgeProvider: UserWinnerBadgeProvider,
    private val signupProperties: SignupProperties = SignupProperties(),
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Overlays the caller's OWN standing account lock. Called from
     * [getCurrentUser] only: [getUser] must never carry it, so a visitor
     * reading a locked player's profile sees an ordinary payload.
     */
    /**
     * Puts the caller's own address back on their own DTO.
     *
     * [UserDto.email] is deliberately unmapped, because the same DTO is what a
     * stranger gets for a public profile and what a lobby row nests for both
     * players. Only the two `/user/@me` paths hand a user their own record, so
     * only they add it.
     */
    private fun withOwnEmail(
        dto: UserDto,
        user: User,
    ): UserDto = dto.copy(email = user.email)

    private fun withAccountLock(dto: UserDto): UserDto {
        val userId = dto.id ?: return dto

        val lock = accountLockProvider.lockFor(userId) ?: return dto

        return dto.copy(
            lock =
                AccountLockDto(
                    reason = lock.reason,
                    lockedAt = lock.lockedAt.time,
                    lockedUntil = lock.lockedUntil?.time,
                    caseId = lock.caseId,
                    kind = lock.kind,
                ),
        )
    }

    /**
     * Overlays the caller's OWN standing chat mute, on the same terms as
     * [withAccountLock]: the client needs it to explain a disabled composer,
     * and nobody else's client needs it at all.
     */
    private fun withChatMute(dto: UserDto): UserDto {
        val userId = dto.id ?: return dto

        val mute = chatMuteProvider.muteFor(userId) ?: return dto

        return dto.copy(
            mute =
                ChatMuteDto(
                    reason = mute.reason,
                    mutedAt = mute.mutedAt.time,
                    mutedUntil = mute.mutedUntil?.time,
                    caseId = mute.caseId,
                ),
        )
    }

    /**
     * Overlays the caller's OWN standing responsible-gaming pause, on the same
     * terms as [withAccountLock]: the client needs it to know the money side is
     * closed, and nobody else's client needs it at all.
     */
    private fun withResponsibleBreak(dto: UserDto): UserDto {
        val userId = dto.id ?: return dto

        val standing = responsiblePlayPort.breakFor(userId) ?: return dto

        return dto.copy(
            responsibleBreak =
                ResponsibleBreakDto(
                    kind = standing.kind.name,
                    startedAt = standing.startedAt.time,
                    endsAt = standing.endsAt?.time,
                    reopenEffectiveAt = standing.reopenEffectiveAt?.time,
                ),
        )
    }

    /**
     * Overlays the badge that belongs beside the rating.
     *
     * A verified title survives; only an account without one falls back to the
     * tier its headline rating earns. This used to derive unconditionally, which
     * overwrote every GM/IM read off a linked account with the rating tier.
     */
    private fun withTitle(dto: UserDto): UserDto = dto.copy(title = playerTitleLabel(dto.title, dto.rating))

    /**
     * Overlays the band the reputation score falls into.
     *
     * Derived from the same `shared` enum every other consumer gates on, so the
     * profile chip cannot disagree with the Reputation tab — which reads the
     * band off `ReputationDto`, where the server has always sent it.
     */
    private fun withReputationBand(dto: UserDto): UserDto = dto.copy(reputationBand = ReputationBand.of(dto.reputation))

    /**
     * Overlays whether this account is at the board, when [viewerId] is allowed
     * to know.
     *
     * Null presence and offline presence are deliberately different answers:
     * null is "this is not yours to see", and the profile draws nothing at all
     * for it rather than asserting somebody is away. The default for an account
     * that has never opened its privacy settings is FRIENDS, the same default
     * the leaderboard and the friends list already apply.
     *
     * The same setting governs the live flag and the last-seen stamp. They are
     * arguably different disclosures — one says "right now", the other draws a
     * timeline of somebody's evenings — but inventing a second setting is a
     * product decision, and folding the stronger one under the stricter of the
     * two switches we have is the answer that cannot leak.
     */
    private fun withPresence(
        dto: UserDto,
        viewerId: Long?,
    ): UserDto {
        val userId = dto.id ?: return dto
        val isSelf = userId == viewerId

        val allowed =
            userOnlineVisibilityProvider
                .onlineVisibilityFor(userId)
                .allows(
                    isSelf = isSelf,
                    isFriend = viewerId != null && userFriendshipProvider.areFriends(userId, viewerId),
                )

        if (!allowed) return dto

        val isOnline = onlinePresenceService.isOnline(userId)

        return dto.copy(
            presence =
                UserPresenceDto(
                    online = isOnline,
                    // Not read while they are connected: the stamp is when
                    // their newest session opened, and "last seen 20 minutes
                    // ago" under a green dot reads as a contradiction.
                    lastSeenAt =
                        if (isOnline) null else onlinePresenceService.lastSeenAt(userId)?.toEpochMilli(),
                ),
        )
    }

    /** Overlays profile game aggregates (time played, completion counts) onto a persisted user's DTO. */
    private fun withGameStats(dto: UserDto): UserDto {
        val userId = dto.id ?: return dto

        val stats = userGameStatsProvider.statsFor(userId)

        return dto.copy(
            timePlayedMs = stats.timePlayedMs,
            gamesCompleted = stats.gamesCompleted,
            gamesStarted = stats.gamesStarted,
        )
    }

    fun loadUserByEmail(email: String): User =
        userRepository
            .findByEmailIgnoringCase(email)
            ?: throw ApiException(HttpStatus.NOT_FOUND, "User not found")

    /** Store a verified lichess handle on the user (profile badge). */
    @Transactional
    fun linkLichess(
        user: User,
        handle: String,
        title: String? = null,
    ): User = userRepository.save(user.copy(lichess = handle, title = title ?: user.title))

    /** Store a verified chess.com handle on the user (profile badge). */
    @Transactional
    fun linkChessDotCom(
        user: User,
        handle: String,
        title: String? = null,
    ): User = userRepository.save(user.copy(chessdotcom = handle, title = title ?: user.title))

    /** Stamp onboarding as done so the router stops gating the wizard. Idempotent per caller. */
    @Transactional
    fun markOnboarded(
        user: User,
        at: Date,
    ): User = userRepository.save(user.copy(onboardingCompletedAt = at))

    /**
     * A player's public profile. [viewerId] is the signed-in caller, if any, and
     * decides only whether presence is on the payload — everything else here is
     * public.
     */
    fun getUser(
        nickname: String,
        viewerId: Long? = null,
    ): UserDto {
        val user =
            userRepository.findByNickname(nickname)
                ?: throw ApiException(HttpStatus.NOT_FOUND, "User not found")

        val challengePolicy =
            user.id
                ?.let { userChallengePolicyProvider.challengePolicyFor(it) }
                ?: AudiencePolicy.EVERYONE

        val dto = userMapper.mapToDto(user).copy(challengePolicy = challengePolicy)

        return withWinnerBadges(withSponsor(withPresence(withReputationBand(withTitle(withGameStats(dto))), viewerId)))
    }

    /**
     * Overlays the brand this player acts for, when its page is public — the
     * sponsor card a visitor sees on the profile (EG-756). Public profile
     * only: a lobby row's players are mapped elsewhere and never carry it.
     */
    private fun withSponsor(dto: UserDto): UserDto {
        val userId = dto.id ?: return dto

        return dto.copy(sponsor = userSponsorProvider.sponsorFor(userId))
    }

    /**
     * Overlays the winner badges this player carries (EG-763), left null when
     * there are none so the key is absent. Public profile only, like
     * [withSponsor].
     */
    private fun withWinnerBadges(dto: UserDto): UserDto {
        val userId = dto.id ?: return dto

        return dto.copy(winnerBadges = userWinnerBadgeProvider.winnerBadgesFor(userId).takeIf { it.isNotEmpty() })
    }

    fun getCurrentUser(authentication: Authentication): UserDto {
        if (authentication.principal is String) {
            return UserDto(
                email = authentication.principal as String,
                nickname = authentication.principal as String,
                enabled = true,
                roles =
                    authentication.authorities.map { grantedAuthority ->
                        UserRole.valueOf(grantedAuthority.authority)
                    },
            )
        }

        val user = getAuthenticatedUser(authentication)
        val userDto = withOwnEmail(userMapper.mapToDto(user), user)

        // Stated rather than looked up. Whoever is reading this is demonstrably
        // here, and asking Redis would answer "offline" on a cold start whose
        // STOMP socket has not connected yet — and then the profile would tell
        // the person reading it when they were last seen.
        val own = userDto.copy(roles = user.roles, presence = UserPresenceDto(online = true))

        return withReputationBand(
            withTitle(
                withResponsibleBreak(withChatMute(withAccountLock(withGameStats(own)))),
            ),
        )
    }

    /**
     * Opens the account for a Google sign-up nobody has registered yet.
     *
     * The nickname is derived (see [derivedNickname]) and made unique by
     * [availableNickname]; it used to be Google's display name verbatim, which
     * died on the unique index for the second "Alex" and on a
     * NullPointerException when the `profile` scope was declined (EG-428). The
     * player changes it in the settings.
     */
    @Transactional
    fun createOauth2User(oAuth2UserInfo: OAuth2UserInfo): User {
        val attributes = oAuth2UserInfo.attributes

        return User(
            email = normalizedEmail(oAuth2UserInfo.email),
            nickname = availableNickname(derivedNickname(oAuth2UserInfo)),
            provider = AuthProvider.GOOGLE,
            roles = listOf(UserRole.USER),
            // Open, and confirmed on arrival: Google verified this address, and
            // there is no inbox of OURS to confirm. Both are explicit because the
            // entity defaults `enabled` to false -- which, once sign-in enforces
            // it, would lock every Google account out on its first visit.
            enabled = true,
            emailConfirmedAt = Date(),
        ).let {
            if (attributes.containsKey("picture")) {
                it.copy(
                    avatarUrl = attributes["picture"] as? String,
                )
            } else {
                it
            }
        }.let {
            userRepository.save(it)
        }
    }

    /**
     * Registers an account whose only credential is a proven Ethereum address.
     *
     * [email] is synthetic and deliberately undeliverable. It is NOT optional:
     * the JWT subject is the e-mail (`JwtProvider` builds it from
     * `UserPrincipal.getName()` and resolves it back with
     * `findByEmailIgnoringCase`), and
     * `users.email` is unique -- an account without one 404s on its first
     * authenticated request.
     *
     * Confirmed on arrival, because a key signature IS the proof of identity
     * here; there is no inbox of ours to verify, and an unconfirmed wallet
     * account would meet the sign-in gate it can never satisfy.
     *
     * `onboardingCompletedAt` stays null, so the router sends the new player
     * through onboarding, where the derived nickname gets replaced by a real one.
     */
    @Transactional
    fun createWalletUser(
        email: String,
        nickname: String,
    ): User =
        userRepository.save(
            User(
                email = email,
                nickname = nickname,
                // No password. `User.password` is already nullable, and a random
                // one would be a credential nobody can use and everybody can try.
                password = null,
                provider = AuthProvider.WALLET,
                roles = listOf(UserRole.USER),
                enabled = true,
                emailConfirmedAt = Date(),
            ),
        )

    fun createTelegramUser(
        email: String,
        nickname: String,
    ): User =
        userRepository.save(
            User(
                email = email,
                nickname = nickname,
                // No password: Telegram's signature is the only way in, as the
                // wallet's is for a wallet account.
                password = null,
                provider = AuthProvider.TELEGRAM,
                roles = listOf(UserRole.USER),
                enabled = true,
                emailConfirmedAt = Date(),
            ),
        )

    fun existsByNickname(nickname: String): Boolean = userRepository.existsByNicknameIgnoreCase(nickname)

    /**
     * `bot_` is the bots' prefix (EG-882). The DTOs refuse it as a field
     * error; this repeats the rule for any caller that is not a controller.
     */
    private fun requireNotBotNickname(nickname: String) {
        if (isBotNickname(nickname)) throw ApiException(HttpStatus.BAD_REQUEST, "That username is reserved")
    }

    /**
     * The nickname a Google sign-up starts from: the display name Google
     * reports, its whitespace collapsed and cut to [DERIVED_NICKNAME_MAX] so a
     * suffix still fits the 16 characters a nickname may have.
     *
     * Without the `profile` scope there is no name. The e-mail's local part is
     * NOT the fallback: the address is private here (only its owner is ever
     * sent it), and a nickname is public -- so the account starts as a
     * numbered [NICKNAME_PLACEHOLDER] instead.
     */
    private fun derivedNickname(info: OAuth2UserInfo): String =
        info.name
            ?.replace(WHITESPACE, " ")
            ?.trim()
            ?.take(DERIVED_NICKNAME_MAX)
            ?.trim()
            ?.takeIf { it.length >= NICKNAME_MIN_LENGTH }
            ?: NICKNAME_PLACEHOLDER

    /**
     * [requested], or it with a short random suffix when somebody already holds
     * it.
     *
     * Nicknames are unique, and a derived one collides as a matter of course: a
     * wallet address shortens to the same `0x1234…abcd` form as others, and
     * display names are not unique in the world -- the second "Alex" to sign up
     * with Google used to die on the unique index (EG-428). A placeholder to get
     * the account created; the player picks a real one in the settings.
     *
     * The check and the insert are not atomic: two sign-ups racing for one stem
     * can still meet the index, and the callers turn that into a refusal.
     */
    fun availableNickname(requested: String): String {
        // A display name or a Telegram handle that looks like a bot's (EG-882).
        val stem = if (isBotNickname(requested)) NICKNAME_PLACEHOLDER else requested

        if (!userRepository.existsByNicknameIgnoreCase(stem)) return stem

        return generateSequence { UUID.randomUUID().toString().take(NICKNAME_SUFFIX_LENGTH) }
            .map { "$stem$it" }
            .first { !userRepository.existsByNicknameIgnoreCase(it) }
    }

    fun findById(id: Long): User? = userRepository.findById(id).orElse(null)

    /**
     * The bookkeeping for "Google has just proven this address", for ANY
     * existing account -- and so the way a password account gets linked to
     * Google. Nothing more is needed for the link: sign-in never looks at
     * [User.provider], so `provider` stays what it was, a record of how the
     * account was opened.
     *
     * Confirms the e-mail if it never was. A local sign-up whose link was never
     * clicked is refused by `AuthController.login`, and Google's `email_verified`
     * is at least as strong a proof as our own link, so it counts. This is only
     * safe because `CustomOAuth2UserService` refuses an unverified address
     * before calling here -- otherwise anyone could claim an account by opening
     * a Google account on its e-mail.
     *
     * The password survives only if the address had ALREADY been confirmed: the
     * link proved the inbox, so whoever set the password owned it. On an
     * unconfirmed account nobody has proven that -- a stranger can sign up on
     * somebody else's address with a password of their choosing and simply not
     * confirm; when the owner then arrives through Google, confirming the
     * account with that password kept would hand the stranger a way in. So it
     * goes, along with the confirmation link it was waiting on, and the owner
     * sets one through the reset link, which lands in the inbox only they
     * control. The old 409 refused this whole case; linking it is what makes
     * the password unsafe to keep.
     *
     * Takes Google's picture only when the player has no avatar: one they chose
     * is never overwritten.
     */
    @Transactional
    fun updateOauth2User(
        user: User,
        oAuth2UserInfo: OAuth2UserInfo,
    ): User {
        val confirmed = user.emailConfirmedAt != null

        if (!confirmed) {
            tokenRepository.deleteByUserIdAndType(user.id!!, TokenType.EMAIL_CONFIRM)
        }

        return userRepository.save(
            user.copy(
                password = user.password.takeIf { confirmed },
                emailConfirmedAt = user.emailConfirmedAt ?: Date(),
                avatarUrl = user.avatarUrl ?: (oAuth2UserInfo.attributes["picture"] as? String),
            ),
        )
    }

    /**
     * Registers a local account and sends its confirmation link.
     *
     * Uniqueness is checked here rather than left to the unique indexes, so a
     * duplicate answers 409 with a code the client can branch on instead of a 400
     * carrying a raw Postgres constraint violation. The indexes still decide the
     * race between two simultaneous sign-ups -- `ControllerAdvice` turns that
     * into the same 409.
     */
    @Transactional
    fun create(createDto: UserCreateDto) {
        requireNotBotNickname(createDto.nickname)

        val email = normalizedEmail(createDto.email)

        if (userRepository.existsByEmailIgnoreCase(email)) {
            throw CodedApiException(
                HttpStatus.CONFLICT,
                ApiErrorCode.EMAIL_TAKEN,
                "That e-mail is already registered",
            )
        }

        if (userRepository.existsByNicknameIgnoreCase(createDto.nickname)) {
            throw CodedApiException(
                HttpStatus.CONFLICT,
                ApiErrorCode.NICKNAME_TAKEN,
                "That username is already taken",
            )
        }

        val user =
            User(
                email = email,
                nickname = createDto.nickname,
                password = passwordEncoder.encode(createDto.password),
                provider = AuthProvider.LOCAL,
                roles = listOf(UserRole.USER),
                // Open, but NOT confirmed: `emailConfirmedAt` stays null until the
                // link below is followed, and sign-in refuses until it is. With
                // the confirmation switched off (EG-726) the account is stamped
                // here instead, and there is no link to send.
                enabled = true,
                emailConfirmedAt = if (signupProperties.emailConfirmationRequired) null else Date(),
            ).let {
                userRepository.save(it)
            }

        if (signupProperties.emailConfirmationRequired) sendConfirmationEmail(user)
    }

    /** Mints a fresh confirmation token, retiring any earlier one, and mails it. */
    private fun sendConfirmationEmail(user: User) {
        tokenRepository.deleteByUserIdAndType(user.id!!, TokenType.EMAIL_CONFIRM)

        val token = tokenRepository.save(Token(user, TokenType.EMAIL_CONFIRM))

        EmailDto(
            recipient = user.email,
            subject = "Confirm your email for PlayInChess",
            url = "/emailconfirm/" + token.token,
            templateName = "registration",
        ).also {
            eventPublisher.publishEvent(SendEmailEvent(it))
        }
    }

    @Transactional
    fun update(
        authentication: Authentication,
        updateDto: UserUpdateDto,
    ): UserDto {
        val authenticatedUser = getAuthenticatedUser(authentication)
        val nickname = updateDto.nickname ?: authenticatedUser.nickname

        // A name already held stays; a new one may not look like a bot's.
        if (nickname != authenticatedUser.nickname) requireNotBotNickname(nickname)

        // A board names its players by the nickname they sat down with, and
        // every check of who may move, resign, chat or boost compares against
        // it: renamed at the board, the owner lost the seat and whoever took
        // the freed name next got it, with the stake still on this account
        // (EG-696). Exact match on purpose -- a change of case is a change too.
        if (nickname != authenticatedUser.nickname && userSeatProvider.isSeated(authenticatedUser.id!!)) {
            throw ApiException(HttpStatus.CONFLICT, "Finish or cancel your games before changing your nickname")
        }

        return authenticatedUser
            .copy(
                nickname = nickname,
                country = updateDto.country,
                bio = updateDto.bio,
                firstName = updateDto.firstName,
                lastName = updateDto.lastName,
            ).let {
                userRepository.save(it)
            }.let {
                // Their own record, so it carries their own address.
                withOwnEmail(userMapper.mapToDto(it), it)
            }
    }

    @Transactional
    fun delete(authentication: Authentication) {
        val authenticatedUser = getAuthenticatedUser(authentication)

        userRepository.save(
            authenticatedUser.copy(
                enabled = false,
            ),
        )

        // Here and now, not from a listener after the commit: its sockets close
        // and its tokens are cut off at once (EG-538). The filter and the
        // refresh refuse a closed account too (EG-540), but only once this
        // commits.
        sessionService.revokeAll(authenticatedUser.id!!)

        // A soft delete here, and a real one wherever somebody is holding
        // something that should not outlive the account. `user` does not need
        // to know who that is.
        eventPublisher.publishEvent(AccountClosedEvent(authenticatedUser.id!!))

        SecurityContextHolder.getContext().authentication.isAuthenticated = false
    }

    /**
     * Redeems an e-mail confirmation link.
     *
     * Expiry and kind are BOTH checked, and are reported apart: an expired link
     * has a one-click way out ("send me a fresh one") that a bogus one does not,
     * so collapsing them would show the wrong screen. The kind check is what stops
     * a password-reset token from verifying an address.
     */
    @Transactional
    fun confirm(token: String) {
        val existsToken = requireRedeemableToken(token, TokenType.EMAIL_CONFIRM)

        val user =
            userRepository.findById(existsToken.userId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "User not found")
            }

        userRepository.save(
            user.copy(
                emailConfirmedAt = user.emailConfirmedAt ?: Date(),
            ),
        )

        tokenRepository.deleteById(existsToken.id!!)
    }

    /**
     * Loads a token and refuses it unless it is of [type] and still in date.
     *
     * An unknown token, a token of the wrong kind and an already-spent one are
     * one answer on purpose: distinguishing them tells a guesser which of their
     * guesses was close.
     */
    private fun requireRedeemableToken(
        token: String,
        type: TokenType,
    ): Token {
        val found =
            tokenRepository
                .findByToken(token)
                .orElseThrow {
                    CodedApiException(HttpStatus.NOT_FOUND, ApiErrorCode.TOKEN_INVALID, "Token not found")
                }

        if (found.type != type) {
            throw CodedApiException(HttpStatus.NOT_FOUND, ApiErrorCode.TOKEN_INVALID, "Token not found")
        }

        if (found.isExpired()) {
            throw CodedApiException(HttpStatus.GONE, ApiErrorCode.TOKEN_EXPIRED, "Token expired")
        }

        return found
    }

    /**
     * Sends another confirmation link, if there is anything to confirm.
     *
     * Silent for an unknown address, a closed account and an already-confirmed
     * one alike. It used to answer 404 for an unknown e-mail, which made this
     * endpoint a free "is this person registered here?" oracle -- something
     * `/auth/login` is careful not to be.
     */
    @Transactional
    fun resendConfirmation(email: String) {
        val user = userRepository.findByEmailIgnoringCase(email) ?: return

        if (!user.enabled || user.emailConfirmedAt != null) return

        sendConfirmationEmail(user)
    }

    /**
     * Mails a password-reset link. Silent for an unknown or closed account, for
     * the same anti-enumeration reason as [resendConfirmation] -- and because the
     * sign-in page deliberately shows "check your inbox" either way.
     */
    @Transactional
    fun resetPassword(email: String) {
        val user = userRepository.findByEmailIgnoringCase(email) ?: return

        if (!user.enabled) return

        tokenRepository.deleteByUserIdAndType(user.id!!, TokenType.PASSWORD_RESET)

        val token = tokenRepository.save(Token(user, TokenType.PASSWORD_RESET))

        EmailDto(
            recipient = user.email,
            subject = "Reset your PlayInChess password",
            // The APP's route, not the API's. This used to point at
            // `/user/password/change?token=`, which is a POST endpoint -- so the
            // link in the e-mail could not possibly complete a reset, and the
            // three-step flow was broken at its last step.
            url = "/reset-password/" + token.token,
            templateName = "reset-password",
        ).also {
            eventPublisher.publishEvent(SendEmailEvent(it))
        }
    }

    @Transactional
    fun changePassword(
        token: String,
        changePasswordDto: UserChangePasswordDto,
    ) {
        val token = requireRedeemableToken(token, TokenType.PASSWORD_RESET)

        val user =
            userRepository.findById(token.userId).orElseThrow {
                ApiException(HttpStatus.NOT_FOUND, "User not found")
            }

        userRepository.save(
            user.copy(
                password = passwordEncoder.encode(changePasswordDto.password),
            ),
        )

        tokenRepository.deleteById(token.id!!)

        // Every device signed out, whoever holds a copy of its tokens: a reset
        // is exactly when the owner expects it (EG-538). The reset itself is not
        // signed in, so there is no session of its own to keep.
        sessionService.revokeAll(user.id!!)
    }

    fun getAvatar(nickname: String): UserAvatarDto =
        userMapper
            .mapToDto(
                userRepository.findByNickname(nickname) ?: throw ApiException(
                    HttpStatus.NOT_FOUND,
                    "User not found",
                ),
            ).let {
                UserAvatarDto(it.avatarUrl)
            }

    fun getCurrentAvatar(authentication: Authentication): UserAvatarDto = UserAvatarDto(getAuthenticatedUser(authentication).avatarUrl)

    fun uploadAvatar(
        authentication: Authentication,
        file: MultipartFile,
    ): UserAvatarDto {
        val user = getAuthenticatedUser(authentication)

        validateAvatar(file)

        val previousUrl = user.avatarUrl

        val fileUrl =
            fileService
                .uploadFile(file)
                .let { fileName ->
                    fileService.getFileUrl(fileName)
                }

        userRepository.save(
            user.copy(
                avatarUrl = fileUrl,
            ),
        )

        deleteQuietly(previousUrl)

        return UserAvatarDto(fileUrl)
    }

    fun deleteAvatar(authentication: Authentication) {
        val user = getAuthenticatedUser(authentication)
        val previousUrl = user.avatarUrl

        userRepository.save(
            user.copy(
                avatarUrl = null,
            ),
        )

        deleteQuietly(previousUrl)
    }

    /**
     * What may become somebody's avatar.
     *
     * There was nothing here at all: the bytes went straight to
     * [FileService.uploadFile], which writes them to a public-read bucket under
     * a random name and hands back a stable URL. The only ceiling was Spring's
     * `max-file-size`, so any account could park a 6 MB SVG carrying a script —
     * or anything else — on a host we own and link to it forever. No client
     * could reach the endpoint, which is not the same as it being unreachable.
     *
     * Lifted from [SponsorLogoService.validate], minus its 1:4–4:1 rule: an
     * avatar is drawn square-cropped, and the dimension cap already bounds the
     * pixel count, so a ratio check would refuse pictures that render fine.
     */
    private fun validateAvatar(file: MultipartFile) {
        if (file.isEmpty) {
            throw ApiException(HttpStatus.BAD_REQUEST, "The file is empty")
        }

        if (file.size > AVATAR_MAX_BYTES) {
            throw ApiException(
                HttpStatus.BAD_REQUEST,
                "An avatar must be under ${AVATAR_MAX_BYTES / 1024} KB",
            )
        }

        val contentType =
            file.contentType
                ?.lowercase()
                ?.substringBefore(';')
                ?.trim()

        if (contentType == null || contentType !in AVATAR_CONTENT_TYPES) {
            throw ApiException(HttpStatus.BAD_REQUEST, "An avatar must be a PNG or JPEG image")
        }

        val bytes = file.bytes

        // The declared type is the caller's claim; the first bytes are the
        // file's own account of itself, and only the second one is evidence.
        if (!ImageSniffer.looksLike(contentType, bytes)) {
            throw ApiException(HttpStatus.BAD_REQUEST, "That file is not the image type it claims to be")
        }

        // Dimensions from the header, BEFORE any decode: a solid-colour
        // 100000x100000 PNG is a few kilobytes, so it clears the size cap and
        // then asks the JVM for tens of gigabytes on the way to being measured.
        val (width, height) =
            ImageSniffer.dimensions(bytes)
                ?: throw ApiException(HttpStatus.BAD_REQUEST, "That file could not be read as an image")

        if (width > AVATAR_MAX_DIMENSION || height > AVATAR_MAX_DIMENSION) {
            throw ApiException(
                HttpStatus.BAD_REQUEST,
                "An avatar must be at most ${AVATAR_MAX_DIMENSION}x$AVATAR_MAX_DIMENSION",
            )
        }

        // Only now, with the allocation bounded by the cap above, is decoding
        // the whole bitmap safe — and it is what proves the pixels are intact
        // rather than merely that the header parses.
        if (runCatching { ImageIO.read(ByteArrayInputStream(bytes)) }.getOrNull() == null) {
            throw ApiException(HttpStatus.BAD_REQUEST, "That file could not be read as an image")
        }
    }

    /**
     * Drop the blob the avatar used to point at.
     *
     * Quietly, because the picture has already been replaced by the time this
     * runs: a bucket that has lost the old object on its own would otherwise
     * turn a successful upload into a 500 on the tidy-up.
     */
    private fun deleteQuietly(previousUrl: String?) {
        val name = previousUrl?.let(FileUtil::fileNameFromUrl) ?: return

        runCatching { fileService.deleteFile(name) }
            .onFailure { log.warn("Could not remove the previous avatar blob {}", name, it) }
    }

    /**
     * The signed-in caller's id, or null when there is not one.
     *
     * Never throws: its callers are endpoints that answer a signed-out visitor
     * perfectly well and only want to know whether somebody is there. An
     * anonymous request resolves `authentication` to null, and a token whose
     * principal is a bare e-mail string belongs to no row.
     */
    fun viewerIdOf(authentication: Authentication?): Long? =
        (authentication?.principal as? UserPrincipal)?.id

    fun getAuthenticatedUser(authentication: Authentication): User {
        if (!authentication.isAuthenticated) {
            throw ApiException(HttpStatus.FORBIDDEN, "User must be authenticated")
        }

        return when (val principal = authentication.principal) {
            is String -> {
                User(
                    email = principal,
                    nickname = principal,
                    provider = AuthProvider.LOCAL,
                    roles =
                        authentication.authorities.map { grantedAuthority ->
                            UserRole.valueOf(grantedAuthority.authority)
                        },
                )
            }

            is UserPrincipal -> {
                principal.user
            }

            else -> {
                throw ApiException(HttpStatus.FORBIDDEN, "Invalid principal")
            }
        }
    }

    fun updateRefreshToken(
        tokenDto: TokenDto,
        request: HttpServletRequest,
    ): TokenDto {
        val oldAccessToken = tokenDto.accessToken
        val oldRefreshToken = tokenDto.refreshToken

        // A refresh token, not merely a live one: an access token passed this
        // check too and came back with a seven-day refresh token (EG-693).
        if (!jwtProvider.validateRefreshToken(oldRefreshToken)) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Invalid refresh token")
        }

        val refreshSid = jwtProvider.sessionIdOf(oldRefreshToken)
        val accessSid = jwtProvider.sessionIdOf(oldAccessToken)

        // Reject tokens from different sessions being recombined.
        if (refreshSid != null && accessSid != null && refreshSid != accessSid) {
            throw ApiException(HttpStatus.BAD_REQUEST, "Token session mismatch")
        }

        val authentication = jwtProvider.getAuthenticationExpiredToken(oldAccessToken)
        val userId =
            (authentication.principal as UserPrincipal).id
                ?: throw ApiException(HttpStatus.FORBIDDEN, "User must be authenticated")

        // Durable revoke gate: a missing/revoked session row rejects the refresh,
        // keeping a revoked device dead past its access token's lifetime. A token
        // with no sid (pre-sessions) is upgraded to a fresh session, capturing the
        // request's device metadata so the current device gets a real label.
        // The presented refresh token is spent here, and one spent before
        // revokes the session (EG-693).
        val session =
            sessionService.rotate(userId, refreshSid, jwtProvider.refreshGenerationOf(oldRefreshToken), request)

        val accessToken = jwtProvider.createAccessToken(authentication, session.id)
        val refreshToken = jwtProvider.createRefreshToken(session.id, session.generation)

        return TokenDto(accessToken, refreshToken)
    }

    internal companion object {
        /**
         * An avatar is drawn at 34–64 logical pixels. Two megabytes is already
         * far more than that needs; the point of the cap is that the bucket is
         * public-read, so anything accepted here is a file we host for free.
         */
        const val AVATAR_MAX_BYTES = 2L * 1024 * 1024
        const val AVATAR_MAX_DIMENSION = 2048

        /**
         * No WebP: this JVM ships no reader for it, so [ImageSniffer.dimensions]
         * and `ImageIO.read` both refuse a perfectly good WebP and the caller is
         * told their picture is unreadable. Accepting a format we cannot verify
         * is the shape of the bug this whole guard exists to close; adding a
         * third-party codec to parse untrusted uploads is its own decision, and
         * not one to make inside a hardening change.
         */
        val AVATAR_CONTENT_TYPES = setOf("image/png", "image/jpeg")

        /** What [availableNickname] appends to a taken stem. */
        const val NICKNAME_SUFFIX_LENGTH = 4

        /** A nickname may have 16 characters (`UserCreateDto`); a derived one leaves room for the suffix. */
        const val DERIVED_NICKNAME_MAX = 16 - NICKNAME_SUFFIX_LENGTH

        /** The shortest nickname `UserCreateDto` accepts. */
        const val NICKNAME_MIN_LENGTH = 2

        /** Where a Google sign-up without a usable name starts. */
        const val NICKNAME_PLACEHOLDER = "player"

        val WHITESPACE = Regex("\\s+")
    }
}
