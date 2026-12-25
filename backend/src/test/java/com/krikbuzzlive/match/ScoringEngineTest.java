package com.krikbuzzlive.match;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class ScoringEngineTest {

    @Test
    void legalBallsIncrementOversAndRunRate() {
        ScoringEngine.MatchState state = new ScoringEngine.MatchState(
                "demo", "India", "Australia", 20, 1, 0, 0, 0, 0
        );

        ScoringEngine.ComputedDelivery first = ScoringEngine.applyDelivery(
                state,
                new ScoringEngine.DeliveryOutcome(4, 0, null, true, false, null, "Four"),
                Instant.EPOCH
        );
        assertEquals(1, first.ball().seq());
        assertEquals(4, first.ball().totalRuns());
        assertEquals(0, first.ball().totalWickets());
        assertEquals(1, first.ball().totalLegalBalls());
        assertEquals("0.1", first.ball().overs());
        assertEquals(24.0, first.ball().runRate());
        assertTrue(first.ball().legalBall());

        ScoringEngine.ComputedDelivery second = ScoringEngine.applyDelivery(
                first.nextState(),
                new ScoringEngine.DeliveryOutcome(2, 0, null, true, false, null, "Two"),
                Instant.EPOCH
        );
        assertEquals(2, second.ball().seq());
        assertEquals(6, second.ball().totalRuns());
        assertEquals(2, second.ball().totalLegalBalls());
        assertEquals("0.2", second.ball().overs());
        assertEquals(18.0, second.ball().runRate());
    }

    @Test
    void widesAndNoBallsAddRunsWithoutIncrementingLegalBallCount() {
        ScoringEngine.MatchState state = new ScoringEngine.MatchState(
                "demo", "India", "Australia", 20, 1, 2, 6, 0, 2
        );

        ScoringEngine.ComputedDelivery wide = ScoringEngine.applyDelivery(
                state,
                new ScoringEngine.DeliveryOutcome(0, 1, "wide", false, false, null, "Wide"),
                Instant.EPOCH
        );
        assertEquals(3, wide.ball().seq());
        assertFalse(wide.ball().legalBall());
        assertEquals(7, wide.ball().totalRuns());
        assertEquals(2, wide.ball().totalLegalBalls());
        assertEquals("0.2", wide.ball().overs());
        assertEquals(21.0, wide.ball().runRate());

        ScoringEngine.ComputedDelivery noBall = ScoringEngine.applyDelivery(
                wide.nextState(),
                new ScoringEngine.DeliveryOutcome(4, 1, "no_ball", false, false, null, "No ball four"),
                Instant.EPOCH
        );
        assertEquals(4, noBall.ball().seq());
        assertFalse(noBall.ball().legalBall());
        assertEquals(5, noBall.ball().runs());
        assertEquals(12, noBall.ball().totalRuns());
        assertEquals(2, noBall.ball().totalLegalBalls());
        assertEquals("0.2", noBall.ball().overs());
        assertEquals(36.0, noBall.ball().runRate());
    }

    @Test
    void wicketIncrementsWicketsAndLegalBalls() {
        ScoringEngine.MatchState state = new ScoringEngine.MatchState(
                "demo", "India", "Australia", 20, 1, 5, 18, 1, 5
        );

        ScoringEngine.ComputedDelivery wicket = ScoringEngine.applyDelivery(
                state,
                new ScoringEngine.DeliveryOutcome(0, 0, null, true, true, "bowled", "Bowled!"),
                Instant.EPOCH
        );
        assertEquals(6, wicket.ball().seq());
        assertTrue(wicket.ball().wicket());
        assertTrue(wicket.ball().legalBall());
        assertEquals(2, wicket.ball().totalWickets());
        assertEquals(6, wicket.ball().totalLegalBalls());
        assertEquals("1.0", wicket.ball().overs());
        assertEquals(18.0, wicket.ball().runRate());
    }

    @Test
    void inningsLoopSwapsTeamsAndPreservesMonotonicSeq() {
        ScoringEngine.MatchState allOut = new ScoringEngine.MatchState(
                "demo", "India", "Australia", 20, 1, 42, 156, 10, 84
        );

        ScoringEngine.ComputedDelivery nextInningsBall = ScoringEngine.applyDelivery(
                allOut,
                new ScoringEngine.DeliveryOutcome(1, 0, null, true, false, null, "Single"),
                Instant.EPOCH
        );
        assertEquals(43, nextInningsBall.ball().seq());
        assertEquals(2, nextInningsBall.ball().innings());
        assertEquals("Australia", nextInningsBall.ball().battingTeam());
        assertEquals("India", nextInningsBall.ball().bowlingTeam());
        assertEquals(1, nextInningsBall.ball().totalRuns());
        assertEquals(0, nextInningsBall.ball().totalWickets());
        assertEquals(1, nextInningsBall.ball().totalLegalBalls());
        assertEquals("0.1", nextInningsBall.ball().overs());

        ScoringEngine.MatchState oversDone = new ScoringEngine.MatchState(
                "demo", "Australia", "India", 20, 2, 162, 170, 6, 120
        );
        ScoringEngine.ComputedDelivery thirdInningsBall = ScoringEngine.applyDelivery(
                oversDone,
                new ScoringEngine.DeliveryOutcome(0, 1, "wide", false, false, null, "Wide"),
                Instant.EPOCH
        );
        assertEquals(163, thirdInningsBall.ball().seq());
        assertEquals(3, thirdInningsBall.ball().innings());
        assertEquals("India", thirdInningsBall.ball().battingTeam());
        assertEquals("Australia", thirdInningsBall.ball().bowlingTeam());
        assertEquals(1, thirdInningsBall.ball().totalRuns());
        assertEquals(0, thirdInningsBall.ball().totalLegalBalls());
    }
}
