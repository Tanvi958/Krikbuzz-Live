package com.krikbuzzlive.push;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.krikbuzzlive.match.BallEvent;
import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class WicketPushService {
    private static final Logger log = LoggerFactory.getLogger(WicketPushService.class);
    private static final int SEND_BATCH_SIZE = 16;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16), Thread.ofVirtual().name("wicket-alerts").factory());
    private final PushSubscriptionRepository repository;
    private final WebPushTransport transport;
    private final ObjectMapper mapper;

    WicketPushService(PushSubscriptionRepository repository, WebPushTransport transport, ObjectMapper mapper) {
        this.repository = repository;
        this.transport = transport;
        this.mapper = mapper;
    }

    public void enqueue(BallEvent ball) {
        if (!ball.wicket() || transport.publicKey().isEmpty()) return;
        try {
            worker.execute(() -> sendAlert(ball));
        } catch (RejectedExecutionException ex) {
            log.warn("Wicket alert queue full for match {} at sequence {}", ball.matchId(), ball.seq());
        }
    }

    private void sendAlert(BallEvent ball) {
        try {
            String body = "%s lose a wicket. %d/%d after %s overs."
                    .formatted(ball.battingTeam(), ball.totalRuns(), ball.totalWickets(), ball.overs());
            byte[] payload = mapper.writeValueAsBytes(Map.of(
                    "title", "Wicket! · Krikbuzz Live", "body", body,
                    "tag", "wicket-" + ball.matchId() + "-" + ball.seq()
            ));
            long afterId = 0;
            Map<Integer, Integer> attemptsByStatus = new HashMap<>();
            while (Instant.now().isBefore(ball.createdAt().plusSeconds(60)) && !Thread.currentThread().isInterrupted()) {
                List<PushSubscriptionRepository.Subscription> subscriptions =
                        repository.nextBatch(ball.matchId(), afterId, SEND_BATCH_SIZE);
                if (subscriptions.isEmpty()) break;
                var sends = subscriptions.stream().map(subscription ->
                        transport.send(subscription, payload).exceptionally(ex -> 0)).toList();
                CompletableFuture.allOf(sends.toArray(CompletableFuture[]::new)).get();
                for (int index = 0; index < subscriptions.size(); index++) {
                    int status = sends.get(index).join();
                    attemptsByStatus.merge(status, 1, Integer::sum);
                    if (status == 404 || status == 410) repository.removeExpired(subscriptions.get(index));
                }
                if (subscriptions.size() < SEND_BATCH_SIZE) break;
                afterId = subscriptions.getLast().id();
            }
            if (!attemptsByStatus.isEmpty()) {
                log.info("Wicket push match={} seq={} provider status counts={} (0 = request failed)",
                        ball.matchId(), ball.seq(), attemptsByStatus);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            log.warn("Wicket alert batch failed for match {} ({})", ball.matchId(), ex.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void stop() {
        worker.shutdownNow();
    }
}
