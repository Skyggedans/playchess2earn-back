package com.playchess2earn.chess.kickstarter

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.text.Normalizer

/**
 * Turns a nickname into the stem of a referral tag: lowercase ASCII letters and
 * digits joined by single hyphens, accents folded (`Ünïcode` → `unicode`),
 * everything else dropped. A nickname with nothing left — a non-Latin script,
 * punctuation only — becomes `creator`, which the numbering then makes unique.
 */
object RefTagSlug {
    const val MAX_BASE_LENGTH = 40

    private const val FALLBACK = "creator"

    fun of(nickname: String): String {
        val ascii =
            Normalizer
                .normalize(nickname, Normalizer.Form.NFD)
                .replace(Regex("\\p{M}+"), "")
                .lowercase()

        val slug =
            ascii
                .replace(Regex("[^a-z0-9]+"), "-")
                .trim('-')
                .take(MAX_BASE_LENGTH)
                .trimEnd('-')

        return slug.ifEmpty { FALLBACK }
    }
}

/**
 * Hands out an influencer's tags (EG-874): the base tag and one per platform,
 * as one family that shares a number. If any member of `chessqueen`'s family is
 * taken, the whole family moves to `chessqueen-2`, `chessqueen-2-yt`, … so a
 * creator's tags always read as one set.
 *
 * The `UNIQUE (tag)` constraint is the final word on a race between two
 * approvals of the same nickname; this picks a family that is free when read.
 */
@Service
class RefTagService(
    private val tags: KickstarterRefTagRepository,
) {
    @Transactional
    fun issue(
        influencerId: Long,
        nickname: String,
        platforms: List<RefTagPlatform>,
    ): List<KickstarterRefTag> {
        val stem = RefTagSlug.of(nickname)
        val base = generateSequence(1) { it + 1 }.map { stemFor(stem, it) }.first { isFree(it, platforms) }

        val family =
            listOf(KickstarterRefTag(tag = base, influencerId = influencerId)) +
                platforms.distinct().map { KickstarterRefTag(tag = "$base-${it.suffix}", influencerId = influencerId, platform = it) }

        return family.map { tags.save(it) }
    }

    /** One tag for an account's Share button, from its nickname, numbered like a creator's. */
    @Transactional
    fun issueForUser(
        userId: Long,
        nickname: String,
    ): KickstarterRefTag {
        val stem = RefTagSlug.of(nickname)
        val tag = generateSequence(1) { it + 1 }.map { stemFor(stem, it) }.first { isFree(it, emptyList()) }

        return tags.save(KickstarterRefTag(tag = tag, userId = userId))
    }

    private fun stemFor(
        stem: String,
        number: Int,
    ): String = if (number == 1) stem else "$stem-$number"

    private fun isFree(
        base: String,
        platforms: List<RefTagPlatform>,
    ): Boolean =
        base !in RESERVED &&
            !tags.existsByTag(base) &&
            platforms.none { tags.existsByTag("$base-${it.suffix}") }

    companion object {
        /** Tags the site keeps for itself; `site` marks our own outgoing links. */
        val RESERVED = setOf("site", "admin", "kickstarter", "playinchess", "r")
    }
}
