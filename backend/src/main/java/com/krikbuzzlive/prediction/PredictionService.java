package com.krikbuzzlive.prediction;

import com.krikbuzzlive.auth.UserView;
import com.krikbuzzlive.match.BallEvent;
import com.krikbuzzlive.match.MatchRepository;
import com.krikbuzzlive.match.ScoringEngine;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PredictionService {

    private final MatchRepository matchRepository;
    private final PredictionRepository predictionRepository;
    private final TransactionTemplate transactionTemplate;

    public PredictionService(
            MatchRepository matchRepository,
            PredictionRepository predictionRepository,
            TransactionTemplate transactionTemplate
    ) {
        this.matchRepository = matchRepository;
        this.predictionRepository = predictionRepository;
        this.transactionTemplate = transactionTemplate;
    }

    public record LeaderboardUpdateEvent(
            String type,
            String matchId,
            int innings,
            int over,
            Integer actualRuns,
            String actualBucket,
            String reason
    ) {
    }

    public static final class PredictionConflictException extends RuntimeException {
        public PredictionConflictException(String message) {
            super(message);
        }
    }

    public static final class MatchNotFoundException extends RuntimeException {
        public MatchNotFoundException(String message) {
            super(message);
        }
    }

    public PredictionRecord submitPrediction(UserView user, String matchId, int innings, int over, String bucket) {
        if (!PredictionScoring.isValidBucket(bucket)) {
            throw new IllegalArgumentException("Bucket must be one of: 0-5, 6-10, 11+");
        }
        if (innings < 1) {
            throw new IllegalArgumentException("Innings must be >= 1");
        }
        if (over < 0) {
            throw new IllegalArgumentException("Over index must be >= 0");
        }

        return transactionTemplate.execute(status -> {
            // Acquire the EXACT SAME match row lock as delivery generation so a prediction
            // cannot slip in after the first delivery (even a wide or no-ball).
            ScoringEngine.MatchState locked = matchRepository.findMatchForUpdate(matchId)
                    .orElseThrow(() -> new MatchNotFoundException("Match not found: " + matchId));

            ScoringEngine.MatchState active = ScoringEngine.normalizeForNextBall(locked);
            int currentOver = active.inningsLegalBalls() / 6;
            boolean nextInningsOpener = innings == active.currentInnings() + 1
                    && currentOver == active.oversLimit() - 1 && over == 0;
            if (innings != active.currentInnings() && !nextInningsOpener) {
                throw new PredictionConflictException(
                        "Predictions are only open for innings " + active.currentInnings()
                );
            }
            if (over >= active.oversLimit()) {
                throw new IllegalArgumentException(
                        "Over index must be less than overs limit (" + active.oversLimit() + ")"
                );
            }

            if (!nextInningsOpener && over < currentOver) {
                throw new PredictionConflictException(
                        "Over " + (over + 1) + " is already completed and locked."
                );
            }
            if (over > currentOver + 1) {
                throw new PredictionConflictException("Predictions are open for the upcoming over only.");
            }

            // Reject if ANY delivery (legal, wide, or no-ball) already exists for this (innings, over).
            if (predictionRepository.hasDeliveryInOver(matchId, innings, over)) {
                throw new PredictionConflictException(
                        "Over " + (over + 1) + " is locked because its first delivery has already been bowled."
                );
            }

            try {
                return predictionRepository.insert(user.id(), matchId, innings, over, bucket);
            } catch (DuplicateKeyException ex) {
                throw new PredictionConflictException(
                        "You already submitted a prediction for innings " + innings + ", over " + (over + 1) + "."
                );
            }
        });
    }

    /**
     * Called inside the SAME database transaction as delivery commit.
     * Scores completed 6-legal-ball overs once (including extras).
     * When an innings ends partway through an over (all out with legalBalls % 6 != 0),
     * marks pending predictions for that truncated over and any future unbowled overs
     * in the innings as 'void' (0 points).
     */
    public Optional<LeaderboardUpdateEvent> settleAfterCommittedBall(BallEvent ball, int oversLimit, Instant now) {
        boolean overCompleted = ball.legalBall() && ball.totalLegalBalls() % 6 == 0;
        boolean inningsEnded = ball.totalWickets() >= 10 || ball.totalLegalBalls() >= oversLimit * 6;

        if (!overCompleted && !inningsEnded) {
            return Optional.empty();
        }

        LeaderboardUpdateEvent event = null;
        if (overCompleted) {
            int totalOverRuns = predictionRepository.sumRunsInOver(ball.matchId(), ball.innings(), ball.overNumber());
            String actualBucket = PredictionScoring.bucketForRuns(totalOverRuns);
            List<PredictionRecord> pending = predictionRepository.findPendingForOver(
                    ball.matchId(), ball.innings(), ball.overNumber()
            );
            int updated = 0;
            for (PredictionRecord pred : pending) {
                PredictionScoring.ScoringResult scored = PredictionScoring.score(pred.bucket(), totalOverRuns);
                updated += predictionRepository.markScored(pred.id(), totalOverRuns, scored.actualBucket(), scored.points(), now);
            }
            if (updated > 0) {
                event = new LeaderboardUpdateEvent(
                        "leaderboard_updated",
                        ball.matchId(),
                        ball.innings(),
                        ball.overNumber(),
                        totalOverRuns,
                        actualBucket,
                        "scored"
                );
            }
        }

        if (inningsEnded) {
            int voided = 0;
            if (!overCompleted) {
                int partialRuns = predictionRepository.sumRunsInOver(ball.matchId(), ball.innings(), ball.overNumber());
                List<PredictionRecord> partialPending = predictionRepository.findPendingForOver(
                        ball.matchId(), ball.innings(), ball.overNumber()
                );
                for (PredictionRecord pred : partialPending) {
                    voided += predictionRepository.markVoid(pred.id(), partialRuns, now);
                }
            }
            List<PredictionRecord> futurePending = predictionRepository.findPendingAfterOver(
                    ball.matchId(), ball.innings(), ball.overNumber()
            );
            for (PredictionRecord pred : futurePending) {
                voided += predictionRepository.markVoid(pred.id(), null, now);
            }
            if (event == null && voided > 0) {
                event = new LeaderboardUpdateEvent(
                        "leaderboard_updated",
                        ball.matchId(),
                        ball.innings(),
                        ball.overNumber(),
                        null,
                        null,
                        "voided"
                );
            }
        }

        return Optional.ofNullable(event);
    }

    public List<PredictionRecord> getUserPredictions(long userId, String matchId) {
        return predictionRepository.findByUserAndMatch(userId, matchId);
    }

    public List<LeaderboardEntry> getLeaderboard(String matchId) {
        return predictionRepository.findLeaderboard(matchId);
    }
}
