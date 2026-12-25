package com.krikbuzzlive.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.krikbuzzlive.match.BallEvent;
import com.krikbuzzlive.match.MatchRepository;
import com.krikbuzzlive.ws.LiveDeliveryHub;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class CommentaryWorkerTest {

    @Mock
    private LlmClient llmClient;

    @Mock
    private MatchRepository matchRepository;

    @Mock
    private LiveDeliveryHub deliveryHub;

    @Test
    void slowLlmDoesNotBlockEnqueueAndPublishesSeparateUpdateKeyedBySeq() throws Exception {
        CountDownLatch llmEntered = new CountDownLatch(1);
        CountDownLatch releaseLlm = new CountDownLatch(1);
        CountDownLatch broadcastDone = new CountDownLatch(1);

        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.generateCommentary(any())).thenAnswer(inv -> {
            llmEntered.countDown();
            releaseLlm.await(5, TimeUnit.SECONDS);
            return "Crisp drive through cover for four off Starc.";
        });
        org.mockito.Mockito.doAnswer(inv -> {
            broadcastDone.countDown();
            return null;
        }).when(deliveryHub).broadcastNotification(eq("demo"), any());

        CommentaryWorker worker = new CommentaryWorker(llmClient, matchRepository, deliveryHub, true, 8);
        try {
            BallEvent ball = new BallEvent(
                    "ball", "demo", 7, 1, 1, 1, "1.1", "India", "Australia",
                    4, 4, 0, null, true, false, null, "R. Sharma", "M. Starc",
                    "FOUR!", 12, 0, 7, "1.1", 10.29, Instant.EPOCH
            );

            long startNanos = System.nanoTime();
            boolean accepted = worker.enqueue(ball);
            long enqueueMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

            assertTrue(accepted);
            assertTrue(enqueueMs < 50, "Enqueue must be non-blocking (took " + enqueueMs + "ms)");
            assertTrue(llmEntered.await(3, TimeUnit.SECONDS));

            // Ball commit/broadcast already finished while LLM is still blocked.
            releaseLlm.countDown();
            assertTrue(broadcastDone.await(3, TimeUnit.SECONDS));

            verify(matchRepository).updateAiCommentary(
                    "demo", 7, "Crisp drive through cover for four off Starc.", "ready"
            );
            ArgumentCaptor<CommentaryWorker.CommentaryUpdatedEvent> captor =
                    ArgumentCaptor.forClass(CommentaryWorker.CommentaryUpdatedEvent.class);
            verify(deliveryHub).broadcastNotification(eq("demo"), captor.capture());
            assertEquals("commentary_updated", captor.getValue().type());
            assertEquals(7, captor.getValue().seq());
            assertEquals("ready", captor.getValue().aiCommentaryStatus());
        } finally {
            worker.shutdown();
        }
    }
}
