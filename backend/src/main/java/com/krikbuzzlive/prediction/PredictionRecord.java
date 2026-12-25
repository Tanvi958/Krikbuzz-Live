package com.krikbuzzlive.prediction;

import java.time.Instant;

public record PredictionRecord(
        long id,
        long userId,
        String matchId,
        int innings,
        int over,
        String bucket,
        String status,
        Integer actualRuns,
        String actualBucket,
        int pointsAwarded,
        Instant createdAt,
        Instant scoredAt
) {
}
