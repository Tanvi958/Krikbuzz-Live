package com.krikbuzzlive.ws;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.krikbuzzlive.match.BallEvent;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

@Component
public class LiveDeliveryHub {

    private static final Logger log = LoggerFactory.getLogger(LiveDeliveryHub.class);

    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<String, Set<ClientConnection>> matchClients = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ClientConnection> clientsBySessionId = new ConcurrentHashMap<>();

    public LiveDeliveryHub(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * Registers the connection for live deliveries BEFORE loading history,
     * buffers live balls during replay, and flushes missed balls in order
     * before switching seamlessly to live mode.
     */
    public ClientConnection registerAndReplay(
            WebSocketSession session,
            String matchId,
            int since,
            Supplier<List<BallEvent>> historyLoader
    ) {
        ClientConnection client = new ClientConnection(
                session,
                matchId,
                since,
                () -> unregister(session.getId(), matchId)
        );
        // Step 1: Register BEFORE reading history.
        clientsBySessionId.put(session.getId(), client);
        matchClients.computeIfAbsent(matchId, k -> new CopyOnWriteArraySet<>()).add(client);

        // Step 2: Start non-blocking writer virtual thread.
        client.startWriter();

        // Step 3: Load history asynchronously, deduplicate against buffered live balls, and go live.
        client.startReplayAsync(() -> historyLoader.get().stream()
                .map(ball -> new ClientConnection.QueuedBall(ball.seq(), serialize(ball)))
                .toList());
        return client;
    }

    public void registerClient(ClientConnection client) {
        clientsBySessionId.put(client.sessionId(), client);
        matchClients.computeIfAbsent(client.matchId(), k -> new CopyOnWriteArraySet<>()).add(client);
    }

    public void unregister(String sessionId) {
        ClientConnection removed = clientsBySessionId.remove(sessionId);
        if (removed != null) {
            Set<ClientConnection> set = matchClients.get(removed.matchId());
            if (set != null) {
                set.remove(removed);
            }
            removed.closeQuietly(CloseStatus.NORMAL);
        }
    }

    private void unregister(String sessionId, String matchId) {
        ClientConnection removed = clientsBySessionId.remove(sessionId);
        if (removed != null) {
            Set<ClientConnection> set = matchClients.get(matchId);
            if (set != null) {
                set.remove(removed);
            }
        }
    }

    public void broadcast(BallEvent ball) {
        Set<ClientConnection> clients = matchClients.get(ball.matchId());
        if (clients == null || clients.isEmpty()) {
            return;
        }
        String json = serialize(ball);
        for (ClientConnection client : clients) {
            client.onLiveBall(ball.seq(), json);
        }
    }

    public void broadcastNotification(String matchId, Object event) {
        Set<ClientConnection> clients = matchClients.get(matchId);
        if (clients == null || clients.isEmpty()) {
            return;
        }
        try {
            String json = objectMapper.writeValueAsString(event);
            for (ClientConnection client : clients) {
                client.onNotification(json);
            }
        } catch (JsonProcessingException ex) {
            log.warn("Failed to serialize notification match={}: {}", matchId, ex.getMessage());
        }
    }

    void acknowledgeHeartbeat(String sessionId) {
        ClientConnection client = clientsBySessionId.get(sessionId);
        if (client != null) {
            client.onNotification("{\"type\":\"pong\"}");
        }
    }

    public int connectedCount(String matchId) {
        Set<ClientConnection> clients = matchClients.get(matchId);
        return clients == null ? 0 : clients.size();
    }

    public String serialize(BallEvent ball) {
        try {
            return objectMapper.writeValueAsString(ball);
        } catch (JsonProcessingException ex) {
            log.error("Failed to serialize ball seq={} match={}", ball.seq(), ball.matchId(), ex);
            throw new IllegalStateException("Cannot serialize ball event", ex);
        }
    }
}
