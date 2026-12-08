package com.playchess2earn.chess.shared.web

import com.playchess2earn.chess.shared.maintenance.MaintenanceInterceptor
import org.springframework.context.annotation.Configuration
import org.springframework.http.converter.HttpMessageConverter
import org.springframework.http.converter.xml.MappingJackson2XmlHttpMessageConverter
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer


@Configuration
class WebMvcConfig(
    private val maintenanceInterceptor: MaintenanceInterceptor,
) : WebMvcConfigurer {

    /**
     * The maintenance wall. Registered for everything: the interceptor keeps its
     * own exemption list, so the paths that must survive an outage are decided
     * in one place rather than split between here and there.
     */
    override fun addInterceptors(registry: InterceptorRegistry) {
        registry.addInterceptor(maintenanceInterceptor)
    }

    /**
     * `jackson-dataformat-xml` came in transitively with google-cloud-storage,
     * gone since EG-888, and any other library may bring it back. Spring Boot's
     * autoconfig sees it on the classpath and registers a
     * `MappingJackson2XmlHttpMessageConverter`, which then wins content
     * negotiation for any browser that sends Accept headers preferring
     * application/xml — our REST endpoints start returning XML.
     *
     * Remove that converter from the HTTP pipeline, whether or not it is there:
     * JSON is the only structured response format.
     */
    override fun extendMessageConverters(converters: MutableList<HttpMessageConverter<*>>) {
        converters.removeIf { it is MappingJackson2XmlHttpMessageConverter }
    }
}
