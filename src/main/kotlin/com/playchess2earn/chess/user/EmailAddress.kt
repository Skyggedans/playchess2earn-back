package com.playchess2earn.chess.user

/**
 * The form an e-mail address is stored in: trimmed and lower-cased.
 *
 * Every mail server treats the address case-insensitively, and so do the unique
 * index on `lower(email)` (V124) and [UserRepository.findByEmailIgnoringCase].
 * Stored as typed, `Alex@x.com` from the sign-up form and `alex@x.com` from
 * Google were two accounts for one person (EG-427). Rows stored before this are
 * left as they are; the lookup finds them regardless.
 *
 * `lowercase()` is locale-independent, so a Turkish-locale JVM does not turn
 * `I` into a dotless `ı`.
 */
internal fun normalizedEmail(raw: String): String = raw.trim().lowercase()
