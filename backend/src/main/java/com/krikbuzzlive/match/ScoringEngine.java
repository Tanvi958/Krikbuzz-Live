package com.krikbuzzlive.match;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;

public final class ScoringEngine {

    private static final List<String> INDIA_BATTERS = List.of(
            "R. Sharma", "Y. Jaiswal", "V. Kohli", "S. Yadav", "R. Pant", "H. Pandya",
            "R. Jadeja", "A. Patel", "J. Bumrah", "M. Siraj", "A. Singh"
    );
    private static final List<String> AUS_BATTERS = List.of(
            "T. Head", "M. Marsh", "S. Smith", "M. Labuschagne", "G. Maxwell", "J. Inglis",
            "P. Cummins", "M. Starc", "A. Zampa", "J. Hazlewood", "N. Ellis"
    );
    private static final List<String> INDIA_BOWLERS = List.of(
            "J. Bumrah", "M. Siraj", "A. Singh", "H. Pandya", "R. Jadeja", "A. Patel"
    );
    private static final List<String> AUS_BOWLERS = List.of(
            "M. Starc", "P. Cummins", "J. Hazlewood", "A. Zampa", "G. Maxwell", "M. Marsh"
    );
    private static final List<String> WICKET_TYPES = List.of("bowled", "caught", "lbw", "run_out");

    private ScoringEngine() {
    }

    public record MatchState(
            String id,
            String teamBatting,
            String teamBowling,
            int oversLimit,
            int currentInnings,
            int lastSeq,
            int inningsRuns,
            int inningsWickets,
            int inningsLegalBalls
    ) {
    }

    public record DeliveryOutcome(
            int batRuns,
            int extraRuns,
            String extraType,
            boolean legalBall,
            boolean wicket,
            String wicketType,
            String commentary
    ) {
        public int totalRuns() {
            return batRuns + extraRuns;
        }
    }

    public record ComputedDelivery(
            BallEvent ball,
            MatchState nextState
    ) {
    }

    public static String formatOvers(int legalBalls) {
        return (legalBalls / 6) + "." + (legalBalls % 6);
    }

    public static double calculateRunRate(int runs, int legalBalls) {
        if (legalBalls <= 0) {
            return 0.0;
        }
        return BigDecimal.valueOf(runs)
                .multiply(BigDecimal.valueOf(6))
                .divide(BigDecimal.valueOf(legalBalls), 2, RoundingMode.HALF_UP)
                .doubleValue();
    }

    public static boolean isInningsComplete(MatchState state) {
        return state.inningsWickets() >= 10 || state.inningsLegalBalls() >= state.oversLimit() * 6;
    }

    public static MatchState normalizeForNextBall(MatchState state) {
        if (!isInningsComplete(state)) {
            return state;
        }
        // Loop indefinitely into the next innings while strictly preserving lastSeq.
        return new MatchState(
                state.id(),
                state.teamBowling(),
                state.teamBatting(),
                state.oversLimit(),
                state.currentInnings() + 1,
                state.lastSeq(),
                0,
                0,
                0
        );
    }

    public static ComputedDelivery applyDelivery(MatchState current, DeliveryOutcome outcome, Instant timestamp) {
        MatchState state = normalizeForNextBall(current);

        int nextSeq = state.lastSeq() + 1;
        int nextRuns = state.inningsRuns() + outcome.totalRuns();
        int nextWickets = state.inningsWickets() + (outcome.wicket() ? 1 : 0);
        int nextLegalBalls = state.inningsLegalBalls() + (outcome.legalBall() ? 1 : 0);

        // Over number (0-indexed) and ball number within over for display.
        int overNumber = state.inningsLegalBalls() / 6;
        int ballInOver = outcome.legalBall()
                ? (state.inningsLegalBalls() % 6) + 1
                : (state.inningsLegalBalls() % 6);
        String overLabel = outcome.legalBall()
                ? formatOvers(nextLegalBalls)
                : formatOvers(state.inningsLegalBalls());

        List<String> batters = "India".equalsIgnoreCase(state.teamBatting()) ? INDIA_BATTERS : AUS_BATTERS;
        List<String> bowlers = "India".equalsIgnoreCase(state.teamBowling()) ? INDIA_BOWLERS : AUS_BOWLERS;
        String batsman = batters.get(Math.min(state.inningsWickets(), batters.size() - 1));
        String bowler = bowlers.get(overNumber % bowlers.size());

        String overs = formatOvers(nextLegalBalls);
        double runRate = calculateRunRate(nextRuns, nextLegalBalls);

        String commentary = outcome.commentary() != null && !outcome.commentary().isBlank()
                ? outcome.commentary()
                : buildCommentary(batsman, bowler, outcome);

        BallEvent ball = new BallEvent(
                BallEvent.TYPE_BALL,
                state.id(),
                nextSeq,
                state.currentInnings(),
                overNumber,
                ballInOver,
                overLabel,
                state.teamBatting(),
                state.teamBowling(),
                outcome.totalRuns(),
                outcome.batRuns(),
                outcome.extraRuns(),
                outcome.extraType(),
                outcome.legalBall(),
                outcome.wicket(),
                outcome.wicketType(),
                batsman,
                bowler,
                commentary,
                nextRuns,
                nextWickets,
                nextLegalBalls,
                overs,
                runRate,
                timestamp
        );

        MatchState nextState = new MatchState(
                state.id(),
                state.teamBatting(),
                state.teamBowling(),
                state.oversLimit(),
                state.currentInnings(),
                nextSeq,
                nextRuns,
                nextWickets,
                nextLegalBalls
        );

        return new ComputedDelivery(ball, nextState);
    }

    public static DeliveryOutcome generateOutcomeForSeq(int seq) {
        // Deterministic, varied distribution so restarts produce coherent sequences.
        int bucket = Math.floorMod(seq * 37 + 13, 100);
        if (bucket < 24) {
            return new DeliveryOutcome(0, 0, null, true, false, null, null);
        }
        if (bucket < 52) {
            return new DeliveryOutcome(1, 0, null, true, false, null, null);
        }
        if (bucket < 64) {
            return new DeliveryOutcome(2, 0, null, true, false, null, null);
        }
        if (bucket < 67) {
            return new DeliveryOutcome(3, 0, null, true, false, null, null);
        }
        if (bucket < 79) {
            return new DeliveryOutcome(4, 0, null, true, false, null, null);
        }
        if (bucket < 86) {
            return new DeliveryOutcome(6, 0, null, true, false, null, null);
        }
        if (bucket < 91) {
            return new DeliveryOutcome(0, 1, "wide", false, false, null, null);
        }
        if (bucket < 94) {
            int batRuns = (seq % 2 == 0) ? 1 : 0;
            return new DeliveryOutcome(batRuns, 1, "no_ball", false, false, null, null);
        }
        String wicketType = WICKET_TYPES.get(Math.floorMod(seq, WICKET_TYPES.size()));
        return new DeliveryOutcome(0, 0, null, true, true, wicketType, null);
    }

    private static String buildCommentary(String batsman, String bowler, DeliveryOutcome outcome) {
        if (outcome.wicket()) {
            return "OUT! " + bowler + " dismisses " + batsman + " (" + outcome.wicketType() + ").";
        }
        if ("wide".equals(outcome.extraType())) {
            return bowler + " sprays it down leg — wide ball, " + outcome.extraRuns() + " extra run.";
        }
        if ("no_ball".equals(outcome.extraType())) {
            return outcome.batRuns() > 0
                    ? "No-ball from " + bowler + "! " + batsman + " picks up " + outcome.batRuns() + " off the bat (" + outcome.totalRuns() + " total)."
                    : "No-ball! " + bowler + " oversteps, 1 extra run added.";
        }
        return switch (outcome.batRuns()) {
            case 0 -> bowler + " to " + batsman + ", tight line, no run.";
            case 1 -> batsman + " works it into the gap for a quick single.";
            case 2 -> batsman + " drives firmly and comes back for two.";
            case 3 -> "Good placement by " + batsman + ", they push hard for three.";
            case 4 -> "FOUR! " + batsman + " cracks " + bowler + " to the boundary.";
            case 6 -> "SIX! " + batsman + " launches " + bowler + " over the ropes!";
            default -> batsman + " scores " + outcome.batRuns() + " runs off " + bowler + ".";
        };
    }
}
