package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.shared.persistence.AbstractEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Enumerated
import jakarta.persistence.EnumType
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.util.*


/**
 * One row per network tracking how far the deposit monitor has scanned. Without
 * it we would either rescan the whole chain on every restart or lose events
 * during downtime.
 *
 * [lastProcessedBlock] is the resume point; [latestKnownBlock] is the chain head
 * seen at the last tick, so the sync-lag health check reads `latest − last` from
 * the DB rather than making an RPC call on the probe path. On first run both are
 * initialised to the current head — history before the app started is never
 * back-processed (a migration would use a separate one-off backfill).
 */
@Entity
@Table(
    name = "crypto_sync_state",
    uniqueConstraints = [
        UniqueConstraint(name = "uq_crypto_sync_state_network", columnNames = ["network"]),
    ],
)
class CryptoSyncState(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    val network: CryptoNetwork,

    @Column(name = "last_processed_block", nullable = false)
    val lastProcessedBlock: Long,

    @Column(name = "latest_known_block", nullable = false)
    val latestKnownBlock: Long,
) : AbstractEntity()

fun CryptoSyncState.copy(
    lastProcessedBlock: Long = this.lastProcessedBlock,
    latestKnownBlock: Long = this.latestKnownBlock,
    createdAt: Date? = this.createdAt,
    updatedAt: Date? = this.updatedAt,
): CryptoSyncState = CryptoSyncState(
    id = this.id,
    network = this.network,
    lastProcessedBlock = lastProcessedBlock,
    latestKnownBlock = latestKnownBlock,
).apply {
    this.createdAt = createdAt
    this.updatedAt = updatedAt
}
