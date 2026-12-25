package com.krikbuzzlive.chat;

import com.krikbuzzlive.ai.LlmClient;
import com.krikbuzzlive.auth.UserView;
import com.krikbuzzlive.match.MatchRepository;
import com.krikbuzzlive.ws.LiveDeliveryHub;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class ChatService {

    public static final int MAX_MESSAGE_LENGTH = 500;

    private final MatchRepository matchRepository;
    private final ChatRepository chatRepository;
    private final ChatRateLimiter rateLimiter;
    private final LlmClient llmClient;
    private final LiveDeliveryHub deliveryHub;

    public ChatService(
            MatchRepository matchRepository,
            ChatRepository chatRepository,
            ChatRateLimiter rateLimiter,
            LlmClient llmClient,
            LiveDeliveryHub deliveryHub
    ) {
        this.matchRepository = matchRepository;
        this.chatRepository = chatRepository;
        this.rateLimiter = rateLimiter;
        this.llmClient = llmClient;
        this.deliveryHub = deliveryHub;
    }

    public static final class MatchNotFoundException extends RuntimeException {
        public MatchNotFoundException(String message) {
            super(message);
        }
    }

    public static final class RateLimitExceededException extends RuntimeException {
        private final long retryAfterSeconds;

        public RateLimitExceededException(String message, long retryAfterSeconds) {
            super(message);
            this.retryAfterSeconds = retryAfterSeconds;
        }

        public long retryAfterSeconds() {
            return retryAfterSeconds;
        }
    }

    public static final class ModerationBlockedException extends RuntimeException {
        public ModerationBlockedException(String message) {
            super(message);
        }
    }

    public static final class ModerationUnavailableException extends RuntimeException {
        public ModerationUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public ChatMessage postMessage(UserView user, String matchId, String rawText) {
        if (!matchRepository.existsById(matchId)) {
            throw new MatchNotFoundException("Match not found: " + matchId);
        }
        String text = rawText == null ? "" : rawText.trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException("Message text is required");
        }
        if (text.length() > MAX_MESSAGE_LENGTH) {
            throw new IllegalArgumentException("Message must be at most " + MAX_MESSAGE_LENGTH + " characters");
        }

        // Atomic sliding-window rate limit check (5 posts / 10s per user, concurrency-safe).
        if (!rateLimiter.tryAcquire(user.id())) {
            throw new RateLimitExceededException(
                    "Rate limit exceeded: max 5 messages per 10 seconds.",
                    rateLimiter.windowSeconds()
            );
        }

        // Moderate strictly BEFORE storing or broadcasting.
        LlmClient.ModerationDecision decision;
        try {
            decision = llmClient.moderateChat(text);
        } catch (LlmClient.LlmUnavailableException ex) {
            throw new ModerationUnavailableException(
                    "Moderation service is temporarily unavailable. Your message was not posted; please retry.",
                    ex
            );
        }

        if (decision != LlmClient.ModerationDecision.ALLOW) {
            throw new ModerationBlockedException("Message blocked by moderation policy.");
        }

        ChatMessage saved = chatRepository.insert(matchId, user.id(), user.displayName(), text);
        deliveryHub.broadcastNotification(matchId, saved);
        return saved;
    }

    public List<ChatMessage> getHistory(String matchId, long sinceId, int limit) {
        if (!matchRepository.existsById(matchId)) {
            throw new MatchNotFoundException("Match not found: " + matchId);
        }
        int safeLimit = Math.max(1, Math.min(limit, 100));
        if (sinceId > 0) {
            return chatRepository.findSinceId(matchId, sinceId, safeLimit);
        }
        return chatRepository.findRecent(matchId, safeLimit);
    }
}
