package com.krikbuzzlive.chat;

import com.krikbuzzlive.auth.UserView;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/matches/{id}/chat")
public class ChatController {

    private final ChatService chatService;

    public ChatController(ChatService chatService) {
        this.chatService = chatService;
    }

    public record PostChatRequest(String text) {
    }

    @PostMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> postChat(
            @PathVariable("id") String matchId,
            @AuthenticationPrincipal UserView user,
            @RequestBody PostChatRequest request
    ) {
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Authentication required"));
        }
        try {
            ChatMessage saved = chatService.postMessage(user, matchId, request != null ? request.text() : null);
            return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("message", saved));
        } catch (ChatService.MatchNotFoundException ex) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", ex.getMessage()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (ChatService.RateLimitExceededException ex) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header(HttpHeaders.RETRY_AFTER, String.valueOf(ex.retryAfterSeconds()))
                    .body(Map.of("error", ex.getMessage(), "retryable", true));
        } catch (ChatService.ModerationBlockedException ex) {
            return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
                    .body(Map.of("error", ex.getMessage()));
        } catch (ChatService.ModerationUnavailableException ex) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", ex.getMessage(), "retryable", true));
        }
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> getHistory(
            @PathVariable("id") String matchId,
            @RequestParam(value = "sinceId", defaultValue = "0") long sinceId,
            @RequestParam(value = "limit", defaultValue = "50") int limit
    ) {
        if (sinceId < 0) {
            return ResponseEntity.badRequest().body(Map.of("error", "sinceId must be >= 0"));
        }
        try {
            List<ChatMessage> messages = chatService.getHistory(matchId, sinceId, limit);
            return ResponseEntity.ok(Map.of("messages", messages));
        } catch (ChatService.MatchNotFoundException ex) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", ex.getMessage()));
        }
    }
}
