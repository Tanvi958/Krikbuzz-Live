package com.krikbuzzlive.match;

import java.time.Instant;

public record BallEvent(
        String type,
        String matchId,
        int seq,
        int innings,
        int overNumber,
        int ballInOver,
        String overLabel,
        String battingTeam,
        String bowlingTeam,
        int runs,
        int batRuns,
        int extraRuns,
        String extraType,
        boolean legalBall,
        boolean wicket,
        String wicketType,
        String batsman,
        String bowler,
        String commentary,
        int totalRuns,
        int totalWickets,
        int totalLegalBalls,
        String overs,
        double runRate,
        Instant createdAt,
        String aiCommentary,
        String aiCommentaryStatus
) {
    public static final String TYPE_BALL = "ball";

    public BallEvent(
            String type,
            String matchId,
            int seq,
            int innings,
            int overNumber,
            int ballInOver,
            String overLabel,
            String battingTeam,
            String bowlingTeam,
            int runs,
            int batRuns,
            int extraRuns,
            String extraType,
            boolean legalBall,
            boolean wicket,
            String wicketType,
            String batsman,
            String bowler,
            String commentary,
            int totalRuns,
            int totalWickets,
            int totalLegalBalls,
            String overs,
            double runRate,
            Instant createdAt
    ) {
        this(
                type, matchId, seq, innings, overNumber, ballInOver, overLabel,
                battingTeam, bowlingTeam, runs, batRuns, extraRuns, extraType,
                legalBall, wicket, wicketType, batsman, bowler, commentary,
                totalRuns, totalWickets, totalLegalBalls, overs, runRate, createdAt,
                null, "pending"
        );
    }
}
