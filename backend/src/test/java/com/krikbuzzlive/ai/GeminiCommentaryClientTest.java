package com.krikbuzzlive.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GeminiCommentaryClientTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicInteger requestCount = new AtomicInteger();
    private final AtomicReference<String> requestKey = new AtomicReference<>();
    private final AtomicReference<byte[]> requestBody = new AtomicReference<>();
    private HttpServer server;

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void sendsOnlyBallFactsAndMapsIndexedLinesBackToRequestOrder() throws Exception {
        respondWith(200, """
                [{"index":1,"line":"Another boundary for Sharma."},{"index":0,"line":"Sharma takes four off Starc."}]
                """);
        GeminiCommentaryClient client = client(1);
        var balls = List.of(CommentaryWorkerTest.ball(7), CommentaryWorkerTest.ball(8));
        assertEquals(List.of("Sharma takes four off Starc.", "Another boundary for Sharma."), client.generate(balls));
        assertEquals("test-key", requestKey.get());
        var payload = mapper.readTree(requestBody.get());
        var facts = mapper.readTree(payload.at("/contents/0/parts/0/text").asText());
        assertEquals(2, facts.size());
        assertTrue(facts.path(0).asText().contains("Batsman: R. Sharma"));
        assertFalse(facts.path(0).asText().contains("FOUR!"));
        assertTrue(client.generate(balls).isEmpty());
        assertEquals(1, requestCount.get());
    }

    @Test
    void selectsOnlyExistingSummaryFactsAndUsesTheSameBudgetAsCommentary() throws Exception {
        respondWith(200, "[2,0,3]");
        GeminiCommentaryClient client = client(1);
        var facts = List.of("Final score", "Extras", "Top scorer", "Most productive over");
        assertEquals(List.of("Top scorer", "Final score", "Most productive over"), client.selectHighlights(facts));
        assertTrue(client.generate(List.of(CommentaryWorkerTest.ball(7))).isEmpty());
        assertEquals(1, requestCount.get());
    }

    @Test
    void rejectsDuplicateOrInventedHighlightIndexes() throws Exception {
        respondWith(200, "[0,0,4]");
        assertTrue(client(1).selectHighlights(List.of("Score", "Runs", "Extras")).isEmpty());
    }

    @Test
    void rateLimitPausesRequestsWithoutPublishingAiText() throws Exception {
        respondWith(429, "");
        GeminiCommentaryClient client = client(10);
        var balls = List.of(CommentaryWorkerTest.ball(7));
        assertTrue(client.generate(balls).isEmpty());
        assertTrue(client.generate(balls).isEmpty());
        assertEquals(1, requestCount.get());
    }

    @Test
    void rejectsAmbiguousResponseAndRequiresAnExplicitDailyBudget() throws Exception {
        respondWith(200, """
                [{"index":0,"line":"Sharma scores four."},{"index":0,"line":"Four off Starc."}]
                """);
        assertTrue(client(10).generate(List.of(CommentaryWorkerTest.ball(7), CommentaryWorkerTest.ball(8))).isEmpty());
        assertFalse(client(0).isConfigured());
    }

    private GeminiCommentaryClient client(int rpd) {
        URI modelsUrl = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/models/");
        return new GeminiCommentaryClient(mapper, "test-key", "gemini-test", 10, rpd, 2, modelsUrl);
    }

    private void respondWith(int status, String text) throws Exception {
        var candidate = Map.of(
                "finishReason", "STOP",
                "content", Map.of("parts", List.of(Map.of("text", text)))
        );
        byte[] response = mapper.writeValueAsBytes(Map.of("candidates", List.of(candidate)));
        server.createContext("/models/gemini-test:generateContent", exchange -> {
            try (exchange) {
                requestCount.incrementAndGet();
                requestKey.set(exchange.getRequestHeaders().getFirst("x-goog-api-key"));
                requestBody.set(exchange.getRequestBody().readAllBytes());
                exchange.sendResponseHeaders(status, response.length);
                exchange.getResponseBody().write(response);
            }
        });
    }
}
