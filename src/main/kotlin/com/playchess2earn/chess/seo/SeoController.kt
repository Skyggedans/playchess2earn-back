package com.playchess2earn.chess.seo

import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController


/**
 * Serves the SEO `<head>` and `<body>` fragments that nginx injects into
 * `index.html` via SSI. nginx passes the visitor's original request path in the
 * `X-Original-URI` header (the subrequest's own URI is `/seo/head`). Both routes
 * are public; on any backend error nginx resolves the SSI include to empty and
 * the app still boots.
 */
@RestController
class SeoController(
    private val seoService: SeoService,
) {
    @GetMapping("/seo/head", produces = [MediaType.TEXT_HTML_VALUE])
    fun head(@RequestHeader(value = ORIGINAL_URI, required = false) uri: String?): String =
        seoService.renderHead(uri ?: "/")

    @GetMapping("/seo/body", produces = [MediaType.TEXT_HTML_VALUE])
    fun body(@RequestHeader(value = ORIGINAL_URI, required = false) uri: String?): String =
        seoService.renderBody(uri ?: "/")

    private companion object {
        const val ORIGINAL_URI = "X-Original-URI"
    }
}
