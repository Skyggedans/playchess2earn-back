package com.playchess2earn.chess.shared.util

/**
 * Turns the name a browser sent into one that is safe to store and show back.
 *
 * Any folder part is dropped (a client may send `C:\Users\john\passport.jpg` or
 * `../../x.jpg`), control characters are removed, and the rest is trimmed and
 * capped at [maxLength]. A name that ends up empty is none at all.
 *
 * Format characters go too: `photo`, a right-to-left override (U+202E) and
 * `gpj.exe` read as `photoexe.jpg` on the page, and the zero-width ones hide
 * inside a name that looks like another. The cap counts characters, not
 * UTF-16 units, so it never leaves half of one at the end.
 *
 * Shared, like [ImageSniffer], because two modules take files from strangers
 * (KYC documents, appeal attachments) and a second copy of a sanitiser is the
 * one nobody remembers to fix.
 */
fun sanitiseUploadFileName(
    raw: String?,
    maxLength: Int,
): String? =
    raw
        ?.substringAfterLast('/')
        ?.substringAfterLast('\\')
        ?.withoutInvisibles()
        ?.trim()
        ?.takeCodePoints(maxLength)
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
