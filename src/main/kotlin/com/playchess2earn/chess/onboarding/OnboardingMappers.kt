package com.playchess2earn.chess.onboarding

import com.playchess2earn.chess.onboarding.dto.LinkedAccountDto

/** The stored snapshot as an [ExternalRatings], for seed computation. */
fun LinkedChessAccount.toExternalRatings(): ExternalRatings =
    ExternalRatings(
        bullet = ratingBullet?.let { SpeedRating(it, gamesBullet ?: 0) },
        blitz = ratingBlitz?.let { SpeedRating(it, gamesBlitz ?: 0) },
        rapid = ratingRapid?.let { SpeedRating(it, gamesRapid ?: 0) },
        classical = ratingClassical?.let { SpeedRating(it, gamesClassical ?: 0) },
    )

/** Entity -> client DTO, computing the seed preview from the frozen snapshot. */
fun LinkedChessAccount.toDto(): LinkedAccountDto {
    val seed = RatingSeedConverter.fromExternal(platform, toExternalRatings())

    return LinkedAccountDto(
        platform = platform.name,
        username = externalUsername,
        verified = status == LinkStatus.VERIFIED,
        bullet = ratingBullet,
        blitz = ratingBlitz,
        rapid = ratingRapid,
        classical = ratingClassical,
        seedPreview = seed?.primary,
        seedSpeed = seed?.primarySpeed?.name,
    )
}
