package com.playchess2earn.chess.util;

import org.springframework.web.socket.WebSocketSession;

public class SessionUtil {

    public static String getRoomId(WebSocketSession session) {
        String connectionUriPath = session.getUri().getPath();
        String[] splitConnectionUriPath = connectionUriPath.split("/");
        return splitConnectionUriPath[splitConnectionUriPath.length - 1];
    }

}
