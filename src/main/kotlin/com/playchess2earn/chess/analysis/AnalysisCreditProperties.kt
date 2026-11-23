package com.playchess2earn.chess.analysis

import org.springframework.boot.context.properties.ConfigurationProperties
import java.math.BigDecimal

/**
 * What the paid AI game analysis costs and buys (EG-807).
 *
 * A credit unlocks one finished round for one player: its recap and
 * [questionsPerCredit] coach questions about it. Every further credit spent
 * on the same round adds [questionsPerCredit] more. Credits are bought in
 * [packs], paid from the wallet's USD balance, and every account starts with
 * [welcomeCredits].
 *
 * The packs are served to the client from here, so a price is changed in the
 * configuration and nowhere else.
 */
@ConfigurationProperties(prefix = "analysis-credits")
data class AnalysisCreditProperties(
    val welcomeCredits: Int = 1,
    val questionsPerCredit: Int = 10,
    val packs: List<AnalysisCreditPack> = DEFAULT_PACKS,
) {
    fun pack(id: String): AnalysisCreditPack? = packs.firstOrNull { it.id == id }

    companion object {
        val DEFAULT_PACKS: List<AnalysisCreditPack> =
            listOf(
                AnalysisCreditPack(id = "credits-10", credits = 10, priceUsd = BigDecimal("1.00")),
                AnalysisCreditPack(id = "credits-50", credits = 50, priceUsd = BigDecimal("4.00")),
                AnalysisCreditPack(id = "credits-200", credits = 200, priceUsd = BigDecimal("12.00")),
            )
    }
}

/** One pack on sale: [credits] for [priceUsd] off the wallet, in whole cents. */
data class AnalysisCreditPack(
    val id: String,
    val credits: Int,
    val priceUsd: BigDecimal,
)
