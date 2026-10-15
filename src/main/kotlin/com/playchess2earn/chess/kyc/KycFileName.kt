package com.playchess2earn.chess.kyc

/** The longest photo name kept; a name is a label for the owner, not a payload. */
const val MAX_KYC_FILE_NAME_LENGTH = 120

/**
 * Turns the name a browser sent into one that is safe to store and show back.
 *
 * Any folder part is dropped (a client may send `C:\Users\john\passport.jpg` or
 * `../../x.jpg`), control characters are removed, and the rest is trimmed and
 * capped. A name that ends up empty is none at all.
 */
fun sanitiseKycFileName(raw: String?): String? =
    raw
        ?.substringAfterLast('/')
        ?.substringAfterLast('\\')
        ?.filterNot { it.isISOControl() }
        ?.trim()
        ?.take(MAX_KYC_FILE_NAME_LENGTH)
        ?.trim()
        ?.ifEmpty { null }
