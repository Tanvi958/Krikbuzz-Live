package com.krikbuzzlive.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class GroqFreeProfileTest {

    @Test
    void usesGroqReasoningOptionsForChatAndQuestions() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        AtomicReference<JsonNode> requestBody = new AtomicReference<>();
        HttpServer provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                JsonNode request = mapper.readTree(exchange.getRequestBody());
                requestBody.set(request);
                String prompt = request.path("messages").path(0).path("content").asText();
                String message = request.path("messages").path(1).path("content").asText();
                String output = prompt.contains("moderator")
                        ? (message.equals("Blocked fixture") ? "BLOCK" : "ALLOW")
                        : "TOP_SCORER";
                String json = """
                        {"choices":[{"finish_reason":"stop","message":{"content":"%s"}}]}
                        """.formatted(output);
                byte[] body = json.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        provider.start();

        try {
            String url = "http://127.0.0.1:" + provider.getAddress().getPort() + "/v1/chat/completions";
            ConfigurableHttpLlmClient client = new ConfigurableHttpLlmClient(
                    mapper, url, "openai/gpt-oss-20b", "fixture-key", 5000, "groq-free"
            );

            assertTrue(client.isInteractiveOnly());
            assertThrows(LlmClient.LlmUnavailableException.class, () -> client.generateCommentary("A dot ball"));
            assertEquals(LlmClient.ModerationDecision.ALLOW, client.moderateChat("Good over"));
            assertEquals(LlmClient.ModerationDecision.BLOCK, client.moderateChat("Blocked fixture"));
            assertEquals("TOP_SCORER", client.classifyMatchQuestion("Who is the top scorer?", List.of("TOP_SCORER")));

            JsonNode body = requestBody.get();
            assertEquals("low", body.path("reasoning_effort").asText());
            assertFalse(body.path("include_reasoning").booleanValue());
            assertEquals(512, body.path("max_completion_tokens").asInt());
            assertFalse(body.has("max_tokens"));
        } finally {
            provider.stop(0);
        }
    }

    @Test
    void capsBothRollingWindowsAndRecoversAfterTheyExpire() {
        AtomicLong clock = new AtomicLong();
        LlmRequestBudget budget = new LlmRequestBudget(10, 100, clock::get);

        for (int minute = 0; minute < 10; minute++) {
            clock.set(Duration.ofMinutes(minute).toNanos());
            for (int request = 0; request < 10; request++) assertTrue(budget.tryAcquire());
            assertFalse(budget.tryAcquire());
        }

        clock.set(Duration.ofHours(23).toNanos());
        assertFalse(budget.tryAcquire());
        clock.set(Duration.ofDays(1).toNanos());
        assertTrue(budget.tryAcquire());
    }
}
