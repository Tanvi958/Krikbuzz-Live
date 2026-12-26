package com.krikbuzzlive.ai;

import com.krikbuzzlive.match.BallEvent;
import com.krikbuzzlive.match.MatchRepository;
import com.krikbuzzlive.ws.LiveDeliveryHub;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

@Service
public class InningsSummaryService {
    private static final Logger log = LoggerFactory.getLogger(InningsSummaryService.class);
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(8), Thread.ofVirtual().name("innings-summary").factory());
    private final InningsSummaryRepository repository;
    private final MatchRepository matches;
    private final GeminiCommentaryClient gemini;
    private final LiveDeliveryHub hub;
    private final String demoId;

    InningsSummaryService(InningsSummaryRepository repository, MatchRepository matches, GeminiCommentaryClient gemini,
            LiveDeliveryHub hub, @Value("${krikbuzz.generator.match-id:demo}") String demoId) {
        this.repository = repository;
        this.matches = matches;
        this.gemini = gemini;
        this.hub = hub;
        this.demoId = demoId;
    }

    @EventListener(ApplicationReadyEvent.class)
    void summarizeLastCompletedInnings() {
        submit(() -> repository.latestCompletedInnings(demoId).ifPresent(innings -> summarize(demoId, innings)));
    }

    public void enqueue(String matchId, int innings) {
        submit(() -> summarize(matchId, innings));
    }

    private void submit(Runnable task) {
        try {
            worker.execute(() -> {
                try {
                    task.run();
                } catch (RuntimeException ex) {
                    log.warn("Could not save innings summary ({})", ex.getClass().getSimpleName());
                }
            });
        } catch (RejectedExecutionException ex) {
            log.warn("Innings summary queue unavailable");
        }
    }

    private void summarize(String matchId, int innings) {
        if (repository.latest(matchId).filter(summary -> summary.innings() >= innings).isPresent()) return;
        List<BallEvent> balls = matches.findInningsBalls(matchId, innings);
        if (balls.isEmpty()) return;
        BallEvent last = balls.getLast();
        var facts = highlightCandidates(balls, matches.findTopScorer(matchId, innings).orElse(null));
        var fallback = new InningsSummaryRepository.Summary(matchId, innings, last.battingTeam(), last.seq(),
                "facts", List.copyOf(facts.subList(0, 3)));
        if (!repository.insert(fallback)) return;
        publish(fallback);

        try {
            List<String> highlights = gemini.selectHighlights(facts);
            if (highlights.isEmpty()) return;
            var selected = new InningsSummaryRepository.Summary(matchId, innings, last.battingTeam(), last.seq(),
                    "gemini", highlights);
            repository.updateHighlights(selected);
            publish(selected);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            log.debug("Innings AI unavailable ({})", ex.getClass().getSimpleName());
        }
    }

    private void publish(InningsSummaryRepository.Summary summary) {
        hub.broadcastNotification(summary.matchId(), Map.of("type", "innings_summary", "summary", summary));
    }

    static List<String> highlightCandidates(List<BallEvent> balls, MatchRepository.TopScorerStat scorer) {
        BallEvent last = balls.getLast();
        long fours = balls.stream().filter(ball -> ball.batRuns() == 4).count();
        long sixes = balls.stream().filter(ball -> ball.batRuns() == 6).count();
        int extras = balls.stream().mapToInt(BallEvent::extraRuns).sum();
        var bestOver = balls.stream().collect(Collectors.groupingBy(BallEvent::overNumber,
                Collectors.summingInt(BallEvent::runs))).entrySet().stream()
                .max(Comparator.<Map.Entry<Integer, Integer>, Integer>comparing(Map.Entry::getValue)
                        .thenComparing(Map.Entry::getKey, Comparator.reverseOrder()))
                .orElseThrow();
        List<String> facts = new ArrayList<>();
        facts.add("%s finished on %d/%d after %s overs.".formatted(
                last.battingTeam(), last.totalRuns(), last.totalWickets(), last.overs()));
        if (scorer != null) facts.add("%s top-scored with %d runs.".formatted(scorer.batsman(), scorer.batRuns()));
        facts.add("Over %d was the highest-scoring, with %d runs including extras."
                .formatted(bestOver.getKey() + 1, bestOver.getValue()));
        facts.add("The batting side hit %d fours and %d sixes.".formatted(fours, sixes));
        facts.add("Extras contributed %d runs.".formatted(extras));
        return facts;
    }

    @PreDestroy
    void stop() {
        worker.shutdownNow();
    }
}
