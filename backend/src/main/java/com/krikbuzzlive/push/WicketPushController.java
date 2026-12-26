package com.krikbuzzlive.push;

import com.krikbuzzlive.auth.UserView;
import com.krikbuzzlive.match.MatchRepository;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/matches/{matchId}/wicket-alerts")
class WicketPushController {
    record Keys(String p256dh, String auth) {}
    record SubscriptionRequest(String endpoint, Keys keys) {}
    record Device(String endpoint) {}

    private final MatchRepository matches;
    private final PushSubscriptionRepository repository;
    private final WebPushTransport transport;

    WicketPushController(MatchRepository matches, PushSubscriptionRepository repository, WebPushTransport transport) {
        this.matches = matches;
        this.repository = repository;
        this.transport = transport;
    }

    @GetMapping
    Map<String, String> configuration() {
        return Map.of("publicKey", transport.publicKey());
    }

    @PostMapping("/status")
    Map<String, Boolean> status(@PathVariable String matchId, @AuthenticationPrincipal UserView user,
            @RequestBody Device device) {
        validateEndpoint(device.endpoint());
        return Map.of("subscribed", repository.exists(matchId, user.id(), device.endpoint()));
    }

    @PutMapping
    ResponseEntity<Void> subscribe(@PathVariable String matchId, @AuthenticationPrincipal UserView user,
            @RequestBody SubscriptionRequest subscription) {
        if (transport.publicKey().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Wicket alerts are unavailable");
        }
        if (!matches.existsById(matchId)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Match not found");
        validateEndpoint(subscription.endpoint());
        Keys keys = subscription.keys();
        if (keys == null || !transport.acceptsKeys(keys.p256dh(), keys.auth())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid push subscription keys");
        }
        repository.save(matchId, user.id(), subscription.endpoint(), keys.p256dh(), keys.auth());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping
    ResponseEntity<Void> unsubscribe(@PathVariable String matchId, @AuthenticationPrincipal UserView user,
            @RequestBody Device device) {
        validateEndpoint(device.endpoint());
        repository.remove(matchId, user.id(), device.endpoint());
        return ResponseEntity.noContent().build();
    }

    private static void validateEndpoint(String endpoint) {
        if (WebPushTransport.allowedEndpoint(endpoint) == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported push service");
        }
    }
}
