package com.playchess2earn.chess.reputation


/**
 * Who decided a reputation change. `AUTO` — an automatic detector (e.g. a
 * rage-quit). `TRIBUNAL` — a confirmed verdict from the (future) Tribunal.
 * `SYSTEM` — a platform action (correction, decay, appeal refund).
 */
enum class ReputationSource { AUTO, TRIBUNAL, SYSTEM }
