package com.krikbuzzlive.ws;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.krikbuzzlive.match.BallEvent;
import com.krikbuzzlive.match.MatchService;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.security.Principal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketExtension;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

class LiveDeliveryHubReplayTest {

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    void heartbeatRepliesOnlyToThatSocketAndKeepsBallSequence() throws Exception {
        LiveDeliveryHub hub = new LiveDeliveryHub(mapper);
        MatchService matches = mock(MatchService.class);
        when(matches.matchExists("demo")).thenReturn(true);
        when(matches.getBallsSince("demo", 0)).thenReturn(Optional.of(List.of(ball(1))));
        LiveWebSocketHandler handler = new LiveWebSocketHandler(matches, hub);
        var received = new java.util.concurrent.LinkedBlockingQueue<String>();
        var other = new java.util.concurrent.LinkedBlockingQueue<String>();
        FakeSession viewer = new FakeSession("viewer", received::add);
        FakeSession secondViewer = new FakeSession("other", other::add);
        try {
            handler.afterConnectionEstablished(viewer);
            handler.afterConnectionEstablished(secondViewer);
            assertEquals(1, mapper.readTree(received.poll(2, TimeUnit.SECONDS)).get("seq").asInt());
            assertEquals(1, mapper.readTree(other.poll(2, TimeUnit.SECONDS)).get("seq").asInt());
            String pong = null;
            for (int i = 0; i < 10 && pong == null; i++) {
                handler.handleTextMessage(viewer, new TextMessage("ping"));
                pong = received.poll(100, TimeUnit.MILLISECONDS);
            }
            assertEquals("{\"type\":\"pong\"}", pong);
            hub.broadcast(ball(2));
            assertEquals(2, mapper.readTree(received.poll(2, TimeUnit.SECONDS)).get("seq").asInt());
            assertEquals(2, mapper.readTree(other.poll(2, TimeUnit.SECONDS)).get("seq").asInt());
        } finally {
            hub.unregister(viewer.getId());
            hub.unregister(secondViewer.getId());
        }
    }

    @Test
    void replayBuffersConcurrentLiveBallsAndDeduplicatesHandoff() throws Exception {
        LiveDeliveryHub hub = new LiveDeliveryHub(mapper);
        CountDownLatch historyEntered = new CountDownLatch(1);
        CountDownLatch releaseHistory = new CountDownLatch(1);
        CountDownLatch receivedFive = new CountDownLatch(1);

        List<Integer> receivedSeqs = new CopyOnWriteArrayList<>();
        FakeSession session = new FakeSession("s-replay", payload -> {
            try {
                JsonNode node = mapper.readTree(payload);
                assertEquals("ball", node.get("type").asText());
                receivedSeqs.add(node.get("seq").asInt());
                if (receivedSeqs.size() >= 3) {
                    receivedFive.countDown();
                }
            } catch (IOException ex) {
                throw new RuntimeException(ex);
            }
        });

        hub.registerAndReplay(session, "demo", 2, () -> {
            historyEntered.countDown();
            try {
                assertTrue(releaseHistory.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            // Returns ball 3 and ball 4 (ball 4 also broadcast while replay is blocked).
            return List.of(ball(3), ball(4));
        });

        assertTrue(historyEntered.await(5, TimeUnit.SECONDS));

        // Commit/broadcast balls 4 and 5 WHILE history replay is in progress.
        hub.broadcast(ball(4));
        hub.broadcast(ball(5));

        releaseHistory.countDown();
        assertTrue(receivedFive.await(5, TimeUnit.SECONDS));

        // Live delivery after handoff.
        CountDownLatch receivedSix = new CountDownLatch(1);
        session.setExtraHook(payload -> {
            if (payload.contains("\"seq\":6")) {
                receivedSix.countDown();
            }
        });
        hub.broadcast(ball(6));
        assertTrue(receivedSix.await(5, TimeUnit.SECONDS));

        // Small pause to make sure no delayed duplicate arrives.
        Thread.sleep(100);
        assertEquals(List.of(3, 4, 5, 6), receivedSeqs);

        hub.unregister("s-replay");
    }

    @Test
    void slowClientDoesNotDelayFastClients() throws Exception {
        LiveDeliveryHub hub = new LiveDeliveryHub(mapper);
        CountDownLatch slowEntered = new CountDownLatch(1);
        CountDownLatch releaseSlow = new CountDownLatch(1);

        FakeSession slowSession = new FakeSession("s-slow", payload -> {
            slowEntered.countDown();
            try {
                releaseSlow.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });

        int fastCount = 5;
        int ballCount = 10;
        List<FakeSession> fastSessions = new ArrayList<>();
        List<List<Integer>> fastSeqs = new ArrayList<>();
        CountDownLatch allFastDone = new CountDownLatch(fastCount);

        for (int i = 0; i < fastCount; i++) {
            List<Integer> seqs = new CopyOnWriteArrayList<>();
            fastSeqs.add(seqs);
            FakeSession fast = new FakeSession("s-fast-" + i, payload -> {
                try {
                    int seq = mapper.readTree(payload).get("seq").asInt();
                    seqs.add(seq);
                    if (seqs.size() == ballCount) {
                        allFastDone.countDown();
                    }
                } catch (IOException ex) {
                    throw new RuntimeException(ex);
                }
            });
            fastSessions.add(fast);
        }

        hub.registerAndReplay(slowSession, "demo", 0, Collections::emptyList);
        for (FakeSession fast : fastSessions) {
            hub.registerAndReplay(fast, "demo", 0, Collections::emptyList);
        }

        long startNanos = System.nanoTime();
        for (int seq = 1; seq <= ballCount; seq++) {
            hub.broadcast(ball(seq));
        }

        assertTrue(slowEntered.await(5, TimeUnit.SECONDS));
        assertTrue(allFastDone.await(2, TimeUnit.SECONDS), "Fast clients must not wait on slow client");
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        assertTrue(elapsedMs < 1500, "Fast clients took too long: " + elapsedMs + "ms");

        for (List<Integer> seqs : fastSeqs) {
            assertEquals(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10), seqs);
        }

        releaseSlow.countDown();
        hub.unregister("s-slow");
        for (FakeSession fast : fastSessions) {
            hub.unregister(fast.getId());
        }
    }

    private BallEvent ball(int seq) {
        return new BallEvent(
                "ball", "demo", seq, 1, seq / 6, (seq % 6) + 1,
                (seq / 6) + "." + (seq % 6), "India", "Australia",
                1, 1, 0, null, true, false, null, "R. Sharma", "M. Starc",
                "Ball " + seq, seq, 0, seq, (seq / 6) + "." + (seq % 6), 6.0, Instant.EPOCH
        );
    }

    private static final class FakeSession implements WebSocketSession {

        private final String id;
        private final Consumer<String> onSend;
        private volatile Consumer<String> extraHook;
        private final AtomicBoolean open = new AtomicBoolean(true);

        private FakeSession(String id, Consumer<String> onSend) {
            this.id = id;
            this.onSend = onSend;
        }

        void setExtraHook(Consumer<String> extraHook) {
            this.extraHook = extraHook;
        }

        @Override
        public String getId() {
            return id;
        }

        @Override
        public URI getUri() {
            return URI.create("ws://localhost/ws?matchId=demo&since=0");
        }

        @Override
        public HttpHeaders getHandshakeHeaders() {
            return new HttpHeaders();
        }

        @Override
        public Map<String, Object> getAttributes() {
            return Map.of();
        }

        @Override
        public Principal getPrincipal() {
            return null;
        }

        @Override
        public InetSocketAddress getLocalAddress() {
            return null;
        }

        @Override
        public InetSocketAddress getRemoteAddress() {
            return null;
        }

        @Override
        public String getAcceptedProtocol() {
            return null;
        }

        @Override
        public void setTextMessageSizeLimit(int messageSizeLimit) {
        }

        @Override
        public int getTextMessageSizeLimit() {
            return 65536;
        }

        @Override
        public void setBinaryMessageSizeLimit(int messageSizeLimit) {
        }

        @Override
        public int getBinaryMessageSizeLimit() {
            return 65536;
        }

        @Override
        public List<WebSocketExtension> getExtensions() {
            return List.of();
        }

        @Override
        public void sendMessage(WebSocketMessage<?> message) {
            if (message instanceof TextMessage text) {
                onSend.accept(text.getPayload());
                Consumer<String> hook = extraHook;
                if (hook != null) {
                    hook.accept(text.getPayload());
                }
            }
        }

        @Override
        public boolean isOpen() {
            return open.get();
        }

        @Override
        public void close() {
            open.set(false);
        }

        @Override
        public void close(CloseStatus status) {
            open.set(false);
        }
    }
}
