package com.playchess2earn.chess.service.impl

import com.playchess2earn.chess.enums.CryptoNetwork
import com.playchess2earn.chess.props.CryptoProperties
import com.playchess2earn.chess.service.CryptoMasterSeedService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.web3j.crypto.Bip32ECKeyPair
import org.web3j.crypto.MnemonicUtils

/**
 * Реализация мастер-сервиса.
 *
 * На старте бина:
 *   1. Берёт BIP39 mnemonic из [CryptoProperties] (по ENV / KMS в проде).
 *   2. Валидирует фразу (правильное число слов, корректная контрольная сумма).
 *   3. Генерирует 64-байтный seed (BIP39: PBKDF2 от mnemonic + passphrase).
 *   4. Из seed получает master `Bip32ECKeyPair`, который держит в памяти.
 *
 * Мастер-ключ держится в private field — не утечёт через интерфейс. Сам mnemonic
 * остаётся в [CryptoProperties], это известный компромисс (см. TODO про KMS).
 *
 * Деривация дочернего ключа — детерминированная функция (mnemonic, network, index),
 * поэтому метод [deriveKey] потокобезопасен без синхронизации.
 */
@Service
class CryptoMasterSeedServiceImpl(
    private val cryptoProperties: CryptoProperties,
) : CryptoMasterSeedService {

    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Master HD-ключ. Инициализируется в init-блоке: если mnemonic невалиден —
     * приложение упадёт на старте, что лучше, чем сломаться при первом депозите.
     */
    private val masterKey: Bip32ECKeyPair

    init {
        val mnemonic = cryptoProperties.masterMnemonic.trim()
        require(MnemonicUtils.validateMnemonic(mnemonic)) {
            "Invalid BIP39 mnemonic in property crypto.master-mnemonic"
        }
        val wordCount = mnemonic.split(Regex("\\s+")).size
        require(wordCount in VALID_WORD_COUNTS) {
            "BIP39 mnemonic must have ${VALID_WORD_COUNTS.joinToString("/")} words, got $wordCount"
        }
        val seed = MnemonicUtils.generateSeed(mnemonic, cryptoProperties.mnemonicPassphrase)
        masterKey = Bip32ECKeyPair.generateKeyPair(seed)
        log.info("HD master key initialized from BIP39 mnemonic ({} words)", wordCount)
    }

    /**
     * Стандартный BIP44 путь: `m / 44' / coin_type' / 0' / 0 / index`.
     *
     * Первые 3 уровня — hardened (бит 0x80000000 set), последние 2 — нет.
     * Hardened-уровень требует приватный ключ родителя; non-hardened позволяет
     * деривировать чисто из публичного ключа.
     */
    override fun deriveKey(network: CryptoNetwork, index: Long): Bip32ECKeyPair {
        require(index in 0 until BIP32_NON_HARDENED_MAX) {
            "Derivation index $index out of BIP32 non-hardened range [0, $BIP32_NON_HARDENED_MAX)"
        }
        val path = intArrayOf(
            44 or Bip32ECKeyPair.HARDENED_BIT,
            network.bip44CoinType or Bip32ECKeyPair.HARDENED_BIT,
            0 or Bip32ECKeyPair.HARDENED_BIT,
            0,
            index.toInt(),
        )
        return Bip32ECKeyPair.deriveKeyPair(masterKey, path)
    }

    private companion object {
        val VALID_WORD_COUNTS = setOf(12, 15, 18, 21, 24)
        const val BIP32_NON_HARDENED_MAX = 1L shl 31  // 2^31
    }
}
