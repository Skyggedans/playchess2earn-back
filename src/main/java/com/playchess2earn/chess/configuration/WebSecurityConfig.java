package com.playchess2earn.chess.configuration;

import com.playchess2earn.chess.enums.UserRole;
import com.playchess2earn.chess.security.jwt.JwtAuthenticationEntryPoint;
import com.playchess2earn.chess.security.jwt.JwtAuthenticationFilter;
import com.playchess2earn.chess.security.oauth2.CustomOAuth2UserService;
import com.playchess2earn.chess.security.oauth2.GoogleOAuthResolver;
import com.playchess2earn.chess.security.oauth2.OAuth2AuthenticationSuccessHandler;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.web.configurers.CorsConfigurer;
import org.springframework.security.config.annotation.web.socket.EnableWebSocketSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.messaging.access.intercept.MessageMatcherDelegatingAuthorizationManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;

import java.util.List;

import static org.springframework.messaging.simp.SimpMessageType.CONNECT;
import static org.springframework.messaging.simp.SimpMessageType.DISCONNECT;
import static org.springframework.messaging.simp.SimpMessageType.HEARTBEAT;
import static org.springframework.messaging.simp.SimpMessageType.MESSAGE;
import static org.springframework.messaging.simp.SimpMessageType.SUBSCRIBE;
import static org.springframework.messaging.simp.SimpMessageType.UNSUBSCRIBE;

@Configuration
@EnableWebSecurity
@EnableWebSocketSecurity
public class WebSecurityConfig {

    @Value("${cors.subdomains}")
    private List<String> subdomains;

    @Autowired
    private CustomOAuth2UserService customOAuth2UserService;

    @Autowired
    private OAuth2AuthenticationSuccessHandler authenticationSuccessHandler;

    @Autowired
    private JwtAuthenticationFilter jwtAuthenticationFilter;

    @Autowired
    private JwtAuthenticationEntryPoint entryPoint;

    @Autowired
    private GoogleOAuthResolver resolver;

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                .anonymous(httpSecurityAnonymousConfigurer ->
                        httpSecurityAnonymousConfigurer.authorities(UserRole.ANONYMOUS.name()))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers("/").permitAll()
                        .requestMatchers("/auth/*").permitAll()
                        .requestMatchers(HttpMethod.GET, "/game/{gameId}").permitAll()
                        .requestMatchers(HttpMethod.GET, "/lobby").permitAll()
                        .requestMatchers(HttpMethod.GET, "/user/{nickname}").permitAll()
                        .requestMatchers(HttpMethod.GET, "/user/@me").permitAll()
                        .requestMatchers(HttpMethod.GET, "/user/avatar/{nickname}").permitAll()
                        .requestMatchers(HttpMethod.GET, "/user/password/reset").permitAll()
                        .requestMatchers(HttpMethod.POST, "/user/password/change").permitAll()
                        .requestMatchers(HttpMethod.GET, "/user/confirm").permitAll()
                        .requestMatchers(HttpMethod.POST, "/user").permitAll()
                        .requestMatchers(HttpMethod.PUT, "/complaint").hasAuthority(UserRole.ADMIN.name())
                        .requestMatchers("/ws/**").permitAll()
                        .anyRequest()
                        .authenticated())
                .oauth2Login(oauth2 -> oauth2
                        .userInfoEndpoint(infoEndpoint -> infoEndpoint.userService(customOAuth2UserService))
                        .successHandler(authenticationSuccessHandler)
                        .authorizationEndpoint(endpoint -> endpoint.authorizationRequestResolver(resolver)))
                .formLogin(AbstractHttpConfigurer::disable)
                .exceptionHandling(e -> e.authenticationEntryPoint(entryPoint))
                .csrf(AbstractHttpConfigurer::disable)
                .cors(corsCustomizer());

        http.addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        final var r = http.build();

        return r;
    }

    @Bean
    AuthorizationManager<Message<?>> messageAuthorizationManager(MessageMatcherDelegatingAuthorizationManager.Builder messages) {
        messages
                .simpDestMatchers("/topic/game/{gameId}").permitAll()
                .simpDestMatchers("/topic/game/move/{gameId}").permitAll()
                .simpDestMatchers("/topic/message/chat/game/{gameId}/spectators").permitAll()
                .simpDestMatchers("/topic/lobby").permitAll()
                .simpDestMatchers("/topic/notification").permitAll()
                .simpDestMatchers("/topic/event").permitAll()
                .simpDestMatchers("/app/connect").permitAll()
                .simpDestMatchers("/app/message/chat/game/{gameId}/spectators").permitAll()
                .simpDestMatchers("/app/message/event").hasAuthority("ADMIN")
                .simpTypeMatchers(SUBSCRIBE, MESSAGE).hasAuthority("USER")
                .simpTypeMatchers(CONNECT, UNSUBSCRIBE, DISCONNECT, HEARTBEAT).permitAll();
        return messages.build();
    }

    @Bean
    public ChannelInterceptor csrfChannelInterceptor() {
        return new ChannelInterceptor() {
        };
    }

    @Bean
    public Customizer<CorsConfigurer<HttpSecurity>> corsCustomizer() {
        return (corsConfigurer) -> {
            CorsConfiguration corsConfiguration = new CorsConfiguration();
            corsConfiguration.setAllowedOrigins(subdomains);
            corsConfiguration.setAllowedMethods(List.of("*"));
            corsConfiguration.setAllowedHeaders(List.of("*"));
            corsConfiguration.setAllowCredentials(true); // You might need to adjust this based on your requirements
            corsConfigurer.configurationSource(request -> corsConfiguration);
        };
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration configuration) throws Exception {
        return configuration.getAuthenticationManager();
    }
}
