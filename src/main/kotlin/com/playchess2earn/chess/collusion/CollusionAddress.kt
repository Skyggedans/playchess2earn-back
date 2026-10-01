package com.playchess2earn.chess.collusion

import com.playchess2earn.chess.crypto.CryptoNetwork
import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant

enum class CollusionAddressKind { DEPOSIT_FROM, WITHDRAWAL_TO }

/**
 * An address the graph has an opinion about, and why.
 *
 * Exists because a bare degree threshold answers "should these two be linked?"
 * and nothing else. This table buys three things a threshold cannot:
 *
 * 1. **The suppression is auditable.** "Why were these two accounts *not*
 *    linked?" has an answer on disk.
 * 2. **Degree is lifetime while links are emitted per window.** An address that
 *    funded three accounts in January and forty by June has to retroactively
 *    invalidate the January link, and that needs somewhere to notice.
 * 3. **A human can override it either way** — force-link two wallets known to be
 *    one person's, or permanently suppress a small payment processor.
 */
@Entity
@Table(
    name = "collusion_addresses",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_collusion_addresses", columnNames = ["network", "kind", "address"]),
    ],
)
class CollusionAddress(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val network: CryptoNetwork,
    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val kind: CollusionAddressKind,
    /** Normalised — see `CryptoAddressNormalizer`; raw forms are not comparable. */
    @Column(nullable = false)
    val address: String,
    /** Distinct accounts that have ever used it. Lifetime, not windowed. */
    @Column(nullable = false)
    var degree: Int = 0,
    @Column(nullable = false)
    var suppressed: Boolean = false,
    /** Set when a human overrode the automatic call, and why — free text, so `text` (EG-500). */
    @Column(columnDefinition = "text")
    var note: String? = null,
    @Column(name = "first_seen_at")
    var firstSeenAt: Instant? = null,
    @Column(name = "last_seen_at")
    var lastSeenAt: Instant? = null,
) : AbstractEntity()

interface CollusionAddressRepository : JpaRepository<CollusionAddress, Long> {
    fun findByNetworkAndKindAndAddress(
        network: CryptoNetwork,
        kind: CollusionAddressKind,
        address: String,
    ): CollusionAddress?

    fun findAllBySuppressedTrue(): List<CollusionAddress>
}
