package com.playchess2earn.chess.walletauth

import org.springframework.data.jpa.repository.JpaRepository


interface UserWalletRepository : JpaRepository<UserWallet, Long> {
    /** [address] must already be lowercased; see [UserWallet.address]. */
    fun findByAddress(address: String): UserWallet?

    fun findAllByUserId(userId: Long): List<UserWallet>
}
