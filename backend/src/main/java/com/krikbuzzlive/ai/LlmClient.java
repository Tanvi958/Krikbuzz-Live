package com.krikbuzzlive.ai;

import java.util.List;

/**
 * Single configurable LLM client abstraction used by moderation,
 * async AI commentary, and Ask the Match intent classification.
 */
public interface LlmClient {

    enum ModerationDecision {
        ALLOW,
        BLOCK
    }

    final class LlmUnavailableException extends RuntimeException {
        public LlmUnavailableException(String message) {
            super(message);
        }

        public LlmUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    boolean isConfigured();

    default boolean isInteractiveOnly() {
        return false;
    }

    /**
     * Moderates fan chat text before persistence or broadcast.
     * Throws LlmUnavailableException if the provider is unconfigured, times out, or fails.
     */
    ModerationDecision moderateChat(String text);

    /**
     * Generates one short commentary line strictly from the given factual prompt.
     * Throws LlmUnavailableException if the provider is unconfigured, times out, or fails.
     */
    String generateCommentary(String ballFacts);

    /**
     * Maps a user question to one of the fixed supported intent names, or UNSUPPORTED.
     * Throws LlmUnavailableException if the provider is unconfigured, times out, or fails.
     */
    String classifyMatchQuestion(String question, List<String> allowedIntents);
}
