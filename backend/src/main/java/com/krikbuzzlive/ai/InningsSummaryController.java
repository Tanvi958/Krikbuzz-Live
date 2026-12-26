package com.krikbuzzlive.ai;

import com.krikbuzzlive.match.MatchRepository;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class InningsSummaryController {
    record Response(InningsSummaryRepository.Summary summary) {}

    private final InningsSummaryRepository summaries;
    private final MatchRepository matches;

    InningsSummaryController(InningsSummaryRepository summaries, MatchRepository matches) {
        this.summaries = summaries;
        this.matches = matches;
    }

    @GetMapping("/api/matches/{id}/innings-summary")
    Response latest(@PathVariable("id") String matchId) {
        if (!matches.existsById(matchId)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Match not found");
        return new Response(summaries.latest(matchId).orElse(null));
    }
}
