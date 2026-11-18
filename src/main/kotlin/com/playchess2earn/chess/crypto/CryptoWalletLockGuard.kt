package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.User
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component

/**
 * What an account lock leaves of the wallet (EG-782).
 *
 * A FREEZE keeps the money's way out: wallet history and a withdrawal of what
 * is left. A BAN closes both. Money IN is refused under either, as play is —
 * a locked account has nothing to deposit for.
 *
 * Read through the `user` module's [AccountLockProvider], so `crypto` needs no
 * edge to `reputation`, where the lock row lives.
 */
@Component
class CryptoWalletLockGuard(
    private val accountLockProvider: AccountLockProvider,
) {
    /** Whether [user] may read their wallet history and withdraw: no lock, or a FREEZE. */
    fun keepsWallet(user: User): Boolean {
        // The String-principal branch of getAuthenticatedUser hands back a
        // transient User with no id; with no persisted account there is no lock.
        val userId = user.id ?: return true

        return accountLockProvider.lockFor(userId)?.kind?.keepsWallet ?: true
    }

    /** Refuses a BANNED [user] their wallet history and withdrawals: 403 `ACCOUNT_BANNED`. */
    fun requireWalletOpen(user: User) {
        if (!keepsWallet(user)) {
            throw CodedApiException(HttpStatus.FORBIDDEN, ApiErrorCode.ACCOUNT_BANNED, "This account is banned")
        }
    }

    /** Refuses a deposit to a [user] under any lock: 423, as the lobby refuses play. */
    fun requireDepositsOpen(user: User) {
        val userId = user.id ?: return

        if (accountLockProvider.lockFor(userId) != null) {
            throw ApiException(HttpStatus.LOCKED, "Your account is locked")
        }
    }
}
