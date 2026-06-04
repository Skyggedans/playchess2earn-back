package com.playchess2earn.chess.schedulers

import com.playchess2earn.chess.service.impl.CryptoEthDepositMonitorImpl
import com.playchess2earn.chess.service.impl.CryptoTrxDepositMonitorImpl
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Периодический запуск мониторов депозитов.
 *
 * Каждая сеть опрашивается со своим интервалом из конфига:
 *   - `crypto.networks.eth.poll-interval-seconds` — типично 30s.
 *   - `crypto.networks.trx.poll-interval-seconds` — типично 15s (Tron быстрее по блокам).
 *
 * `fixedDelay` (не `fixedRate`) — следующий запуск стартует через N мс ПОСЛЕ завершения
 * предыдущего. Это исключает overlap, если RPC-нода тормозит и tick выполняется дольше интервала.
 *
 * SpEL `#{... * 1000}` конвертирует секунды из конфига в миллисекунды для аннотации.
 *
 * Каждый монитор сам ловит свои исключения внутри [tick] — гарантия, что один сбой не
 * остановит scheduler. Здесь дополнительная защита не нужна.
 */
@Component
class CryptoDepositMonitorScheduler(
    private val ethMonitor: CryptoEthDepositMonitorImpl,
    private val trxMonitor: CryptoTrxDepositMonitorImpl,
) {

    @Scheduled(fixedDelayString = "#{\${crypto.networks.eth.poll-interval-seconds:30} * 1000}")
    fun pollEthereum() {
        ethMonitor.tick()
    }

    @Scheduled(fixedDelayString = "#{\${crypto.networks.trx.poll-interval-seconds:15} * 1000}")
    fun pollTron() {
        trxMonitor.tick()
    }
}
