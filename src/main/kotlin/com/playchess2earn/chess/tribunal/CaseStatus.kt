package com.playchess2earn.chess.tribunal


/** A case is OPEN while reviewers vote, RESOLVED on a 4-of-5 verdict, or
 *  ESCALATED to staff on a split. */
enum class CaseStatus { OPEN, RESOLVED, ESCALATED }
