package com.krikbuzzlive.prediction;

import java.util.List;

public final class PredictionScoring {

    public static final String BUCKET_LOW = "0-5";
    public static final String BUCKET_MID = "6-10";
    public static final String BUCKET_HIGH = "11+";
    public static final List<String> VALID_BUCKETS = List.of(BUCKET_LOW, BUCKET_MID, BUCKET_HIGH);

    public static final int POINTS_EXACT = 10;
    public static final int POINTS_ADJACENT = 3;
    public static final int POINTS_MISS = 0;

    private PredictionScoring() {
    }

    public record ScoringResult(String actualBucket, int points) {
    }

    public static boolean isValidBucket(String bucket) {
        return bucket != null && VALID_BUCKETS.contains(bucket);
    }

    public static String bucketForRuns(int runs) {
        if (runs <= 5) {
            return BUCKET_LOW;
        }
        if (runs <= 10) {
            return BUCKET_MID;
        }
        return BUCKET_HIGH;
    }

    public static ScoringResult score(String predictedBucket, int actualRuns) {
        String actualBucket = bucketForRuns(actualRuns);
        int predIdx = VALID_BUCKETS.indexOf(predictedBucket);
        int actualIdx = VALID_BUCKETS.indexOf(actualBucket);
        if (predIdx < 0 || actualIdx < 0) {
            return new ScoringResult(actualBucket, POINTS_MISS);
        }
        int diff = Math.abs(predIdx - actualIdx);
        int points = switch (diff) {
            case 0 -> POINTS_EXACT;
            case 1 -> POINTS_ADJACENT;
            default -> POINTS_MISS;
        };
        return new ScoringResult(actualBucket, points);
    }
}
