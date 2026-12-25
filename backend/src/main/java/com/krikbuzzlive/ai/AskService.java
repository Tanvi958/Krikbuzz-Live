package com.krikbuzzlive.ai;

import com.krikbuzzlive.match.MatchRepository;
import com.krikbuzzlive.match.MatchSummary;
import java.util.Locale;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * Grounded "Ask the Match" service.
 * The LLM ONLY selects from a fixed enum of supported intents.
 * All numbers come from parameterized server-side SQL queries and are formatted in Java.
 */
@Service
public class AskService {

    private static final String REFUSAL =
            "I can only answer questions about the current innings' top scorer, current score, wickets, overs, or run rate.";

    private final LlmClient llmClient;
    private final MatchRepository matchRepository;

    public AskService(LlmClient llmClient, MatchRepository matchRepository) {
        this.llmClient = llmClient;
        this.matchRepository = matchRepository;
    }

    public record AskResponse(String answer) {
    }

    public static final class MatchNotFoundException extends RuntimeException {
        public MatchNotFoundException(String message) {
            super(message);
        }
    }

    public static final class AssistantUnavailableException extends RuntimeException {
        public AssistantUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public AskResponse ask(String matchId, String rawQuestion) {
        String question = rawQuestion == null ? "" : rawQuestion.trim();
        if (question.isEmpty()) {
            throw new IllegalArgumentException("Question is required");
        }
        if (question.length() > 300) {
            throw new IllegalArgumentException("Question must be at most 300 characters");
        }

        MatchSummary match = matchRepository.findMatchById(matchId)
                .orElseThrow(() -> new MatchNotFoundException("Match not found: " + matchId));

        String rawIntent;
        try {
            rawIntent = llmClient.classifyMatchQuestion(question, MatchQuestionIntent.LABELS);
        } catch (LlmClient.LlmUnavailableException ex) {
            throw new AssistantUnavailableException(
                    "The match assistant is currently unavailable. Please try again later.", ex
            );
        }

        MatchQuestionIntent intent = MatchQuestionIntent.parseStrict(rawIntent);
        String inningsLabel = ordinal(match.currentInnings()) + " innings";

        if (intent == MatchQuestionIntent.UNSUPPORTED) {
            return new AskResponse(REFUSAL + " Current scope is the " + inningsLabel + ".");
        }

        return switch (intent) {
            case CURRENT_SCORE -> new AskResponse(
                    String.format(Locale.ROOT,
                            "In the %s of %s, %s are %d/%d after %s overs.",
                            inningsLabel, match.title(), match.teamBatting(),
                            match.runs(), match.wickets(), match.overs())
            );
            case WICKETS -> new AskResponse(
                    String.format(Locale.ROOT,
                            "In the %s of %s, %s have lost %d %s after %s overs.",
                            inningsLabel, match.title(), match.teamBatting(),
                            match.wickets(), match.wickets() == 1 ? "wicket" : "wickets", match.overs())
            );
            case OVERS -> new AskResponse(
                    String.format(Locale.ROOT,
                            "In the %s of %s, %s overs have been bowled (%d legal %s).",
                            inningsLabel, match.title(), match.overs(),
                            match.legalBalls(), match.legalBalls() == 1 ? "ball" : "balls")
            );
            case RUN_RATE -> {
                if (match.legalBalls() <= 0) {
                    yield new AskResponse(
                            String.format(Locale.ROOT,
                                    "Run rate is not available yet in the %s of %s because no legal deliveries have been bowled.",
                                    inningsLabel, match.title())
                    );
                }
                yield new AskResponse(
                        String.format(Locale.ROOT,
                                "In the %s of %s, %s's current run rate is %.2f (%d runs in %s overs).",
                                inningsLabel, match.title(), match.teamBatting(),
                                match.runRate(), match.runs(), match.overs())
                );
            }
            case TOP_SCORER -> {
                Optional<MatchRepository.TopScorerStat> topOpt =
                        matchRepository.findTopScorer(matchId, match.currentInnings());
                if (topOpt.isEmpty()) {
                    yield new AskResponse(
                            String.format(Locale.ROOT,
                                    "Top scorer data is not available yet in the %s of %s because no bat runs have been scored.",
                                    inningsLabel, match.title())
                    );
                }
                MatchRepository.TopScorerStat top = topOpt.get();
                yield new AskResponse(
                        String.format(Locale.ROOT,
                                "In the %s of %s, %s is the top scorer with %d %s off %d legal %s.",
                                inningsLabel, match.title(), top.batsman(),
                                top.batRuns(), top.batRuns() == 1 ? "run" : "runs",
                                top.legalBallsFaced(), top.legalBallsFaced() == 1 ? "ball" : "balls")
                );
            }
            case UNSUPPORTED -> new AskResponse(REFUSAL);
        };
    }

    private static String ordinal(int n) {
        int mod100 = n % 100;
        if (mod100 >= 11 && mod100 <= 13) {
            return n + "th";
        }
        return switch (n % 10) {
            case 1 -> n + "st";
            case 2 -> n + "nd";
            case 3 -> n + "rd";
            default -> n + "th";
        };
    }
}
