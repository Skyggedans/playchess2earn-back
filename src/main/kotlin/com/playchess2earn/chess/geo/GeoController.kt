package com.playchess2earn.chess.geo

import com.playchess2earn.chess.geo.dto.GeoCountryDto
import com.playchess2earn.chess.geo.dto.GeoJurisdictionsDto
import com.playchess2earn.chess.geo.dto.GeoNotifyDto
import com.playchess2earn.chess.geo.dto.GeoStatusDto
import com.playchess2earn.chess.shared.geo.CountryResolver
import com.playchess2earn.chess.shared.geo.GeoDecision
import com.playchess2earn.chess.shared.geo.GeoPolicy
import com.playchess2earn.chess.shared.geo.GeoProperties
import com.playchess2earn.chess.shared.util.ClientIpUtil
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.Locale

/**
 * What this visitor's region is allowed to do, and the list behind that answer.
 *
 * Anonymous by definition: the wall is the first thing a blocked visitor sees,
 * before any account exists.
 */
@RestController
@RequestMapping("/geo")
class GeoController(
    private val countryResolver: CountryResolver,
    private val geoPolicy: GeoPolicy,
    private val geoWaitlistService: GeoWaitlistService,
    private val properties: GeoProperties,
) {
    @GetMapping("/status")
    fun status(request: HttpServletRequest): GeoStatusDto {
        val code = countryResolver.countryOf(ClientIpUtil.resolve(request))
        val decision = geoPolicy.decide(code)

        return GeoStatusDto(
            decision = decision,
            countryCode = code,
            countryName = code?.let(::countryName),
            freePlayAvailable = decision != GeoDecision.BLOCKED,
        )
    }

    @GetMapping("/jurisdictions")
    fun jurisdictions(): GeoJurisdictionsDto =
        GeoJurisdictionsDto(
            allowed = properties.allowed.map(::country).sortedBy { it.name },
            freePlayOnly = properties.freePlayOnly.map(::country).sortedBy { it.name },
            blocked = properties.blocked.map(::country).sortedBy { it.name },
            openByDefault = properties.allowed.isEmpty(),
        )

    /**
     * Always 204 — for a duplicate, an unresolved region, anything.
     *
     * This is a marketing capture on the screen that has just refused someone
     * service. Reporting a failure there would be the second unhelpful thing we
     * told them in a row, and an error that distinguishes "already on the list"
     * would answer whether an address is known to us.
     */
    @PostMapping("/notify")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun notify(
        @Valid @RequestBody dto: GeoNotifyDto,
        request: HttpServletRequest,
    ) {
        geoWaitlistService.join(
            email = dto.email,
            countryCode = countryResolver.countryOf(ClientIpUtil.resolve(request)),
        )
    }

    private fun country(code: String) = GeoCountryDto(code = code.uppercase(), name = countryName(code))

    /** No name table: the JDK already ships every ISO country name. */
    private fun countryName(code: String): String =
        Locale.of("", code).getDisplayCountry(Locale.ENGLISH).takeIf { it != code.uppercase() }
            ?: code.uppercase()
}
