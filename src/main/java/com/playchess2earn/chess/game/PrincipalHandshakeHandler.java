package com.playchess2earn.chess.game;

import com.playchess2earn.chess.dto.StompPrincipal;
import com.playchess2earn.chess.security.JwtProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.support.DefaultHandshakeHandler;

import java.security.Principal;
import java.util.Map;

@Component
public class PrincipalHandshakeHandler extends DefaultHandshakeHandler {
    private static final String ATTR_PRINCIPAL = "__principal__";

    @Autowired
    private JwtProvider jwtProvider;

    @Override
    protected Principal determineUser(ServerHttpRequest request, WebSocketHandler wsHandler, Map<String, Object> attributes) {
        final String name;
        String email = "";
        if (!attributes.containsKey(ATTR_PRINCIPAL)) {
            String token = jwtProvider.resolveToken(((ServletServerHttpRequest) request).getServletRequest());
            if (token != null && jwtProvider.validateToken(token)) {
                email = jwtProvider.getUsername(token);
            }
            name = email;
            attributes.put(ATTR_PRINCIPAL, name);
        } else {
            name = (String) attributes.get(ATTR_PRINCIPAL);
        }

        return new StompPrincipal(name);
    }

}
