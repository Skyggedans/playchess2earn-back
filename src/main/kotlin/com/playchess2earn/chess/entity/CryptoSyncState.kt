package com.playchess2earn.chess.entity

import com.playchess2earn.chess.enums.CryptoNetwork
import jakarta.persistence.*
import java.util.Date

/**
 * Точка восстановления для мониторов блокчейна.
 *
 * На каждую сеть — одна строка с номером последнего обработанного блока. При старте
 * монитор подхватывает её и опрашивает блоки `(lastProcessedBlock, currentBlock]`,
 * после чего обновляет значение. Это даёт:
 *   - **At-least-once** обработку (краши/рестарты не теряют события).
 *   - **Точное возобновление** — не сканим весь блокчейн каждый раз.
 *   - **Аудит** — видим, как далеко мы отстаём по `lastSyncedAt`.
 */
@Entity
@Table(
    name = "crypto_sync_state",
    uniqueConstraints = [UniqueConstraint(name = "uk_crypto_sync_state_network", columnNames = ["network"])],
)
class CryptoSyncState(
    @Id
    @GeneratedValue(strategy = GenerationType.AUTO)
    val id: Long? = null,

    @Column(name = "network", nullable = false)
    @Enumerated(EnumType.STRING)
    val network: CryptoNetwork,

    /** Номер последнего полностью обработанного блока. Включительно (этот блок уже обработан). */
    @Column(name = "last_processed_block", nullable = false)
    var lastProcessedBlock: Long,

    /** Когда монитор последний раз успешно завершил цикл. NULL если ни разу не отрабатывал. */
    @Column(name = "last_synced_at")
    var lastSyncedAt: Date? = null,
) : AbstractEntity()
