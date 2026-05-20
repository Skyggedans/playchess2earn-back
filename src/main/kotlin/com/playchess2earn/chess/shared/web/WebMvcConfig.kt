package com.playchess2earn.chess.shared.web

import org.springframework.context.annotation.Configuration
import org.springframework.http.converter.HttpMessageConverter
import org.springframework.http.converter.xml.MappingJackson2XmlHttpMessageConverter
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer


@Configuration
class WebMvcConfig : WebMvcConfigurer {

    /**
     * `jackson-dataformat-xml` is pulled in transitively by google-cloud-storage
     * (it needs an XmlMapper for GCS API responses). Spring Boot's autoconfig
     * sees it on the classpath and registers a `MappingJackson2XmlHttpMessageConverter`,
     * which then wins content negotiation for any browser that sends
     * Accept headers preferring application/xml — our REST endpoints
     * start returning XML.
     *
     * Remove that converter from the HTTP pipeline. JSON becomes the only
     * structured response format. The XmlMapper bean is untouched, so GCS
     * keeps working internally.
     */
    override fun extendMessageConverters(converters: MutableList<HttpMessageConverter<*>>) {
        converters.removeIf { it is MappingJackson2XmlHttpMessageConverter }
    }
}
