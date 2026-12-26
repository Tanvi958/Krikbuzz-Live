package com.krikbuzzlive.match;

import com.krikbuzzlive.ai.CommentaryWorker;
import com.krikbuzzlive.ai.InningsSummaryService;
import com.krikbuzzlive.prediction.PredictionService;
import com.krikbuzzlive.push.WicketPushService;
import com.krikbuzzlive.ws.LiveDeliveryHub;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class MatchService {

    private final MatchRepository matchRepository;
    private final TransactionTemplate transactionTemplate;
    private final LiveDeliveryHub deliveryHub;
    private final PredictionService predictionService;
    private final CommentaryWorker commentaryWorker;
    private final WicketPushService wicketPushService;
    private final InningsSummaryService inningsSummaries;

    public MatchService(
            MatchRepository matchRepository,
            TransactionTemplate transactionTemplate,
            LiveDeliveryHub deliveryHub,
            PredictionService predictionService,
            CommentaryWorker commentaryWorker,
            WicketPushService wicketPushService,
            InningsSummaryService inningsSummaries
    ) {
        this.matchRepository = matchRepository;
        this.transactionTemplate = transactionTemplate;
        this.deliveryHub = deliveryHub;
        this.predictionService = predictionService;
        this.commentaryWorker = commentaryWorker;
        this.wicketPushService = wicketPushService;
        this.inningsSummaries = inningsSummaries;
    }

    public List<MatchSummary> listMatches() {
        return matchRepository.findAllMatches();
    }

    public boolean matchExists(String matchId) {
        return matchRepository.existsById(matchId);
    }

    public Optional<List<BallEvent>> getBallsSince(String matchId, int sinceSeq) {
        if (!matchRepository.existsById(matchId)) {
            return Optional.empty();
        }
        return Optional.of(matchRepository.findBallsSince(matchId, sinceSeq));
    }

    public BallEvent generateAndPublishNextBall(String matchId) {
        return commitAndPublish(matchId, null);
    }

    private record CommitResult(
            BallEvent ball,
            Optional<PredictionService.LeaderboardUpdateEvent> leaderboardUpdate,
            boolean inningsEnded
    ) {
    }

    // Keep commit and broadcast ordered when the scheduler and an admin trigger run together.
    public synchronized BallEvent commitAndPublish(String matchId, ScoringEngine.DeliveryOutcome explicitOutcome) {
        // Commit delivery AND any over-completion scoring inside one transaction first;
        // broadcast strictly after commit returns.
        CommitResult result = transactionTemplate.execute(status -> {
            ScoringEngine.MatchState current = matchRepository.findMatchForUpdate(matchId)
                    .orElseThrow(() -> new IllegalArgumentException("Match not found: " + matchId));
            ScoringEngine.DeliveryOutcome outcome = explicitOutcome != null
                    ? explicitOutcome
                    : ScoringEngine.generateOutcomeForSeq(current.lastSeq() + 1);
            Instant now = Instant.now();
            ScoringEngine.ComputedDelivery computed = ScoringEngine.applyDelivery(current, outcome, now);
            matchRepository.insertDelivery(computed.ball());
            matchRepository.updateMatchState(computed.nextState(), now);
            Optional<PredictionService.LeaderboardUpdateEvent> leaderboardUpdate =
                    predictionService.settleAfterCommittedBall(computed.ball(), current.oversLimit(), now);
            boolean inningsEnded = computed.ball().totalWickets() >= 10
                    || computed.ball().totalLegalBalls() >= current.oversLimit() * 6;
            return new CommitResult(computed.ball(), leaderboardUpdate, inningsEnded);
        });

        if (result != null) {
            deliveryHub.broadcast(result.ball());
            result.leaderboardUpdate().ifPresent(update ->
                    deliveryHub.broadcastNotification(result.ball().matchId(), update)
            );
            // Non-blocking async AI enrichment; never delays delivery commit or broadcast.
            commentaryWorker.enqueue(result.ball());
            wicketPushService.enqueue(result.ball());
            if (result.inningsEnded()) {
                inningsSummaries.enqueue(result.ball().matchId(), result.ball().innings());
            }
            return result.ball();
        }
        return null;
    }
}
