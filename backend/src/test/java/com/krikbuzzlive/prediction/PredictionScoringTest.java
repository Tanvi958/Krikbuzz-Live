package com.krikbuzzlive.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PredictionScoringTest {

    @Test
    void validatesAllowedBucketsOnly() {
        assertTrue(PredictionScoring.isValidBucket("0-5"));
        assertTrue(PredictionScoring.isValidBucket("6-10"));
        assertTrue(PredictionScoring.isValidBucket("11+"));
        assertFalse(PredictionScoring.isValidBucket("0-6"));
        assertFalse(PredictionScoring.isValidBucket(""));
        assertFalse(PredictionScoring.isValidBucket(null));
    }

    @Test
    void mapsRunsToExactBuckets() {
        assertEquals("0-5", PredictionScoring.bucketForRuns(0));
        assertEquals("0-5", PredictionScoring.bucketForRuns(5));
        assertEquals("6-10", PredictionScoring.bucketForRuns(6));
        assertEquals("6-10", PredictionScoring.bucketForRuns(10));
        assertEquals("11+", PredictionScoring.bucketForRuns(11));
        assertEquals("11+", PredictionScoring.bucketForRuns(24));
    }

    @Test
    void awardsTenExactThreeAdjacentAndZeroOtherwise() {
        assertEquals(new PredictionScoring.ScoringResult("0-5", 10), PredictionScoring.score("0-5", 4));
        assertEquals(new PredictionScoring.ScoringResult("6-10", 10), PredictionScoring.score("6-10", 8));
        assertEquals(new PredictionScoring.ScoringResult("11+", 10), PredictionScoring.score("11+", 14));

        assertEquals(new PredictionScoring.ScoringResult("6-10", 3), PredictionScoring.score("0-5", 6));
        assertEquals(new PredictionScoring.ScoringResult("0-5", 3), PredictionScoring.score("6-10", 5));
        assertEquals(new PredictionScoring.ScoringResult("11+", 3), PredictionScoring.score("6-10", 11));
        assertEquals(new PredictionScoring.ScoringResult("6-10", 3), PredictionScoring.score("11+", 10));

        assertEquals(new PredictionScoring.ScoringResult("11+", 0), PredictionScoring.score("0-5", 12));
        assertEquals(new PredictionScoring.ScoringResult("0-5", 0), PredictionScoring.score("11+", 3));
    }
}
