package com.playchess2earn.chess.service

import com.playchess2earn.chess.enums.CryptoNetwork

/**
 * Стратегия генерации адреса для конкретной блокчейн-сети.
 *
 * Реализации (по одной на сеть) находятся в `service/impl/`:
 *   - `CryptoEthAddressGeneratorImpl` — Ethereum (используется и для всех EVM-совместимых)
 *   - `CryptoTrxAddressGeneratorImpl` — Tron
 *
 * [CryptoAddressService] держит карту `network -> generator` и делегирует.
 * Чтобы добавить новую сеть, достаточно создать новый `@Component` реализующий этот интерфейс.
 */
interface CryptoAddressGenerator {
    /** Сеть, которую обслуживает этот генератор. */
    val network: CryptoNetwork

    /**
     * Возвращает депозитный адрес и путь деривации для пользователя с указанным [index].
     *
     * @return [GeneratedAddress] — адрес в нативном формате сети + полный BIP44 путь
     */
    fun generate(index: Long): GeneratedAddress
}

/** Результат генерации: адрес для хранения + путь, использованный для деривации (для аудита). */
data class GeneratedAddress(
    val address: String,
    val derivationPath: String,
)
