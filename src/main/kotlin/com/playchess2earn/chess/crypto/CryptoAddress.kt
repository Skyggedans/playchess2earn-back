package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import com.playchess2earn.chess.user.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Enumerated
import jakarta.persistence.EnumType
import jakarta.persistence.FetchType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.util.*


/**
 * A user's deposit address on one network. An address belongs to a network, not
 * a token: the same ETH address receives both USDT and USDC, hence the
 * (user, network) uniqueness rather than (user, network, token).
 *
 * [derivationIndex] is the user's id (deterministic, unique, within BIP-32
 * range); [derivationPath] is kept verbatim for audit; [isActive] lets an
 * address be retired on rotation without deleting its deposit history.
 */
@Entity
@Table(
    name = "crypto_addresses",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_crypto_addresses_user_network", columnNames = ["user_id", "network"]),
        UniqueConstraint(name = "uq_crypto_addresses_network_address", columnNames = ["network", "address"]),
    ],
)
class CryptoAddress(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", referencedColumnName = "id", nullable = false)
    val user: User,

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val network: CryptoNetwork,

    @Column(nullable = false)
    val address: String,

    @Column(name = "derivation_index", nullable = false)
    val derivationIndex: Long,

    @Column(name = "derivation_path", nullable = false)
    val derivationPath: String,

    @Column(name = "is_active", nullable = false)
    val isActive: Boolean = true,
) : AbstractEntity()

fun CryptoAddress.copy(
    isActive: Boolean = this.isActive,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): CryptoAddress = CryptoAddress(
    id = this.id,
    user = this.user,
    network = this.network,
    address = this.address,
    derivationIndex = this.derivationIndex,
    derivationPath = this.derivationPath,
    isActive = isActive,
).apply {
    this.createdAt = createdAt
    this.updatedAt = updatedAt
}
