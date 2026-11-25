package com.playchess2earn.chess.crypto

import com.playchess2earn.chess.crypto.dto.CryptoNetworkModeDto
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The deployment's network mode, open to a signed-out visitor (EG-851): the
 * test site's ribbon must show before anyone signs in. It says nothing a
 * visitor could not learn from the site's own address.
 */
@RestController
class CryptoNetworkController(
    private val cryptoProperties: CryptoProperties,
) {
    @GetMapping("/crypto/network")
    fun network(): CryptoNetworkModeDto {
        val mode = cryptoProperties.networkMode?.takeIf { cryptoProperties.anyNetworkEnabled() }

        return CryptoNetworkModeDto(mode = mode?.name ?: OFF)
    }

    private companion object {
        const val OFF = "OFF"
    }
}
