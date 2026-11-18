package com.playchess2earn.chess.user

/**
 * What an account lock leaves the player (EG-782). Both kinds refuse play,
 * deposits, stakes and tournament entry; they differ only in the wallet.
 *
 * Declared beside [AccountLockSnapshot] in `user` because every module that
 * reacts to a lock reads it through that port, and `reputation` — where the
 * lock row lives — already depends on `user`.
 */
enum class AccountLockKind {
    /**
     * An investigation or fair-play review. The player still reads their wallet
     * history and may withdraw what is left: a review must never become a way
     * of keeping somebody's money.
     */
    FREEZE,

    /** Fraud. No wallet history and no withdrawal. Every lock before EG-782 is one. */
    BAN,
    ;

    /** Whether the player may still read their wallet history and withdraw. */
    val keepsWallet: Boolean
        get() = this == FREEZE
}
