package com.krikbuzzlive.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.krikbuzzlive.match.BallEvent;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
final class GeminiCommentaryClient {

    private static final Logger log = LoggerFactory.getLogger(GeminiCommentaryClient.class);
    private static final URI MODELS_URL = URI.create("https://generativelanguage.googleapis.com/v1beta/models/");
    private static final Duration TIMEOUT = Duration.ofSeconds(8);
    private static final String INSTRUCTION = """
            Write one short cricket commentary line per item, using only that item's ball facts.
            Do not invent shots, fielders, tactics or statistics. Keep each line under 150 characters.
            Return an array with index and line for each item. Index is the zero-based input position.
            """;
    private static final Map<String, Object> RESPONSE_SCHEMA = Map.of(
            "type", "ARRAY", "items", Map.of(
                    "type", "OBJECT", "required", List.of("index", "line"), "properties", Map.of(
                            "index", Map.of("type", "INTEGER"),
                            "line", Map.of("type", "STRING")
                    )
            )
    );

    private final ObjectMapper mapper;
    private final HttpClient httpClient;
    private final URI endpoint;
    private final String apiKey;
    private final int batchSize;
    private final LlmRequestBudget budget;
    private volatile Long resumeAtNanos;

    @Autowired
    GeminiCommentaryClient(
            ObjectMapper mapper,
            @Value("${krikbuzz.commentary.gemini.api-key:}") String apiKey,
            @Value("${krikbuzz.commentary.gemini.model:}") String model,
            @Value("${krikbuzz.commentary.gemini.rpm:0}") int rpm,
            @Value("${krikbuzz.commentary.gemini.rpd:0}") int rpd,
            @Value("${krikbuzz.commentary.gemini.batch-size:6}") int batchSize
    ) {
        this(mapper, apiKey, model, rpm, rpd, batchSize, MODELS_URL);
    }

    GeminiCommentaryClient(
            ObjectMapper mapper, String apiKey, String model, int rpm, int rpd, int batchSize, URI modelsUrl
    ) {
        this.mapper = mapper;
        this.apiKey = apiKey.strip();
        this.batchSize = Math.clamp(batchSize, 1, 48);
        String modelId = model.strip().replaceFirst("^models/", "");
        boolean configured = !this.apiKey.isBlank() && modelId.matches("gemini-[a-zA-Z0-9.-]+")
                && rpm > 0 && rpd > 0;
        this.endpoint = configured ? URI.create(modelsUrl + modelId + ":generateContent") : null;
        this.httpClient = configured ? HttpClient.newBuilder().connectTimeout(TIMEOUT).build() : null;
        this.budget = new LlmRequestBudget(rpm, rpd, System::nanoTime);
    }

    boolean isConfigured() {
        return endpoint != null;
    }

    int batchSize() {
        return batchSize;
    }

    // Called only by the dedicated commentary thread. An empty result keeps the factual lines.
    List<String> generate(List<BallEvent> balls) throws IOException, InterruptedException {
        List<String> facts = balls.stream().map(CommentaryWorker::formatBallFacts).toList();
        JsonNode lines = request(INSTRUCTION, facts, RESPONSE_SCHEMA);
        if (lines == null || !lines.isArray() || lines.size() != balls.size()) {
            return List.of();
        }
        List<String> ordered = new ArrayList<>(Collections.nCopies(balls.size(), null));
        for (JsonNode item : lines) {
            int index = item.path("index").isInt() ? item.path("index").intValue() : -1;
            String line = item.path("line").isTextual() ? item.path("line").textValue().strip() : "";
            if (index < 0 || index >= ordered.size() || ordered.get(index) != null
                    || line.isEmpty() || line.length() > 150 || line.lines().count() != 1) {
                return List.of();
            }
            ordered.set(index, line);
        }
        return ordered;
    }

    List<String> selectHighlights(List<String> facts) throws IOException, InterruptedException {
        JsonNode selection = request("""
                Choose three distinct highlights for a finished cricket innings. Put the most
                important first. Return only a JSON array of three zero-based positions
                from the supplied fact array. Prefer the final score and standout performances.
                """, facts, Map.of("type", "ARRAY", "items", Map.of("type", "INTEGER")));
        if (selection == null || !selection.isArray() || selection.size() != 3) return List.of();
        List<String> highlights = new ArrayList<>(3);
        for (JsonNode item : selection) {
            int index = item.isInt() ? item.intValue() : -1;
            if (index < 0 || index >= facts.size() || highlights.contains(facts.get(index))) return List.of();
            highlights.add(facts.get(index));
        }
        return highlights;
    }

    private JsonNode request(String instruction, List<String> facts, Map<String, Object> schema)
            throws IOException, InterruptedException {
        Long resumeAt = resumeAtNanos;
        if (!isConfigured() || (resumeAt != null && System.nanoTime() - resumeAt < 0) || !budget.tryAcquire()) return null;
        var body = Map.of(
                "systemInstruction", Map.of("parts", List.of(Map.of("text", instruction))),
                "contents", List.of(Map.of("parts", List.of(Map.of("text", mapper.writeValueAsString(facts))))),
                "generationConfig", Map.of("responseMimeType", "application/json", "responseSchema", schema)
        );
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(TIMEOUT)
                .header("Content-Type", "application/json")
                .header("x-goog-api-key", apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                .build();
        var response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        int status = response.statusCode();
        if (status != 200) {
            Duration cooldown = status == 401 || status == 403 || status == 404
                    ? Duration.ofMinutes(15) : Duration.ofMinutes(1);
            resumeAtNanos = System.nanoTime() + cooldown.toNanos();
            log.warn("Gemini enrichment paused for {} seconds after HTTP {}", cooldown.toSeconds(), status);
            return null;
        }
        JsonNode candidate = mapper.readTree(response.body()).path("candidates").path(0);
        if (!"STOP".equals(candidate.path("finishReason").asText())) {
            return null;
        }
        StringBuilder output = new StringBuilder();
        for (JsonNode part : candidate.path("content").path("parts")) {
            if (!part.path("thought").asBoolean()) {
                output.append(part.path("text").asText());
            }
        }
        return mapper.readTree(output.toString());
    }
}
