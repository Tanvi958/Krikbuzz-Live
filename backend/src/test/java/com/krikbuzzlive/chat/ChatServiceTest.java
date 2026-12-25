package com.krikbuzzlive.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.krikbuzzlive.ai.LlmClient;
import com.krikbuzzlive.auth.UserView;
import com.krikbuzzlive.match.MatchRepository;
import com.krikbuzzlive.ws.LiveDeliveryHub;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ChatServiceTest {

    @Mock
    private MatchRepository matchRepository;

    @Mock
    private ChatRepository chatRepository;

    @Mock
    private LlmClient llmClient;

    @Mock
    private LiveDeliveryHub deliveryHub;

    private final UserView fan = new UserView(11L, "fan@example.com", "Fan Eleven", "fan");

    @Test
    void abusiveMessageIsBlockedAndNeverStoredOrBroadcast() {
        ChatService service = new ChatService(
                matchRepository, chatRepository, new ChatRateLimiter(5, 10_000), llmClient, deliveryHub
        );
        when(matchRepository.existsById("demo")).thenReturn(true);
        when(llmClient.moderateChat("bad words")).thenReturn(LlmClient.ModerationDecision.BLOCK);

        assertThrows(ChatService.ModerationBlockedException.class,
                () -> service.postMessage(fan, "demo", "bad words"));

        verify(chatRepository, never()).insert(any(), anyLong(), any(), any());
        verify(deliveryHub, never()).broadcastNotification(any(), any());
    }

    @Test
    void moderationOutageThrowsRetryableErrorAndNeverPublishes() {
        ChatService service = new ChatService(
                matchRepository, chatRepository, new ChatRateLimiter(5, 10_000), llmClient, deliveryHub
        );
        when(matchRepository.existsById("demo")).thenReturn(true);
        when(llmClient.moderateChat("hello team"))
                .thenThrow(new LlmClient.LlmUnavailableException("timeout"));

        assertThrows(ChatService.ModerationUnavailableException.class,
                () -> service.postMessage(fan, "demo", "hello team"));

        verify(chatRepository, never()).insert(any(), anyLong(), any(), any());
        verify(deliveryHub, never()).broadcastNotification(any(), any());
    }

    @Test
    void parallelRequestsCannotBypassFivePerTenSecondsRateLimit() throws Exception {
        ChatService service = new ChatService(
                matchRepository, chatRepository, new ChatRateLimiter(5, 10_000), llmClient, deliveryHub
        );
        when(matchRepository.existsById("demo")).thenReturn(true);
        when(llmClient.moderateChat(any())).thenReturn(LlmClient.ModerationDecision.ALLOW);
        AtomicInteger idSeq = new AtomicInteger(1);
        when(chatRepository.insert(any(), anyLong(), any(), any())).thenAnswer(inv ->
                new ChatMessage("chat", idSeq.getAndIncrement(), "demo", fan.id(), fan.displayName(), inv.getArgument(3), Instant.now())
        );

        int totalThreads = 10;
        CountDownLatch ready = new CountDownLatch(totalThreads);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger allowed = new AtomicInteger();
        AtomicInteger limited = new AtomicInteger();

        try (ExecutorService pool = Executors.newFixedThreadPool(totalThreads)) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < totalThreads; i++) {
                final int idx = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        go.await(5, TimeUnit.SECONDS);
                        service.postMessage(fan, "demo", "Go team #" + idx);
                        allowed.incrementAndGet();
                    } catch (ChatService.RateLimitExceededException ex) {
                        limited.incrementAndGet();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }));
            }
            ready.await(5, TimeUnit.SECONDS);
            go.countDown();
            for (Future<?> f : futures) {
                f.get(5, TimeUnit.SECONDS);
            }
        }

        assertEquals(5, allowed.get(), "Exactly 5 concurrent posts should succeed");
        assertEquals(5, limited.get(), "Remaining 5 concurrent posts must be rate-limited (429)");
        verify(chatRepository, times(5)).insert(any(), anyLong(), any(), any());
        verify(deliveryHub, times(5)).broadcastNotification(any(), any());
    }
}
