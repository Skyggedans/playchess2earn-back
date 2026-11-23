package com.playchess2earn.chess.responsible

import com.playchess2earn.chess.shared.responsible.ResponsibleBreakSnapshot
import com.playchess2earn.chess.shared.responsible.ResponsibleDepositHeadroom
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.shared.responsible.ResponsibleRefusal
import org.springframework.stereotype.Component
import java.math.BigDecimal

/**
 * Answers [ResponsiblePlayPort] for the modules that take money.
 *
 * Thin on purpose — the deciding lives in [ResponsibleEnforcementService]. Same
 * split as `AccountLockAdapter` over `AccountLockService`.
 */
@Component
class ResponsiblePlayAdapter(
    private val responsibleEnforcementService: ResponsibleEnforcementService,
    private val responsibleBreakService: ResponsibleBreakService,
) : ResponsiblePlayPort {
    override fun stakeRefusal(userId: Long, betUsd: BigDecimal): ResponsibleRefusal? =
        responsibleEnforcementService.stakeRefusal(userId, betUsd)

    override fun depositRefusal(
        userId: Long,
        amountUsd: BigDecimal,
        alreadyPromisedUsd: BigDecimal,
    ): ResponsibleRefusal? =
        responsibleEnforcementService.depositRefusal(userId, amountUsd, alreadyPromisedUsd)

    override fun purchaseRefusal(userId: Long): ResponsibleRefusal? = responsibleEnforcementService.purchaseRefusal(userId)

    override fun breakFor(userId: Long): ResponsibleBreakSnapshot? =
        responsibleBreakService.activeBreak(userId)?.let {
            ResponsibleBreakSnapshot(
                kind = it.kind,
                startedAt = it.startedAt,
                endsAt = it.endsAt,
                reopenEffectiveAt = it.reopenEffectiveAt,
            )
        }

    override fun bindingDepositHeadroom(userId: Long): ResponsibleDepositHeadroom? =
        responsibleEnforcementService
            .depositHeadroom(userId)
            .minByOrNull { it.remainingUsd }
            ?.let {
                ResponsibleDepositHeadroom(
                    period = it.field.period!!.name,
                    capUsd = it.capUsd,
                    usedUsd = it.usedUsd,
                    remainingUsd = it.remainingUsd,
                    resetsAt = it.resetsAt,
                    setAt = it.setAt,
                )
            }
}
