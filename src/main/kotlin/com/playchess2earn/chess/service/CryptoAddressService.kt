package com.playchess2earn.chess.service

import com.playchess2earn.chess.entity.CryptoAddress
import com.playchess2earn.chess.entity.User
import com.playchess2earn.chess.enums.CryptoNetwork

/**
 * Фасад над крипто-адресами пользователей.
 *
 * Точка входа для:
 *   - REST-контроллера (`CryptoWalletController`) — выдача адреса при пополнении.
 *   - Мониторов депозитов — обратный поиск пользователя по адресу.
 *
 * Скрывает детали HD-деривации: дальше по коду никто не знает про BIP44 / mnemonic.
 *
 * Реализация: [com.playchess2earn.chess.service.impl.CryptoAddressServiceImpl]
 */
interface CryptoAddressService {

    /**
     * Возвращает депозитный адрес пользователя для указанной сети. Если ещё не создан —
     * деривирует, сохраняет в БД и возвращает.
     *
     * Идемпотентно: повторный вызов вернёт тот же адрес.
     */
    fun getOrCreate(user: User, network: CryptoNetwork): CryptoAddress

    /** Все адреса пользователя (по всем сетям). */
    fun getUserAddresses(user: User): List<CryptoAddress>

    /**
     * Обратный поиск: к какому пользователю принадлежит входящий адрес?
     * Используется мониторами депозитов при обнаружении Transfer-события.
     */
    fun findByAddress(network: CryptoNetwork, address: String): CryptoAddress?
}
