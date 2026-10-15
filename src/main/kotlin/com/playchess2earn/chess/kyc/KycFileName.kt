package com.playchess2earn.chess.kyc

/** The longest photo name kept, in characters; a name is a label for the owner, not a payload. */
const val MAX_KYC_FILE_NAME_LENGTH = 120

/**
 * Turns the name a browser sent into one that is safe to store and show back.
 *
 * Any folder part is dropped (a client may send `C:\Users\john\passport.jpg` or
 * `../../x.jpg`), control characters are removed, and the rest is trimmed and
 * capped. A name that ends up empty is none at all.
 *
 * Format characters go too: `photo`, a right-to-left override (U+202E) and
 * `gpj.exe` read as `photoexe.jpg` on the page, and the zero-width ones hide
 * inside a name that looks like another. The cap counts characters, not
 * UTF-16 units, so it never leaves half of one at the end.
 */
fun sanitiseKycFileName(raw: String?): String? =
    raw
        ?.substringAfterLast('/')
        ?.substringAfterLast('\\')
        ?.withoutInvisibles()
        ?.trim()
        ?.takeCodePoints(MAX_KYC_FILE_NAME_LENGTH)
        ?.trim()
        ?.ifEmpty { null }

private fun String.withoutInvisibles(): String =
    buildString {
        this@withoutInvisibles.codePoints().forEach {
            if (!Character.isISOControl(it) && Character.getType(it) != Character.FORMAT.toInt()) appendCodePoint(it)
        }
    }

private fun String.takeCodePoints(count: Int): String =
    if (codePointCount(0, length) <= count) this else substring(0, offsetByCodePoints(0, count))
