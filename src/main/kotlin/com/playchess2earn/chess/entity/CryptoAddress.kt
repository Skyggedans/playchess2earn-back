package com.playchess2earn.chess.entity

import com.playchess2earn.chess.enums.CryptoNetwork
import jakarta.persistence.*

/**
 * Депозитный адрес пользователя в конкретной блокчейн-сети.
 *
 * Один адрес = одна сеть = все токены этой сети (USDT и USDC на одном ETH-адресе).
 * Адрес деривируется из мастер-фразы по пути `m/44'/{coinType}'/0'/0/{derivationIndex}`,
 * приватный ключ нигде не хранится — восстанавливается из mnemonic + index при необходимости.
 *
 * Уникальность:
 *   - (user_id, network) — у пользователя ровно один адрес на сеть;
 *   - (network, address) — адрес уникален в пределах сети (защита от коллизий деривации).
 */
@Entity
@Table(
    name = "crypto_addresses",
    uniqueConstraints = [
        UniqueConstraint(name = "uk_crypto_address_user_network", columnNames = ["user_id", "network"]),
        UniqueConstraint(name = "uk_crypto_address_network_addr", columnNames = ["network", "address"]),
    ],
    indexes = [
        Index(name = "ix_crypto_address_address", columnList = "address"),
    ],
)
class CryptoAddress(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    val user: User,

    @Column(name = "network", nullable = false)
    @Enumerated(EnumType.STRING)
    val network: CryptoNetwork,

    @Column(name = "address", nullable = false, length = 64)
    val address: String,

    @Column(name = "derivation_index", nullable = false)
    val derivationIndex: Long,

    @Column(name = "derivation_path", nullable = false, length = 64)
    val derivationPath: String,

    @Column(name = "is_active", nullable = false)
    var isActive: Boolean = true,
) : AbstractEntity()
