package com.playchess2earn.chess.service

import com.playchess2earn.chess.enums.CryptoNetwork
import org.web3j.crypto.Bip32ECKeyPair

/**
 * Сердце кошелька: владеет master HD-ключом и деривирует дочерние ключи по BIP44.
 *
 * Доступ к мастер-ключу не предоставляется наружу — только производные ключи. Это
 * минимизирует поверхность атаки: ни один другой сервис не может случайно
 * залогировать мастер или скомпрометировать всю иерархию.
 *
 * Путь деривации: `m/44'/{network.bip44CoinType}'/0'/0/{index}` (стандарт BIP44).
 *
 * Реализация: [com.playchess2earn.chess.service.impl.CryptoMasterSeedServiceImpl]
 */
interface CryptoMasterSeedService {
    /**
     * Возвращает производный ключ для пользователя в конкретной сети.
     *
     * @param network сеть (определяет coin_type в BIP44 пути)
     * @param index   индекс пользователя (используем User.id; диапазон 0..2^31-1)
     * @return [Bip32ECKeyPair] — содержит и приватный ключ (для подписи), и публичный (для адреса)
     */
    fun deriveKey(network: CryptoNetwork, index: Long): Bip32ECKeyPair
}
