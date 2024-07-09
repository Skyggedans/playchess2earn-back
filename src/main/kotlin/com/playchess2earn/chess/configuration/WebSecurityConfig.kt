package com.playchess2earn.chess.configuration

import com.playchess2earn.chess.enums.UserRole
import com.playchess2earn.chess.security.jwt.JwtAuthenticationEntryPoint
import com.playchess2earn.chess.security.jwt.JwtAuthenticationFilter
import com.playchess2earn.chess.security.oauth2.CustomOAuth2UserService
import com.playchess2earn.chess.security.oauth2.GoogleOAuthResolver
import com.playchess2earn.chess.security.oauth2.OAuth2AuthenticationSuccessHandler
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.messaging.Message
import org.springframework.messaging.simp.SimpMessageType
import org.springframework.messaging.support.ChannelInterceptor
import org.springframework.security.authentication.AuthenticationManager
import org.springframework.security.authorization.AuthorizationManager
import org.springframework.security.config.Customizer
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.annotation.web.configurers.*
import org.springframework.security.config.annotation.web.invoke
import org.springframework.security.config.annotation.web.socket.EnableWebSocketSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.messaging.access.intercept.MessageMatcherDelegatingAuthorizationManager
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter
import org.springframework.security.web.util.matcher.AntPathRequestMatcher
import org.springframework.web.cors.CorsConfiguration

@Configuration
@EnableWebSecurity
@EnableWebSocketSecurity
class WebSecurityConfig(
    @Value("\${cors.subdomains}") private val subdomains: List<String>,
    private val customOAuth2UserService: CustomOAuth2UserService,
    private val authSuccessHandler: OAuth2AuthenticationSuccessHandler,
    private val jwtAuthenticationFilter: JwtAuthenticationFilter,
    private val entryPoint: JwtAuthenticationEntryPoint,
    private val resolver: GoogleOAuthResolver,
) {
    @Bean
    @Throws(Exception::class)
    fun filterChain(http: HttpSecurity): SecurityFilterChain {
        http.invoke {
            anonymous {
                authorities = listOf(SimpleGrantedAuthority(UserRole.ANONYMOUS.name))
            }
            sessionManagement {
                sessionCreationPolicy = SessionCreationPolicy.STATELESS
            }
            authorizeRequests {
                authorize("/", permitAll)
                authorize("/auth/*", permitAll)
                authorize("/game/{gameId}", permitAll)
                authorize("/lobby", permitAll)
                authorize("/user/{nickname}", permitAll)
                authorize("/user/@me", permitAll)
                authorize("/user/avatar/{nickname}", permitAll)
                authorize("/user/password/reset", permitAll)
                authorize("/user/confirm", permitAll)
                authorize(AntPathRequestMatcher("/user/password/change", HttpMethod.POST.name()), permitAll)
                authorize(AntPathRequestMatcher("/user", HttpMethod.POST.name()), permitAll)
                authorize(AntPathRequestMatcher("/complaint", HttpMethod.PUT.name()), hasAuthority(UserRole.ADMIN.name))
                authorize("/ws/**", permitAll)
                authorize(anyRequest, authenticated)
            }
            oauth2Login {
                authorizationEndpoint {
                    authorizationRequestResolver = resolver
                }
                userInfoEndpoint {
                    userService = customOAuth2UserService
                }
                authenticationSuccessHandler = authSuccessHandler
            }
            formLogin { disable() }
            csrf { disable() }
            cors { corsCustomizer() }
            exceptionHandling { entryPoint }
        }

        return http
            .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter::class.java)
            .build()
    }

    @Bean
    fun messageAuthorizationManager(messages: MessageMatcherDelegatingAuthorizationManager.Builder): AuthorizationManager<Message<*>> {
        return messages.simpDestMatchers("/topic/game/{gameId}").permitAll()
            .simpDestMatchers("/topic/game/move/{gameId}").permitAll()
            .simpDestMatchers("/topic/message/chat/game/{gameId}/spectators").permitAll()
            .simpDestMatchers("/topic/lobby").permitAll().simpDestMatchers("/topic/notification").permitAll()
            .simpDestMatchers("/topic/event").permitAll().simpDestMatchers("/app/connect").permitAll()
            .simpDestMatchers("/app/message/chat/game/{gameId}/spectators").permitAll()
            .simpDestMatchers("/app/message/event").hasAuthority("ADMIN")
            .simpTypeMatchers(SimpMessageType.SUBSCRIBE, SimpMessageType.MESSAGE).hasAuthority("USER").simpTypeMatchers(
                SimpMessageType.CONNECT,
                SimpMessageType.UNSUBSCRIBE,
                SimpMessageType.DISCONNECT,
                SimpMessageType.HEARTBEAT
            )
            .permitAll()
            .build()
    }

    @Bean
    fun csrfChannelInterceptor(): ChannelInterceptor = object : ChannelInterceptor {}

    @Bean
    fun corsCustomizer(): Customizer<CorsConfigurer<HttpSecurity?>> = Customizer { corsConfigurer ->
        val corsConfiguration = CorsConfiguration().apply {
            allowedOrigins = subdomains
            allowedMethods = listOf("*")
            allowedHeaders = listOf("*")
            allowCredentials = true // You might need to adjust this based on your requirements
        }

        corsConfigurer.configurationSource {
            corsConfiguration
        }
    }

    @Bean
    @Throws(Exception::class)
    fun authenticationManager(configuration: AuthenticationConfiguration): AuthenticationManager =
        configuration.authenticationManager
}