package com.krikbuzzlive.prediction;

import com.krikbuzzlive.match.MatchService;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class LeaderboardController {

    private final PredictionService predictionService;
    private final MatchService matchService;

    public LeaderboardController(PredictionService predictionService, MatchService matchService) {
        this.predictionService = predictionService;
        this.matchService = matchService;
    }

    @GetMapping(value = "/api/leaderboard", produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, List<LeaderboardEntry>> getLeaderboard(
            @RequestParam(value = "matchId", required = false) String matchId
    ) {
        return Map.of("leaderboard", predictionService.getLeaderboard(matchId));
    }

    @GetMapping(value = "/api/matches/{id}/leaderboard", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> getMatchLeaderboard(@PathVariable("id") String matchId) {
        if (!matchService.matchExists(matchId)) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(getLeaderboard(matchId));
    }
}
