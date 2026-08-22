package com.playchess2earn.chess.seo

import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController


/**
 * Serves the SEO discovery documents. nginx proxies `/sitemap*.xml` and
 * `/robots.txt` from the web origin to these endpoints (see the frontend
 * nginx.conf); they are also reachable directly on the API host.
 */
@RestController
class SeoSitemapController(
    private val sitemapService: SeoSitemapService,
) {
    @GetMapping("/sitemap.xml", produces = [MediaType.APPLICATION_XML_VALUE])
    fun index(): String = sitemapService.index()

    @GetMapping("/sitemap-static.xml", produces = [MediaType.APPLICATION_XML_VALUE])
    fun staticSitemap(): String = sitemapService.staticSitemap()

    @GetMapping("/sitemap-profiles.xml", produces = [MediaType.APPLICATION_XML_VALUE])
    fun profiles(@RequestParam(defaultValue = "0") page: Int): String =
        sitemapService.profilesSitemap(page)

    @GetMapping("/sitemap-games.xml", produces = [MediaType.APPLICATION_XML_VALUE])
    fun games(@RequestParam(defaultValue = "0") page: Int): String =
        sitemapService.gamesSitemap(page)

    @GetMapping("/sitemap-sponsors.xml", produces = [MediaType.APPLICATION_XML_VALUE])
    fun sponsors(@RequestParam(defaultValue = "0") page: Int): String =
        sitemapService.sponsorsSitemap(page)

    @GetMapping("/robots.txt", produces = [MediaType.TEXT_PLAIN_VALUE])
    fun robots(): String = sitemapService.robots()
}
