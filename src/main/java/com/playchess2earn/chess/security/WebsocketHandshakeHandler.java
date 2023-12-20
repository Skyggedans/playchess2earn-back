package com.playchess2earn.chess.security;

import com.playchess2earn.chess.security.jwt.JwtProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.support.DefaultHandshakeHandler;

import java.security.Principal;
import java.util.Map;

@Component
public class WebsocketHandshakeHandler extends DefaultHandshakeHandler {

    private final String tokenQuery = "token=";

    @Autowired
    private JwtProvider jwtProvider;

    @Override
    protected Principal determineUser(ServerHttpRequest request, WebSocketHandler wsHandler, Map<String, Object> attributes) {
        if (!request.getURI().getQuery().startsWith(tokenQuery)) {
            return SecurityContextHolder.getContext().getAuthentication();
        }

        String token = request.getURI().getQuery().substring(tokenQuery.length());

        if (token.isEmpty()) {
            return SecurityContextHolder.getContext().getAuthentication();
        }

        if (jwtProvider.validateToken(token)) {
            Authentication authentication = jwtProvider.getAuthentication(token);
            SecurityContextHolder.getContext().setAuthentication(authentication);
        }

        return SecurityContextHolder.getContext().getAuthentication();
    }

}
