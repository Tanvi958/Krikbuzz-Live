package com.krikbuzzlive.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.krikbuzzlive.auth.UserView;
import com.krikbuzzlive.match.BallEvent;
import com.krikbuzzlive.match.MatchRepository;
import com.krikbuzzlive.match.ScoringEngine;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

@ExtendWith(MockitoExtension.class)
class PredictionServiceTest {

    @Mock
    private MatchRepository matchRepository;

    @Mock
    private PredictionRepository predictionRepository;

    @Mock
    private TransactionTemplate transactionTemplate;

    private PredictionService predictionService;

    private final UserView fan = new UserView(7L, "fan@example.com", "Fan One", "fan");

    @BeforeEach
    void setUp() {
        predictionService = new PredictionService(matchRepository, predictionRepository, transactionTemplate);
    }

    private void stubExecuteInline() {
        doAnswer(invocation -> {
            TransactionCallback<?> cb = invocation.getArgument(0);
            TransactionStatus status = new SimpleTransactionStatus();
            return cb.doInTransaction(status);
        }).when(transactionTemplate).execute(any());
    }

    @Test
    void locksOverAfterFirstDeliveryEvenWhenItWasAWide() {
        stubExecuteInline();
        // legalBalls is still 0, but a wide delivery already exists in over 0!
        ScoringEngine.MatchState lockedState = new ScoringEngine.MatchState(
                "demo", "India", "Australia", 20, 1, 1, 1, 0, 0
        );
        when(matchRepository.findMatchForUpdate("demo")).thenReturn(Optional.of(lockedState));
        when(predictionRepository.hasDeliveryInOver("demo", 1, 0)).thenReturn(true);

        PredictionService.PredictionConflictException ex = assertThrows(
                PredictionService.PredictionConflictException.class,
                () -> predictionService.submitPrediction(fan, "demo", 1, 0, "6-10")
        );
        assertTrue(ex.getMessage().toLowerCase().contains("locked"));
        verify(matchRepository).findMatchForUpdate("demo");
        verify(predictionRepository, never()).insert(any(Long.class), any(), anyInt(), anyInt(), any());
    }

    @Test
    void allowsUpcomingOverWhileCurrentOverIsInProgress() {
        stubExecuteInline();
        ScoringEngine.MatchState lockedState = new ScoringEngine.MatchState(
                "demo", "India", "Australia", 20, 1, 2, 5, 0, 2
        );
        PredictionRecord expected = new PredictionRecord(
                10L, fan.id(), "demo", 1, 1, "6-10", "pending", null, null, 0, Instant.EPOCH, null
        );
        when(matchRepository.findMatchForUpdate("demo")).thenReturn(Optional.of(lockedState));
        when(predictionRepository.hasDeliveryInOver("demo", 1, 1)).thenReturn(false);
        when(predictionRepository.insert(fan.id(), "demo", 1, 1, "6-10")).thenReturn(expected);

        PredictionRecord saved = predictionService.submitPrediction(fan, "demo", 1, 1, "6-10");
        assertEquals(expected, saved);
    }

    @Test
    void mapsDuplicateKeyConstraintToConflict() {
        stubExecuteInline();
        ScoringEngine.MatchState lockedState = new ScoringEngine.MatchState(
                "demo", "India", "Australia", 20, 1, 1, 1, 0, 1
        );
        when(matchRepository.findMatchForUpdate("demo")).thenReturn(Optional.of(lockedState));
        when(predictionRepository.hasDeliveryInOver("demo", 1, 1)).thenReturn(false);
        when(predictionRepository.insert(fan.id(), "demo", 1, 1, "0-5"))
                .thenThrow(new DuplicateKeyException("duplicate key"));

        PredictionService.PredictionConflictException ex = assertThrows(
                PredictionService.PredictionConflictException.class,
                () -> predictionService.submitPrediction(fan, "demo", 1, 1, "0-5")
        );
        assertTrue(ex.getMessage().toLowerCase().contains("already submitted"));
    }

    @Test
    void scoresCompletedOverOnceIncludingExtras() {
        BallEvent sixthLegalBall = new BallEvent(
                "ball", "demo", 7, 1, 0, 6, "1.0", "India", "Australia",
                1, 1, 0, null, true, false, null, "R. Sharma", "M. Starc",
                "Single", 9, 0, 6, "1.0", 9.0, Instant.EPOCH
        );
        PredictionRecord exact = new PredictionRecord(
                1L, 10L, "demo", 1, 0, "6-10", "pending", null, null, 0, Instant.EPOCH, null
        );
        PredictionRecord adj = new PredictionRecord(
                2L, 11L, "demo", 1, 0, "11+", "pending", null, null, 0, Instant.EPOCH, null
        );
        // Includes wides/no-balls -> total runs in over = 9 (bucket 6-10).
        when(predictionRepository.sumRunsInOver("demo", 1, 0)).thenReturn(9);
        when(predictionRepository.findPendingForOver("demo", 1, 0)).thenReturn(List.of(exact, adj));
        when(predictionRepository.markScored(1L, 9, "6-10", 10, Instant.EPOCH)).thenReturn(1);
        when(predictionRepository.markScored(2L, 9, "6-10", 3, Instant.EPOCH)).thenReturn(1);

        Optional<PredictionService.LeaderboardUpdateEvent> update =
                predictionService.settleAfterCommittedBall(sixthLegalBall, 20, Instant.EPOCH);

        assertTrue(update.isPresent());
        assertEquals("scored", update.get().reason());
        assertEquals(9, update.get().actualRuns());
        assertEquals("6-10", update.get().actualBucket());
        verify(predictionRepository).markScored(1L, 9, "6-10", 10, Instant.EPOCH);
        verify(predictionRepository).markScored(2L, 9, "6-10", 3, Instant.EPOCH);
    }

    @Test
    void voidsPartialOverAndFutureOversWhenInningsEndsMidOver() {
        // 10th wicket falls on ball 4.2 (legalBalls = 26 -> not divisible by 6).
        BallEvent lastWicket = new BallEvent(
                "ball", "demo", 28, 1, 4, 2, "4.2", "India", "Australia",
                0, 0, 0, null, true, true, "bowled", "A. Singh", "P. Cummins",
                "All out!", 45, 10, 26, "4.2", 10.38, Instant.EPOCH
        );
        PredictionRecord partialPick = new PredictionRecord(
                20L, 10L, "demo", 1, 4, "6-10", "pending", null, null, 0, Instant.EPOCH, null
        );
        PredictionRecord futurePick = new PredictionRecord(
                21L, 11L, "demo", 1, 5, "0-5", "pending", null, null, 0, Instant.EPOCH, null
        );

        when(predictionRepository.sumRunsInOver("demo", 1, 4)).thenReturn(3);
        when(predictionRepository.findPendingForOver("demo", 1, 4)).thenReturn(List.of(partialPick));
        when(predictionRepository.findPendingAfterOver("demo", 1, 4)).thenReturn(List.of(futurePick));
        when(predictionRepository.markVoid(20L, 3, Instant.EPOCH)).thenReturn(1);
        when(predictionRepository.markVoid(21L, null, Instant.EPOCH)).thenReturn(1);

        Optional<PredictionService.LeaderboardUpdateEvent> update =
                predictionService.settleAfterCommittedBall(lastWicket, 20, Instant.EPOCH);

        assertTrue(update.isPresent());
        assertEquals("voided", update.get().reason());
        verify(predictionRepository).markVoid(eq(20L), eq(3), eq(Instant.EPOCH));
        verify(predictionRepository).markVoid(eq(21L), eq(null), eq(Instant.EPOCH));
        verify(predictionRepository, never()).markScored(any(Long.class), anyInt(), any(), anyInt(), any());
    }

    @Test
    void scoresFinalOverWhenTenthWicketFallsOnSixthLegalBallAndVoidsFutureOvers() {
        BallEvent allOutEndOfOver = new BallEvent(
                "ball", "demo", 30, 1, 4, 6, "5.0", "India", "Australia",
                0, 0, 0, null, true, true, "caught", "A. Singh", "P. Cummins",
                "All out!", 50, 10, 30, "5.0", 10.0, Instant.EPOCH
        );
        PredictionRecord finalOverPick = new PredictionRecord(
                30L, 10L, "demo", 1, 4, "11+", "pending", null, null, 0, Instant.EPOCH, null
        );
        PredictionRecord futurePick = new PredictionRecord(
                31L, 11L, "demo", 1, 5, "0-5", "pending", null, null, 0, Instant.EPOCH, null
        );

        when(predictionRepository.sumRunsInOver("demo", 1, 4)).thenReturn(12);
        when(predictionRepository.findPendingForOver("demo", 1, 4)).thenReturn(List.of(finalOverPick));
        when(predictionRepository.findPendingAfterOver("demo", 1, 4)).thenReturn(List.of(futurePick));
        when(predictionRepository.markScored(30L, 12, "11+", 10, Instant.EPOCH)).thenReturn(1);
        when(predictionRepository.markVoid(31L, null, Instant.EPOCH)).thenReturn(1);

        Optional<PredictionService.LeaderboardUpdateEvent> update =
                predictionService.settleAfterCommittedBall(allOutEndOfOver, 20, Instant.EPOCH);

        assertTrue(update.isPresent());
        assertEquals("scored", update.get().reason());
        verify(predictionRepository).markScored(30L, 12, "11+", 10, Instant.EPOCH);
        verify(predictionRepository).markVoid(31L, null, Instant.EPOCH);
    }
}
