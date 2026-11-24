package com.playchess2earn.chess.promotion

import com.playchess2earn.chess.shared.exception.ApiErrorCode
import com.playchess2earn.chess.shared.exception.ApiException
import com.playchess2earn.chess.shared.exception.CodedApiException
import com.playchess2earn.chess.shared.geo.CountryResolver
import com.playchess2earn.chess.shared.geo.GeoGuard
import com.playchess2earn.chess.shared.responsible.ResponsibleBreakKind
import com.playchess2earn.chess.shared.responsible.ResponsiblePlayPort
import com.playchess2earn.chess.shared.util.ClientIpUtil
import com.playchess2earn.chess.user.AccountLockProvider
import com.playchess2earn.chess.user.User
import com.playchess2earn.chess.user.isService
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes

/**
 * Who may take part in a promotion at all (EG-815): the refusals every start
 * and every step answers before anything is locked or drawn.
 *
 * A prize is money, so the gates are the real-money ones: an account lock
 * (423), a responsible-play timeout or self-exclusion (423, the same codes a
 * stake is refused with), the platform's region rule ([GeoGuard], 403
 * `GEO_BLOCKED` / `GEO_FREE_PLAY_ONLY`) and then the campaign's own country
 * lists (403 [ApiErrorCode.PROMO_REGION_EXCLUDED]). Service accounts never
 * take part.
 */
@Component
class PromotionGate(
    private val accountLockProvider: AccountLockProvider,
    private val responsiblePlayPort: ResponsiblePlayPort,
    private val geoGuard: GeoGuard,
    private val countryResolver: CountryResolver,
) {
    fun requireMayTakePart(
        user: User,
        campaign: PromotionCampaign,
    ) {
        val userId = user.id ?: throw ApiException(HttpStatus.FORBIDDEN, "Sign in to take part")

        if (user.isService) throw ApiException(HttpStatus.FORBIDDEN, "Service accounts do not take part in promotions")

        if (accountLockProvider.lockFor(userId) != null) throw ApiException(HttpStatus.LOCKED, "Your account is locked")

        responsiblePlayPort.breakFor(userId)?.let { standing ->
            throw when (standing.kind) {
                ResponsibleBreakKind.TIMEOUT -> {
                    CodedApiException(HttpStatus.LOCKED, ApiErrorCode.RG_TIMEOUT_ACTIVE, "Promotions are paused until your timeout ends")
                }

                ResponsibleBreakKind.SELF_EXCLUSION -> {
                    CodedApiException(HttpStatus.LOCKED, ApiErrorCode.RG_SELF_EXCLUDED, "The money side of this account is closed")
                }
            }
        }

        geoGuard.requireRealMoneyAllowed()

        requireCampaignCountry(campaign)
    }

    /**
     * The campaign's own lists, read only when it has one. Off-request there is
     * no country to read and the check passes, as [GeoGuard]'s does. A country
     * that cannot be resolved is refused by a campaign that lists any: the
     * lists exist because somebody wrote a jurisdiction down.
     */
    private fun requireCampaignCountry(campaign: PromotionCampaign) {
        val allowed = campaign.allowedCountrySet
        val blocked = campaign.blockedCountrySet

        if (allowed.isEmpty() && blocked.isEmpty()) return

        val request = (RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes)?.request ?: return
        val country = countryResolver.countryOf(ClientIpUtil.resolve(request))?.uppercase()

        val refused = country == null || country in blocked || (allowed.isNotEmpty() && country !in allowed)

        if (refused) {
            throw CodedApiException(HttpStatus.FORBIDDEN, ApiErrorCode.PROMO_REGION_EXCLUDED, "This promotion is not offered in your region")
        }
    }
}
