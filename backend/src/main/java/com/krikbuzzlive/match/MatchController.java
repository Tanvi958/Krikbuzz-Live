package com.krikbuzzlive.match;

import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/matches")
public class MatchController {

    private final MatchService matchService;

    public MatchController(MatchService matchService) {
        this.matchService = matchService;
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, List<MatchSummary>> listMatches() {
        return Map.of("matches", matchService.listMatches());
    }

    @GetMapping(value = "/{id}/balls", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> getBalls(
            @PathVariable("id") String matchId,
            @RequestParam(value = "since", defaultValue = "0") int since
    ) {
        if (since < 0) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "Query parameter 'since' must be >= 0"));
        }
        return matchService.getBallsSince(matchId, since)
                .<ResponseEntity<?>>map(balls -> ResponseEntity.ok(Map.of("balls", balls)))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(Map.of("error", "Match not found: " + matchId)));
    }

    @PostMapping(value = "/{id}/simulate", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> simulateBall(@PathVariable("id") String matchId) {
        if (!matchService.matchExists(matchId)) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "Match not found: " + matchId));
        }
        BallEvent ball = matchService.generateAndPublishNextBall(matchId);
        return ResponseEntity.ok(Map.of("ball", ball));
    }
}
