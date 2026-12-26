package com.krikbuzzlive.ai;

import com.krikbuzzlive.match.BallEvent;
import com.krikbuzzlive.match.MatchRepository;
import com.krikbuzzlive.ws.LiveDeliveryHub;
import jakarta.annotation.PreDestroy;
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
    private final MatchRepository matchRepository;
    private final LiveDeliveryHub deliveryHub;
    private final boolean enabled;
    private final ThreadPoolExecutor executor;

    @Autowired
    public CommentaryWorker(
            LlmClient llmClient,
            MatchRepository matchRepository,
            LiveDeliveryHub deliveryHub,
            @Value("${krikbuzz.commentary.enabled:true}") boolean enabled,
            @Value("${krikbuzz.commentary.queue-capacity:64}") int queueCapacity
    ) {
        this.llmClient = llmClient;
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
    }

    /**
     * Strictly non-blocking enqueue. Drops AI enrichment if the bounded queue is full
     * so slow LLM responses can never delay live deliveries.
     */
    public boolean enqueue(BallEvent ball) {
        if (!enabled || ball == null || llmClient.isInteractiveOnly()) {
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
            matchRepository.updateAiCommentary(ball.matchId(), ball.seq(), line, "ready");
            deliveryHub.broadcastNotification(
                    ball.matchId(),
                    new CommentaryUpdatedEvent("commentary_updated", ball.matchId(), ball.seq(), line, "ready")
            );
        } catch (Exception ex) {
            log.debug("AI commentary unavailable match={} seq={}: {}", ball.matchId(), ball.seq(), ex.getMessage());
            markUnavailableQuietly(ball.matchId(), ball.seq());
        }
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
        executor.shutdownNow();
    }
}
