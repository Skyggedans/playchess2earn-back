package com.playchess2earn.chess.tribunal


/** A reviewer's sealed vote. ABSTAIN (conflict of interest) does not count
 *  toward either side of the verdict tally. */
enum class VoteChoice { GUILTY, NOT_GUILTY, ABSTAIN }
