package com.krikbuzzlive.ws;

import com.krikbuzzlive.match.MatchService;
import java.io.IOException;
import java.net.URI;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.util.UriComponentsBuilder;

@Component
public class LiveWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(LiveWebSocketHandler.class);

    private final MatchService matchService;
    private final LiveDeliveryHub deliveryHub;

    public LiveWebSocketHandler(MatchService matchService, LiveDeliveryHub deliveryHub) {
        this.matchService = matchService;
        this.deliveryHub = deliveryHub;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        Map<String, String> params = parseQueryParams(session.getUri());
        String matchId = params.getOrDefault("matchId", "demo").trim();
        if (matchId.isEmpty()) {
            sendErrorAndClose(session, "matchId is required", CloseStatus.BAD_DATA);
            return;
        }

        int since;
        try {
            since = Integer.parseInt(params.getOrDefault("since", "0").trim());
            if (since < 0) {
                throw new NumberFormatException("since must be >= 0");
            }
        } catch (NumberFormatException ex) {
            sendErrorAndClose(session, "since must be a non-negative integer", CloseStatus.BAD_DATA);
            return;
        }

        if (!matchService.matchExists(matchId)) {
            sendErrorAndClose(session, "Match not found: " + matchId, CloseStatus.POLICY_VIOLATION);
            return;
        }

        log.debug("WebSocket connected session={} match={} since={}", session.getId(), matchId, since);
        deliveryHub.registerAndReplay(
                session,
                matchId,
                since,
                () -> matchService.getBallsSince(matchId, since).orElse(Collections.emptyList())
        );
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        if ("ping".equals(message.getPayload())) {
            deliveryHub.acknowledgeHeartbeat(session.getId());
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        deliveryHub.unregister(session.getId());
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.debug("WebSocket transport error session={}: {}", session.getId(), exception.getMessage());
        deliveryHub.unregister(session.getId());
    }

    private Map<String, String> parseQueryParams(URI uri) {
        if (uri == null || uri.getRawQuery() == null) {
            return Map.of();
        }
        Map<String, String> map = new HashMap<>();
        UriComponentsBuilder.fromUri(uri).build().getQueryParams()
                .forEach((key, values) -> {
                    if (values != null && !values.isEmpty()) {
                        map.put(key, values.getFirst());
                    }
                });
        return map;
    }

    private void sendErrorAndClose(WebSocketSession session, String message, CloseStatus status) {
        try {
            if (session.isOpen()) {
                session.sendMessage(new TextMessage("{\"type\":\"error\",\"message\":\"" + escapeJson(message) + "\"}"));
                session.close(status);
            }
        } catch (IOException ignored) {
            // Best effort.
        }
    }

    private String escapeJson(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
