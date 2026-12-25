package com.krikbuzzlive.prediction;

public record LeaderboardEntry(
        int rank,
        long userId,
        String displayName,
        int points,
        int predictionsScored,
        int exactHits,
        int adjacentHits
) {
}
