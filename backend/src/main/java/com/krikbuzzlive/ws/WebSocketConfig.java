package com.krikbuzzlive.ws;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final LiveWebSocketHandler liveWebSocketHandler;
    private final String[] allowedOrigins;

    public WebSocketConfig(
            LiveWebSocketHandler liveWebSocketHandler,
            @Value("${krikbuzz.ws.allowed-origins:*}") String allowedOrigins
    ) {
        this.liveWebSocketHandler = liveWebSocketHandler;
        this.allowedOrigins = allowedOrigins.split(",");
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(liveWebSocketHandler, "/ws")
                .setAllowedOriginPatterns(allowedOrigins);
    }
}
