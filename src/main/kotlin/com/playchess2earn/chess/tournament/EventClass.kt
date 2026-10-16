package com.playchess2earn.chess.tournament

/**
 * What kind of event a tournament is, as far as a sponsor is concerned
 * (EG-602).
 *
 * Read off [Tournament.eventClass], never stored: it is a function of the
 * `youth` flag and `rated`, so a stored copy could only ever drift from them.
 * In the module's **root** package, `tournament`'s public API, because
 * `sponsor` decides which brands and missions an event may take from it.
 */
enum class EventClass {
    /** Unrated and not for juniors. */
    CASUAL,

    /** Rated, and not for juniors. */
    RATED,

    /**
     * For junior players: only brands carried for all ages may sponsor it, and
     * no money missions. Wins over [RATED] — a rated youth event is a youth
     * event first.
     */
    YOUTH,
}
