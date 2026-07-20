package com.playchess2earn.chess.tribunal


/**
 * What a GUILTY verdict does to account access, on top of the case type's
 * reputation penalty. Lives in `tribunal` because the Tribunal owns what a
 * verdict costs; `reputation` only ever sees the resulting `until: Date?`.
 *
 * [TEMPORARY] spans `TribunalProperties.temporaryLockDays` from the verdict.
 * [PERMANENT] is liftable only by a successful appeal.
 */
enum class TribunalLockPolicy { NONE, TEMPORARY, PERMANENT }
