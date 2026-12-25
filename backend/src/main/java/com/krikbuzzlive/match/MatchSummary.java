package com.krikbuzzlive.match;

import java.time.Instant;

public record MatchSummary(
        String id,
        String title,
        String teamBatting,
        String teamBowling,
        String venue,
        String status,
        int oversLimit,
        int currentInnings,
        int lastSeq,
        int runs,
        int wickets,
        int legalBalls,
        String overs,
        double runRate,
        int openPredictionInnings,
        int openPredictionOver,
        Instant updatedAt
) {
}
