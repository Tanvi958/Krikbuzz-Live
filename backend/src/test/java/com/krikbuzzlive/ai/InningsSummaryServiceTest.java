package com.krikbuzzlive.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.krikbuzzlive.match.MatchRepository;
import com.krikbuzzlive.ws.LiveDeliveryHub;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class InningsSummaryServiceTest {
    @Test
    void savesThreeFactsBeforeTheAiSelectionAndBroadcastsBothVersions() throws Exception {
        var repository = mock(InningsSummaryRepository.class);
        var matches = mock(MatchRepository.class);
        var gemini = mock(GeminiCommentaryClient.class);
        var hub = mock(LiveDeliveryHub.class);
        var events = new LinkedBlockingQueue<InningsSummaryRepository.Summary>();
        when(repository.latest("demo")).thenReturn(Optional.empty());
        when(repository.insert(any())).thenReturn(true);
        when(matches.findInningsBalls("demo", 1))
                .thenReturn(List.of(CommentaryWorkerTest.ball(7), CommentaryWorkerTest.ball(8)));
        when(matches.findTopScorer("demo", 1)).thenReturn(Optional.of(new MatchRepository.TopScorerStat("R. Sharma", 8, 2)));
        when(gemini.selectHighlights(any())).thenAnswer(invocation -> {
            List<String> facts = invocation.getArgument(0);
            return List.of(facts.get(1), facts.get(0), facts.get(3));
        });
        doAnswer(invocation -> {
            Map<?, ?> event = invocation.getArgument(1);
            assertEquals("innings_summary", event.get("type"));
            events.add((InningsSummaryRepository.Summary) event.get("summary"));
            return null;
        }).when(hub).broadcastNotification(eq("demo"), any());

        var service = new InningsSummaryService(repository, matches, gemini, hub, "demo");
        try {
            service.enqueue("demo", 1);
            var fallback = events.poll(3, TimeUnit.SECONDS);
            assertNotNull(fallback);
            assertEquals("facts", fallback.source());
            assertEquals(3, fallback.highlights().size());
            assertEquals("India finished on 12/0 after 1.1 overs.", fallback.highlights().getFirst());
            var enhanced = events.poll(3, TimeUnit.SECONDS);
            assertNotNull(enhanced);
            assertEquals("gemini", enhanced.source());
            assertEquals(List.of("R. Sharma top-scored with 8 runs.", fallback.highlights().getFirst(),
                    "The batting side hit 2 fours and 0 sixes."), enhanced.highlights());
            verify(repository).updateHighlights(enhanced);
        } finally {
            service.stop();
        }
    }
}
