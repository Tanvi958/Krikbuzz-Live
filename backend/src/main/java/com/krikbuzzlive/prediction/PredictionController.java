package com.krikbuzzlive.prediction;

import com.krikbuzzlive.auth.UserView;
import com.krikbuzzlive.match.MatchService;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/matches/{id}/predictions")
public class PredictionController {

    private final PredictionService predictionService;
    private final MatchService matchService;

    public PredictionController(PredictionService predictionService, MatchService matchService) {
        this.predictionService = predictionService;
        this.matchService = matchService;
    }

    /**
     * Exact request fields: {innings, over, bucket}
     */
    public record CreatePredictionRequest(Integer innings, Integer over, String bucket) {
    }

    @PostMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> createPrediction(
            @PathVariable("id") String matchId,
            @AuthenticationPrincipal UserView user,
            @RequestBody CreatePredictionRequest request
    ) {
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Authentication required"));
        }
        if (request == null || request.innings() == null || request.over() == null || request.bucket() == null) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "Fields 'innings', 'over', and 'bucket' are required"));
        }

        try {
            PredictionRecord created = predictionService.submitPrediction(
                    user,
                    matchId,
                    request.innings(),
                    request.over(),
                    request.bucket().trim()
            );
            return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("prediction", created));
        } catch (PredictionService.MatchNotFoundException ex) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", ex.getMessage()));
        } catch (PredictionService.PredictionConflictException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", ex.getMessage()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }

    @GetMapping(value = "/me", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> myPredictions(
            @PathVariable("id") String matchId,
            @AuthenticationPrincipal UserView user
    ) {
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Authentication required"));
        }
        if (!matchService.matchExists(matchId)) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "Match not found: " + matchId));
        }
        return ResponseEntity.ok(Map.of("predictions", predictionService.getUserPredictions(user.id(), matchId)));
    }
}
