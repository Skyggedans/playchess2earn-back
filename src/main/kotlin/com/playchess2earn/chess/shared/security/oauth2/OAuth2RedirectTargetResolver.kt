package com.playchess2earn.chess.shared.security.oauth2

import com.playchess2earn.chess.shared.security.DeviceAuthProperties
import org.springframework.stereotype.Component
import java.util.Base64


/**
 * Turns the OAuth `state` minted by [GoogleOAuthResolver] back into the
 * endpoint the popup must return to. The target is what follows the random
 * part and its [GoogleOAuthResolver.TARGET_SEPARATOR]; a state without one is
 * read whole, as states were before EG-521.
 *
 * One place for both the success and the failure handler, so the two cannot
 * drift: a refusal must go exactly where a success would have gone, and never
 * anywhere a success would not. A dynamic state is the redirect_uri the app
 * asked for, and is honoured only on an origin in `device-auth.allowed-origins`;
 * any other state names a device, falling back to the default one.
 *
 * Null means nowhere safe: an origin outside the allowlist, a state that does
 * not decode, or no default device configured. Callers answer that with a 400
 * on the response rather than by throwing -- they run inside the security
 * filter chain, where anything but an `AuthenticationException` surfaces as a
 * bare 500.
 */
@Component
class OAuth2RedirectTargetResolver(
    private val deviceAuthProps: DeviceAuthProperties,
) {
    fun resolve(state: String?): String? {
        val key = (state ?: "").substringAfter(GoogleOAuthResolver.TARGET_SEPARATOR)

        if (!key.startsWith(GoogleOAuthResolver.DYNAMIC_PREFIX)) {
            return deviceAuthProps.getRedirectUri(key)?.endpoint
        }

        val decoded = runCatching {
            String(Base64.getUrlDecoder().decode(key.removePrefix(GoogleOAuthResolver.DYNAMIC_PREFIX)))
        }.getOrNull() ?: return null

        return decoded.takeIf { deviceAuthProps.isAllowedRedirectUri(it) }
    }

    /**
     * Whether [endpoint] takes the tokens in its query: only a configured
     * device marked so, whose listener never sees a fragment (EG-694).
     */
    fun tokensInQuery(endpoint: String): Boolean =
        deviceAuthProps.redirectUris.values.any { it.tokensInQuery && it.endpoint == endpoint }

    companion object {
        /** What the caller says on the 400 when [resolve] answers null. */
        const val NOT_ALLOWED = "OAuth2 state does not name an allowed redirect target"
    }
}
