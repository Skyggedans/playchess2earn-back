package com.playchess2earn.chess.shared.geo

interface CountryResolver {
    /** ISO 3166-1 alpha-2, uppercase, or null when the IP cannot be resolved. */
    fun countryOf(ip: String?): String?
}
