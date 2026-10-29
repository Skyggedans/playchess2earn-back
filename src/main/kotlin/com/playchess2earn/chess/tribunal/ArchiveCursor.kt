package com.playchess2earn.chess.tribunal

import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Where a page of the verdict archive left off: the last case's resolution
 * instant and its id.
 *
 * Both, because two cases can be resolved in the same instant — on the same
 * sweep, in practice — and an ordering on the time alone cannot say which of
 * them a page already served.
 *
 * Microseconds rather than milliseconds, for the reason the ledger's cursor
 * carries them (EG-633): a row's own stamp is milliseconds for display, and a
 * cursor rounded to it lands just before the row it names.
 */
data class ArchiveCursor(val resolvedAt: Instant, val id: Long) {
    fun encode(): String = "${ChronoUnit.MICROS.between(Instant.EPOCH, resolvedAt)}:$id"

    companion object {
        /** Reads back [encode], or null when [token] is not one. */
        fun decode(token: String): ArchiveCursor? {
            val micros = token.substringBefore(':', "").toLongOrNull() ?: return null
            val id = token.substringAfter(':', "").toLongOrNull() ?: return null

            return ArchiveCursor(Instant.EPOCH.plus(micros, ChronoUnit.MICROS), id)
        }
    }
}
