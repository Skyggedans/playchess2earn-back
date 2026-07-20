package com.playchess2earn.chess.referral

import kotlin.random.Random


/**
 * Turns a nickname into an invite code people can read down a phone line.
 *
 * The alphabet drops 0/O and 1/I: a code exists to be spoken, hand-typed and
 * printed on a QR, and those pairs are where that goes wrong.
 *
 * Uppercasing and stripping punctuation collapses the nickname space — `winged004`
 * gives `WINGED004`, but `pawn_stars99` and `pawnstars99` both give
 * `PAWNSTARS99` — so collisions are ordinary, not exceptional. [withSuffix]
 * resolves them; the `UNIQUE (code)` constraint is what actually arbitrates.
 */
object ReferralCodeGenerator {
    /** No 0/O or 1/I — see the class doc. */
    private const val ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"

    private const val MAX_LENGTH = 16
    private const val SUFFIX_LENGTH = 2

    /**
     * The preferred code for [nickname]: recognisably theirs where the nickname
     * allows it, random padding where it does not (a nickname of two characters,
     * or one written in a script with no A–Z at all, both land here).
     */
    fun derive(nickname: String, minLength: Int, random: Random = Random.Default): String {
        // Keep A-Z0-9 verbatim so the code still reads as the nickname —
        // `winged004` keeps its zeroes. The reduced alphabet governs only the
        // characters we invent, where there is no nickname to be faithful to.
        val base = nickname
            .uppercase()
            .filter { it in 'A'..'Z' || it in '0'..'9' }
            .take(MAX_LENGTH)

        if (base.length >= minLength) {
            return base
        }

        return base + randomChars(minLength - base.length, random)
    }

    /**
     * A distinct variant of [base] for when the preferred code is taken. Keeps
     * the readable stem so the code still looks like its owner's.
     */
    fun withSuffix(base: String, random: Random = Random.Default): String =
        base.take(MAX_LENGTH - SUFFIX_LENGTH) + randomChars(SUFFIX_LENGTH, random)

    private fun randomChars(count: Int, random: Random): String =
        (1..count).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
}
