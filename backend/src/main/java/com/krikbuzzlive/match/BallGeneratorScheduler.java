package com.krikbuzzlive.match;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "krikbuzz.generator.enabled", havingValue = "true", matchIfMissing = true)
public class BallGeneratorScheduler {

    private static final Logger log = LoggerFactory.getLogger(BallGeneratorScheduler.class);

    private final MatchService matchService;
    private final String matchId;

    public BallGeneratorScheduler(
            MatchService matchService,
            @Value("${krikbuzz.generator.match-id:demo}") String matchId
    ) {
        this.matchService = matchService;
        this.matchId = matchId;
    }

    @Scheduled(
            fixedRateString = "${krikbuzz.generator.interval-ms:2500}",
            initialDelayString = "${krikbuzz.generator.interval-ms:2500}"
    )
    public void generateNextDelivery() {
        try {
            BallEvent ball = matchService.generateAndPublishNextBall(matchId);
            log.debug("Published delivery match={} seq={} score={}/{} ({})",
                    ball.matchId(), ball.seq(), ball.totalRuns(), ball.totalWickets(), ball.overs());
        } catch (Exception ex) {
            log.warn("Failed to generate delivery for match={}: {}", matchId, ex.getMessage());
        }
    }
}
