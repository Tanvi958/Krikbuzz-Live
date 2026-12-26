package com.krikbuzzlive.ai;

import com.krikbuzzlive.match.BallEvent;
import com.krikbuzzlive.match.MatchRepository;
import com.krikbuzzlive.ws.LiveDeliveryHub;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Bounded background worker that generates one short AI commentary line strictly
 * from a committed ball's stored facts. Never blocks ball commits or broadcasts,
 * and sends a separate commentary_updated event outside the ball sequence.
 */
@Component
public class CommentaryWorker {

    private static final Logger log = LoggerFactory.getLogger(CommentaryWorker.class);

    public record CommentaryUpdatedEvent(
            String type,
            String matchId,
            int seq,
            String aiCommentary,
            String aiCommentaryStatus
    ) {
    }

    private final LlmClient llmClient;
    private final GeminiCommentaryClient gemini;
    private final MatchRepository matchRepository;
    private final LiveDeliveryHub deliveryHub;
    private final boolean enabled;
    private final ThreadPoolExecutor executor;
    private final ArrayBlockingQueue<BallEvent> geminiQueue;
    private final Thread geminiThread;

    @Autowired
    public CommentaryWorker(
            LlmClient llmClient,
            MatchRepository matchRepository,
            LiveDeliveryHub deliveryHub,
            GeminiCommentaryClient gemini,
            @Value("${krikbuzz.commentary.enabled:true}") boolean enabled,
            @Value("${krikbuzz.commentary.queue-capacity:64}") int queueCapacity
    ) {
        this.llmClient = llmClient;
        this.gemini = gemini;
        this.matchRepository = matchRepository;
        this.deliveryHub = deliveryHub;
        this.enabled = enabled;
        int safeCapacity = Math.max(1, queueCapacity);
        this.executor = new ThreadPoolExecutor(
                2,
                2,
                30L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(safeCapacity),
                runnable -> {
                    Thread t = new Thread(runnable, "ai-commentary-worker");
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy()
        );
        if (enabled && gemini.isConfigured()) {
            geminiQueue = new ArrayBlockingQueue<>(Math.max(safeCapacity, gemini.batchSize()));
            geminiThread = Thread.ofVirtual().name("gemini-commentary-worker").start(this::consumeGemini);
        } else {
            geminiQueue = null;
            geminiThread = null;
        }
    }

    /**
     * Strictly non-blocking enqueue. Drops AI enrichment if the bounded queue is full
     * so slow LLM responses can never delay live deliveries.
     */
    public boolean enqueue(BallEvent ball) {
        if (!enabled || ball == null) {
            return false;
        }
        if (geminiQueue != null) {
            return geminiQueue.offer(ball);
        }
        if (llmClient.isInteractiveOnly()) {
            return false;
        }
        if (!llmClient.isConfigured()) {
            markUnavailableQuietly(ball.matchId(), ball.seq());
            return false;
        }
        try {
            executor.execute(() -> process(ball));
            return true;
        } catch (RejectedExecutionException ex) {
            log.warn("AI commentary queue full; keeping factual line for match={} seq={}", ball.matchId(), ball.seq());
            markUnavailableQuietly(ball.matchId(), ball.seq());
            return false;
        }
    }

    private void process(BallEvent ball) {
        try {
            String facts = formatBallFacts(ball);
            String line = llmClient.generateCommentary(facts);
            publish(ball, line);
        } catch (Exception ex) {
            log.debug("AI commentary unavailable match={} seq={}: {}", ball.matchId(), ball.seq(), ex.getMessage());
            markUnavailableQuietly(ball.matchId(), ball.seq());
        }
    }

    private void consumeGemini() {
        int batchSize = gemini.batchSize();
        try {
            while (!Thread.currentThread().isInterrupted()) {
                List<BallEvent> batch = new ArrayList<>(batchSize);
                batch.add(geminiQueue.take());
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3L * (batchSize - 1));
                while (batch.size() < batchSize) {
                    BallEvent ball = geminiQueue.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                    if (ball == null) {
                        break;
                    }
                    batch.add(ball);
                }
                publishGeminiBatch(batch);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private void publishGeminiBatch(List<BallEvent> batch) throws InterruptedException {
        List<String> lines;
        try {
            lines = gemini.generate(batch);
        } catch (InterruptedException ex) {
            throw ex;
        } catch (Exception ex) {
            log.debug("Gemini commentary request failed ({})", ex.getClass().getSimpleName());
            return;
        }
        for (int index = 0; index < lines.size(); index++) {
            BallEvent ball = batch.get(index);
            try {
                publish(ball, lines.get(index));
            } catch (RuntimeException ex) {
                log.debug("Gemini commentary update failed match={} seq={}", ball.matchId(), ball.seq());
            }
        }
    }

    private void publish(BallEvent ball, String line) {
        matchRepository.updateAiCommentary(ball.matchId(), ball.seq(), line, "ready");
        deliveryHub.broadcastNotification(
                ball.matchId(),
                new CommentaryUpdatedEvent("commentary_updated", ball.matchId(), ball.seq(), line, "ready")
        );
    }

    private void markUnavailableQuietly(String matchId, int seq) {
        try {
            matchRepository.updateAiCommentary(matchId, seq, null, "unavailable");
        } catch (Exception ex) {
            log.debug("Failed to persist commentary status match={} seq={}: {}", matchId, seq, ex.getMessage());
        }
    }

    static String formatBallFacts(BallEvent ball) {
        return """
                Innings: %d
                Over: %s
                Batting team: %s
                Bowling team: %s
                Batsman: %s
                Bowler: %s
                Runs on ball: %d (bat runs: %d, extra runs: %d, extra type: %s)
                Legal ball: %s
                Wicket: %s (type: %s)
                Score after ball: %d/%d in %s overs
                """.formatted(
                ball.innings(),
                ball.overLabel(),
                ball.battingTeam(),
                ball.bowlingTeam(),
                ball.batsman(),
                ball.bowler(),
                ball.runs(),
                ball.batRuns(),
                ball.extraRuns(),
                ball.extraType() == null ? "none" : ball.extraType(),
                ball.legalBall(),
                ball.wicket(),
                ball.wicketType() == null ? "none" : ball.wicketType(),
                ball.totalRuns(),
                ball.totalWickets(),
                ball.overs()
        );
    }

    @PreDestroy
    public void shutdown() {
        if (geminiThread != null) {
            geminiThread.interrupt();
        }
        executor.shutdownNow();
    }
}
