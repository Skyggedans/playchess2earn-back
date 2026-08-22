package com.playchess2earn.chess.sponsor

import kotlin.random.Random

/**
 * Turns a brand name into the `/sponsor/{slug}` path segment.
 *
 * A deliberate copy of [ReferralCodeGenerator][com.playchess2earn.chess.referral.ReferralCodeGenerator]'s
 * doctrine rather than an import of it: that generator answers a different
 * question (a code to be read down a phone line, so no 0/O or 1/I) and the two
 * would drift into a shared abstraction serving neither. What is copied is the
 * shape — derive a readable stem, collide often, resolve with a suffix, and let
 * the UNIQUE constraint arbitrate.
 *
 * Lowercasing and collapsing punctuation makes collisions ordinary rather than
 * exceptional: `Nordwing Aviation AB` and `nordwing-aviation-ab` both give
 * `nordwing-aviation-ab`.
 */
object SponsorSlugGenerator {
    private const val MAX_LENGTH = 48
    private const val MIN_LENGTH = 3
    private const val SUFFIX_ALPHABET = "23456789abcdefghjkmnpqrstuvwxyz"
    private const val SUFFIX_LENGTH = 4

    /** The preferred slug for [name], or a random one when the name has no ASCII to keep. */
    fun derive(name: String, random: Random = Random.Default): String {
        val base = name
            .lowercase()
            .map { if (it in 'a'..'z' || it in '0'..'9') it else '-' }
            .joinToString("")
            .split('-')
            .filter { it.isNotEmpty() }
            .joinToString("-")
            .take(MAX_LENGTH)
            .trim('-')

        // A name written entirely in a script with no a-z at all lands here, and
        // so does a two-character one. Both need a slug regardless.
        return if (base.length >= MIN_LENGTH) base else randomChars(SUFFIX_LENGTH, random)
    }

    /** A distinct variant of [base] for when the preferred slug is taken. */
    fun withSuffix(base: String, random: Random = Random.Default): String =
        base.take(MAX_LENGTH - SUFFIX_LENGTH - 1).trim('-') + "-" + randomChars(SUFFIX_LENGTH, random)

    private fun randomChars(count: Int, random: Random): String =
        (1..count).map { SUFFIX_ALPHABET[random.nextInt(SUFFIX_ALPHABET.length)] }.joinToString("")
}
